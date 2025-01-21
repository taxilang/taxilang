package lang.taxi.codegen

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import lang.taxi.CompilationError
import lang.taxi.Compiler
import lang.taxi.TaxiDocument
import lang.taxi.errors
import lang.taxi.query.TaxiQlQuery
import lang.taxi.utils.PathGlob
import picocli.CommandLine
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

abstract class BaseCodeGenerator {

   protected abstract fun generateCodeForQueries(
      queries: Set<TaxiQlQuery>,
      entry: Path,
      src: TaxiDocument
   ): List<GeneratedCode>

   fun generate(
      glob: PathGlob,
      schema: TaxiDocument,
      commandLine: CommandLine,
   ): Map<Path, Either<List<CompilationError>, List<GeneratedCode>>> {
      return glob.mapEachDirectoryEntry { entry ->
         val querySrc = entry.readText()
         val (messages, src) = Compiler(source = querySrc, importSources = listOf(schema))
            .compileWithMessages()
         if (messages.errors().isNotEmpty()) {
            messages.errors().left()
         } else {
            generateCodeForQueries(src.queries, entry, src).right()
         }
      }
   }

   fun generateAndWrite(sourceGlob: PathGlob, taxiSchema: TaxiDocument, commandLine: CommandLine, outputPath: Path): Pair<List<CompilationError>, List<Path>> {
      val codeGenResult = generate(sourceGlob, taxiSchema, commandLine)
         .values
      val generatedPaths = mutableListOf<Path>()
      val errors = mutableListOf<CompilationError>()
      codeGenResult
         .map { generatedCodeOrErrors ->
            generatedCodeOrErrors.map { generatedCodeList ->
               generatedCodeList.map { generatedCode ->
                  val path = outputPath.resolve(generatedCode.path)
                  path.parent.toFile().mkdirs()
                  path.writeText(generatedCode.content)
                  commandLine.out.println("Generated code written to $path")
                  path
               }
            }
         }
         .forEach { writtenPathsOrErrors ->
            when(writtenPathsOrErrors) {
               is Either.Left -> errors.addAll(writtenPathsOrErrors.value)
               is Either.Right -> generatedPaths.addAll(writtenPathsOrErrors.value)
            }
         }

      return errors to generatedPaths

   }

   /**
    * Returns the name of a query, or a derived name if the query is anonymous, based on the
    * file name where the query is declared
    */
   protected fun queryNameOrDefault(taxiQlQuery: TaxiQlQuery, index: Int, entry: Path): String {
      // TODO
      return taxiQlQuery.name.typeName
   }

}

data class GeneratedCode(val path: Path, val content: String)
