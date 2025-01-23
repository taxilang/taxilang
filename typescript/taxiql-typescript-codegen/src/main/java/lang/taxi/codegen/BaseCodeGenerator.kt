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
import org.antlr.v4.runtime.CharStreams
import picocli.CommandLine
import java.nio.file.Path
import kotlin.io.path.writeText

abstract class BaseCodeGenerator {

   protected abstract fun generateCodeForQueries(
      queries: Set<TaxiQlQuery>,
      src: TaxiDocument
   ): List<GeneratedCode>

   fun generate(
      glob: PathGlob,
      schema: TaxiDocument,
      commandLine: CommandLine,
      inlineSources: List<String> = emptyList(),
   ): Either<List<CompilationError>, List<GeneratedCode>> {
      val querySourceFiles = glob.mapEachDirectoryEntry { entry -> CharStreams.fromPath(entry) }
         .values.toList()

      val inlineSourceFiles = inlineSources.map {  inlineSource ->
         val filename = InlineFiles.getFilenameFromComment(inlineSource)
         CharStreams.fromString(inlineSource, filename)
      }
      val (messages, src) = Compiler(inputs = querySourceFiles + inlineSourceFiles, importSources = listOf(schema))
         .compileWithMessages()
      val result = if (messages.errors().isNotEmpty()) {
         messages.errors().left()
      } else {
         generateCodeForQueries(src.queries, src).right()
      }
      return result
   }

   fun generateAndWrite(
      sourceGlob: PathGlob,
      taxiSchema: TaxiDocument,
      commandLine: CommandLine,
      outputPath: Path,
      inlineSources: List<String>
   ): Either<List<CompilationError>, List<Path>> {
      val codeGenResult = generate(sourceGlob, taxiSchema, commandLine, inlineSources)
      return codeGenResult
         .map { generatedCodeFiles ->
            generatedCodeFiles.map { generatedCode ->
               val path = outputPath.resolve(generatedCode.path)
               path.parent.toFile().mkdirs()
               path.writeText(generatedCode.content)
               commandLine.out.println("Generated code written to $path")
               path
            }
         }
   }
}

data class GeneratedCode(val path: Path, val content: String)
