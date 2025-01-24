package lang.taxi.codegen.cli

import arrow.core.Either
import lang.taxi.CompilationError
import lang.taxi.Compiler
import lang.taxi.TaxiDocument
import lang.taxi.codegen.BaseCodeGenerator
import lang.taxi.codegen.ts.react.ReactCodegen
import lang.taxi.errors
import lang.taxi.packages.TaxiSourcesLoader
import lang.taxi.utils.glob
import lang.taxi.warnings
import picocli.CommandLine
import picocli.CommandLine.*
import java.io.File
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Paths
import java.util.concurrent.Callable
import kotlin.io.path.absolutePathString
import kotlin.time.measureTimedValue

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
      description = ["Path to taxi.conf file, or URL to fetch Taxi schema"]
   )
   private var configLocation: String? = "taxi.conf"

   @Option(
      names = ["-p", "--path"],
      description = ["Glob pattern for .taxi source files"],
      defaultValue = "**/*.taxi"
   )
   private var sourcePattern: String = "**/*.taxi"

   @Option(
      names = ["-o", "--output"],
      description = ["Output directory for generated code"],
      defaultValue = "src/generated"
   )
   private var outputDir: File = File("src/generated")

   @Option(
      names = ["-s", "--source"],
      description = ["A string of taxi source"],
   )
   private var sources: Array<String> = arrayOf()

   private val workingDirectory: File = File(System.getProperty("user.dir"))

   override fun call(): Int {
      try {
         val taxiSchema = if (configLocation!!.startsWith("http")) {
            loadRemoteTaxi(configLocation!!)
         } else {
            loadTaxiProject(configLocation!!)
         }

         val sourceGlob = try {
            // Attempt to treat sourcePattern as a file path
            val sourcePatternPath = Paths.get(sourcePattern)

            if (sourcePatternPath.isAbsolute) {
               throw UnsupportedOperationException("Absolute paths are not supported yet")
            } else {
               // If it's a relative file path, resolve it against the working directory
               workingDirectory.glob(sourcePatternPath.toString())
            }
         } catch (e: InvalidPathException) {
            // If sourcePattern is not a valid file path (likely a glob pattern), handle it here
            workingDirectory.glob(sourcePattern)
         }

         val codeGenerator = getCodeGenerator()
         val errorsOrUpdates = codeGenerator.generateAndWrite(
            sourceGlob,
            taxiSchema,
            spec.commandLine(),
            outputDir.absoluteFile.toPath(),
            sources.toList()
         )
         when (errorsOrUpdates) {
            is Either.Right -> {
               val updatedPaths = errorsOrUpdates.value
               if (updatedPaths.isEmpty()) {
                  printOut("Warning: No code was generated working with glob pattern of $sourcePattern against directory ${workingDirectory.absolutePath}")
               } else {
                  printOut("Wrote ${updatedPaths.size} files")
               }
            }

            is Either.Left -> {
               val errors = errorsOrUpdates.value
               errors.forEach { error ->
                  val errorPath =
                     error.sourceName?.let { workingDirectory.toPath().relativize(Paths.get(it)).toString() }
                        ?: "Unknown source"
                  printErr("[$errorPath] - ${error.detailMessage}")
               }
               throw CliException("There are compilation errors", ExitCode.USAGE)
            }
         }
      } catch (e: CliException) {
         printErr(e.message!!)
         return e.exitCode.code
      }

      return 0
   }

   private fun getCodeGenerator(): BaseCodeGenerator {
      // TODO: Others...
      return ReactCodegen()
   }

   private fun loadTaxiProject(configLocation: String): TaxiDocument {
      val timed = measureTimedValue {
         val configPath = Paths.get(configLocation)
         if (!Files.exists(configPath)) {
            throw CliException("Taxi project not found at $configLocation", ExitCode.USAGE)
         }
         printOut("Loading taxi project from ${configPath.absolutePathString()}")
         val project = TaxiSourcesLoader.loadPackageAndDependencies(configPath.toAbsolutePath())
         Compiler(project).compileWithMessages()
      }
      val (messages, doc) = timed.value
      println("Taxi compilation completed in ${timed.duration} with ${messages.errors().size} errors and ${messages.warnings().size} warnings")
      return exitOnErrors(messages, doc)
   }

   private fun exitOnErrors(messages: List<CompilationError>, doc: TaxiDocument): TaxiDocument {
      if (messages.errors().isNotEmpty()) {
         val errorMessage = messages.errors().joinToString("\n")
         throw CliException(errorMessage, ExitCode.USAGE)
      } else {
         return doc
      }
   }

   private fun loadRemoteTaxi(configLocation: String): TaxiDocument {
      TODO("Not yet implemented")
   }


   private fun printOut(message: String) = spec.commandLine().out.println(message)
   private fun printErr(message: String) = spec.commandLine().err.println(message)
}

class CliException(msg: String, val exitCode: ExitCode) : RuntimeException(msg)


enum class ExitCode(val code: Int) {
   OK(CommandLine.ExitCode.OK),
   USAGE(CommandLine.ExitCode.USAGE),
   SOFTWARE(CommandLine.ExitCode.SOFTWARE)
}
