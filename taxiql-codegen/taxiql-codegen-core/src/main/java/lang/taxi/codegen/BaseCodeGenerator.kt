package lang.taxi.codegen

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import lang.taxi.CompilationError
import lang.taxi.Compiler
import lang.taxi.TaxiDocument
import lang.taxi.errors
import lang.taxi.packages.TaxiSourcesLoader
import lang.taxi.query.TaxiQlQuery
import lang.taxi.utils.PathGlob
import lang.taxi.utils.log
import lang.taxi.warnings
import org.antlr.v4.runtime.CharStreams
import org.antlr.v4.runtime.CodePointCharStream
import java.io.FileNotFoundException
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.absolutePathString
import kotlin.io.path.writeText
import kotlin.time.measureTimedValue

abstract class BaseCodeGenerator {

   fun loadTaxi(configLocation: String): Pair<List<CompilationError>,TaxiDocument>{
      return if (configLocation.startsWith("http")) {
         loadRemoteTaxi(configLocation)
      } else {
         loadTaxiProject(configLocation)
      }
   }

   private fun loadTaxiProject(configLocation: String): Pair<List<CompilationError>,TaxiDocument> {
      val timed = measureTimedValue {
         val configPath = Paths.get(configLocation)
         if (!Files.exists(configPath)) {
            throw FileNotFoundException("Taxi project not found at $configLocation")
         }
         log().info("Loading taxi project from ${configPath.absolutePathString()}")
         val project = TaxiSourcesLoader.loadPackageAndDependencies(configPath.toAbsolutePath())
         Compiler(project).compileWithMessages()
      }
      val (messages, doc) = timed.value
      log().info("Taxi compilation completed in ${timed.duration} with ${messages.errors().size} errors and ${messages.warnings().size} warnings")
      return messages to doc
   }


   /**
    * Compiles the schema of an Orbital workspace, read from its schemas URL
    * (http://host/api/{orgId}/{workspaceId}/schemas)
    */
   private fun loadRemoteTaxi(schemaUrl: String): Pair<List<CompilationError>,TaxiDocument> {
      val timed = measureTimedValue {
         log().info("Loading the schema from $schemaUrl")
         val url = try {
            URI.create(schemaUrl)
         } catch (e: IllegalArgumentException) {
            throw RemoteSchemaException("$schemaUrl isn't a valid URL: ${e.message}", e)
         }
         val sources = OrbitalSchemaSource.fetch(url)
         Compiler(sources).compileWithMessages()
      }
      val (messages, doc) = timed.value
      log().info("Taxi compilation completed in ${timed.duration} with ${messages.errors().size} errors and ${messages.warnings().size} warnings")
      return messages to doc
   }


   protected abstract fun generateCodeForQueries(
      queries: Set<TaxiQlQuery>,
      src: TaxiDocument,
      inlineSourceFiles: List<CodePointCharStream>
   ): List<GeneratedCode>

   /**
    * @param querySourcesGlob .taxi files containing queries, if any
    * @param inlineSources queries passed as strings (eg. extracted from taxiQl(`...`) calls)
    */
   fun generate(
      querySourcesGlob: PathGlob?,
      schema: TaxiDocument,
      inlineSources: List<InlineSource> = emptyList(),
   ): Either<List<CompilationError>, List<GeneratedCode>> {
      val querySourceFiles = querySourcesGlob?.mapEachDirectoryEntry { entry -> CharStreams.fromPath(entry) }
         ?.values?.toList()
         ?: emptyList()

      val inlineSourceFiles = inlineSources.mapIndexed { index, inlineSource ->
         val filename = inlineSource.name
            ?: InlineFiles.getFilenameFromComment(inlineSource.content, default = "inline query ${index + 1}")
         CharStreams.fromString(inlineSource.content, filename)
      }
      val (messages, src) = Compiler(inputs = querySourceFiles + inlineSourceFiles, importSources = listOf(schema))
         .compileWithMessages()
      val result = if (messages.errors().isNotEmpty()) {
         messages.errors().left()
      } else {
         // Queries saved in the schema are compiled in too, but aren't the app's to generate code for
         val schemaQueryNames = schema.queries.map { it.name }.toSet()
         val appQueries = src.queries.filterNot { it.name in schemaQueryNames }.toSet()
         generateCodeForQueries(appQueries, src, inlineSourceFiles).right()
      }
      return result
   }

   fun generateAndWrite(
      sourceGlob: PathGlob?,
      taxiSchema: TaxiDocument,
      outputPath: Path,
      inlineSources: List<InlineSource>
   ): Either<List<CompilationError>, List<Path>> {
      val codeGenResult = generate(sourceGlob, taxiSchema, inlineSources)
      return codeGenResult
         .map { generatedCodeFiles ->
            generatedCodeFiles.map { generatedCode ->
               val path = outputPath.resolve(generatedCode.path)
               path.parent.toFile().mkdirs()
               path.writeText(generatedCode.content)
               log().info("Generated code written to $path")
               path
            }
         }
   }
}

data class GeneratedCode(val path: Path, val content: String)

/**
 * A query passed as a string.
 * @param name where the query came from, used in error messages. Must be unique, as generated code is
 * matched back to its source by name.
 */
data class InlineSource(val content: String, val name: String? = null)
