package lang.taxi.codegen.cli

import arrow.core.Either
import com.fasterxml.jackson.databind.ObjectMapper
import lang.taxi.CompilationError
import lang.taxi.TaxiDocument
import lang.taxi.codegen.BaseCodeGenerator
import lang.taxi.codegen.InlineSource
import lang.taxi.codegen.RemoteSchemaException
import lang.taxi.codegen.ts.react.ReactCodegen
import lang.taxi.errors
import lang.taxi.utils.glob
import picocli.CommandLine
import picocli.CommandLine.Command
import picocli.CommandLine.Model
import picocli.CommandLine.Option
import picocli.CommandLine.Spec
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.InvalidPathException
import java.nio.file.Paths
import java.util.concurrent.Callable

@Command(
   name = "taxi-codegen",
   description = ["Generates type-safe code from Taxi query files"],
   mixinStandardHelpOptions = true,
   version = ["1.0"]
)
class CodegenCommand : Callable<Int> {
   @Spec
   private lateinit var spec: Model.CommandSpec // gives access to stderr/stdout


   @Option(
      names = ["-c", "--config"],
      description = [
         "Path to a Taxi project's taxi.conf, or the schemas URL of an Orbital workspace",
         "(http://host/api/{orgId}/{workspaceId}/schemas)"
      ]
   )
   private var configLocation: String = "taxi.conf"

   @Option(
      names = ["-p", "--path"],
      description = ["Glob pattern for .taxi files containing queries, relative to the working directory"]
   )
   private var sourcePattern: String? = null

   @Option(
      names = ["-o", "--output"],
      description = ["Output directory for generated code"],
      defaultValue = "src/generated"
   )
   private var outputDir: File = File("src/generated")

   @Option(
      names = ["-s", "--source"],
      description = ["A query, as a string. Repeat for each query"],
   )
   private var sources: Array<String> = arrayOf()

   @Option(
      names = ["-n", "--source-name"],
      description = [
         "Where the --source at the same position came from, used in error messages:",
         "a file path, optionally followed by :line:column where the query starts"
      ],
   )
   private var sourceNames: Array<String> = arrayOf()

   @Option(
      names = ["--sources-file"],
      description = [
         "A JSON file of queries, as [{\"content\": \"<query>\", \"name\": \"<path:line:column>\"}].",
         "Avoids the limit on command-line length"
      ],
   )
   private var sourcesFile: File? = null

   private val workingDirectory: File = File(System.getProperty("user.dir"))

   override fun call(): Int {
      try {
         if (sourceNames.isNotEmpty() && sourceNames.size != sources.size) {
            throw CliException("--source-name was given ${sourceNames.size} times, but --source ${sources.size} times", ExitCode.USAGE)
         }

         val codeGenerator = getCodeGenerator()
         val (errors, taxiSchema) = try {
            codeGenerator.loadTaxi(configLocation)
         } catch (e: FileNotFoundException) {
            throw CliException(e.message ?: "Taxi project not found at $configLocation", ExitCode.USAGE)
         } catch (e: RemoteSchemaException) {
            throw CliException(e.message!!, ExitCode.USAGE)
         }
         exitOnErrors(errors, taxiSchema)

         val sourceGlob = sourcePattern?.let { pattern ->
            if (Paths.get(pattern).isAbsolute) {
               throw CliException("--path must be relative to the working directory", ExitCode.USAGE)
            }
            workingDirectory.glob(pattern)
         }
         val inlineSources = sources.mapIndexed { index, source -> InlineSource(source, sourceNames.getOrNull(index)) } +
            (sourcesFile?.let { readSourcesFile(it) } ?: emptyList())

         val errorsOrUpdates = codeGenerator.generateAndWrite(
            sourceGlob,
            taxiSchema,
            outputDir.absoluteFile.toPath(),
            inlineSources
         )
         when (errorsOrUpdates) {
            is Either.Right -> {
               val updatedPaths = errorsOrUpdates.value
               if (updatedPaths.isEmpty()) {
                  printOut("Warning: no queries were found, so no code was generated")
               } else {
                  printOut("Wrote ${updatedPaths.joinToString(", ") { workingDirectory.toPath().relativize(it).toString() }}")
               }
            }

            is Either.Left -> {
               errorsOrUpdates.value.forEach { error ->
                  printErr("${errorLocation(error)} - ${error.detailMessage}")
               }
               throw CliException("The queries have compilation errors", ExitCode.USAGE)
            }
         }
      } catch (e: CliException) {
         printErr(e.message!!)
         return e.exitCode.code
      }

      return 0
   }

   private fun readSourcesFile(file: File): List<InlineSource> {
      val json = try {
         ObjectMapper().readTree(file)
      } catch (e: IOException) {
         throw CliException("Could not read --sources-file $file: ${e.message}", ExitCode.USAGE)
      }
      if (!json.isArray) throw CliException("--sources-file $file must contain a JSON list", ExitCode.USAGE)
      return json.map { source ->
         InlineSource(source.path("content").asText(""), source.path("name").asText(null))
      }
   }

   /**
    * Where an error is, as path:line:column. Inline sources named path:line:column (where the query
    * starts in its file) give the position in that file.
    */
   private fun errorLocation(error: CompilationError): String {
      val sourceName = error.sourceName ?: return "Unknown source"
      if (error.line < 1) return sourceName
      val match = SOURCE_POSITION.matchEntire(sourceName)
      return if (match != null) {
         val (path, startLine, startColumn) = match.destructured
         val line = startLine.toInt() + error.line - 1
         // Columns are 0-based in compiler errors. Only the query's first line is offset in the file.
         val column = if (error.line == 1) startColumn.toInt() + error.char else error.char + 1
         "$path:$line:$column"
      } else {
         val path = try {
            workingDirectory.toPath().toAbsolutePath().normalize()
               .relativize(Paths.get(sourceName).toAbsolutePath().normalize()).toString()
         } catch (e: InvalidPathException) {
            sourceName
         }
         "$path:${error.line}:${error.char + 1}"
      }
   }

   private fun getCodeGenerator(): BaseCodeGenerator {
      // TODO: Others...
      return ReactCodegen()
   }



   private fun exitOnErrors(messages: List<CompilationError>, doc: TaxiDocument): TaxiDocument {
      if (messages.errors().isNotEmpty()) {
         val errorMessage = messages.errors().joinToString("\n")
         throw CliException(errorMessage, ExitCode.USAGE)
      } else {
         return doc
      }
   }

   private fun printOut(message: String) = spec.commandLine().out.println(message)
   private fun printErr(message: String) = spec.commandLine().err.println(message)
}

private val SOURCE_POSITION = Regex("(.+):(\\d+):(\\d+)")

class CliException(msg: String, val exitCode: ExitCode) : RuntimeException(msg)


enum class ExitCode(val code: Int) {
   OK(CommandLine.ExitCode.OK),
   USAGE(CommandLine.ExitCode.USAGE),
   SOFTWARE(CommandLine.ExitCode.SOFTWARE)
}
