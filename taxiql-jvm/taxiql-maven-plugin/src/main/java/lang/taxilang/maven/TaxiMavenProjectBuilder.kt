package lang.taxilang.maven

import lang.taxi.CompilationError
import lang.taxi.Compiler
import lang.taxi.TaxiDocument
import lang.taxi.errors
import lang.taxi.packages.TaxiSourcesLoader
import lang.taxi.query.TaxiQlQuery
import lang.taxi.sources.SourceCode
import org.apache.maven.plugin.MojoFailureException
import org.apache.maven.plugin.logging.Log
import org.apache.maven.plugin.logging.SystemStreamLog
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.toPath

class TaxiMavenProjectBuilder(
   val schemaLoader: OrbitalSchemaLoader,
   val log: Log = SystemStreamLog(),
) {

   /**
    * Returns the full compiled taxi query, along with ONLY the TaxiQL queries
    * that were provided in configured source directory.
    *
    * If queries were defined in import sources, they are not included.
    */
   fun loadSchemaAndQueriesInSourceRoot(
      pathToConfFile: Path,
      remoteUrl: URI? = null,
      remoteAuthHeaderName: String? = null,
      remoteAuthHeaderValue: String? = null
   ): Pair<TaxiDocument, List<TaxiQlQuery>> {
      val importSources = if (remoteUrl != null) {
         loadRemoteSchema(remoteUrl, remoteAuthHeaderName, remoteAuthHeaderValue)
      } else emptyList()

      if (!Files.exists(pathToConfFile)) {
         throw MojoFailureException("Expected a taxi.conf file, but one was not found: $pathToConfFile")
      }
      log.info("Loading Taxi schema from $pathToConfFile")
      val taxiProject =
         TaxiSourcesLoader.loadPackageAndDependencies(pathToConfFile.toAbsolutePath())
      val (messages, taxiSchema) = Compiler(taxiProject, importSources = importSources).compileWithMessages()

      failIfHasCompilationErrors(messages)
      if (taxiProject.project.sourceRootPath == null) {
         throw MojoFailureException("An internal configuration error occurred: taxiProject.project.sourceRootPath is null")
      }
      val sourceRoot = taxiProject.project.sourceRootPath!!

      // We only want to load queries in the source root, not any that were from an imported
      // source (like a query loaded from an Orbital instance)
      val queriesInSourceRoot = taxiSchema.queries.filter { query ->
         query.compilationUnits.any {
            val uri = try {
               URI.create(it.source.sourceName)
            } catch (e: Exception) {
               return@any false
            }
            uri.toPath().startsWith(sourceRoot)
         }
      }

      return taxiSchema to queriesInSourceRoot
   }

   private fun failIfHasCompilationErrors(messages: List<CompilationError>) {
      val errors = messages.errors()
      if (errors.isNotEmpty()) {
         errors.forEach { log.error("Taxi schema error: ${it.detailMessage}") }
         throw MojoFailureException("Taxi schema compilation failed with ${errors.size} error(s)")
      }
   }

   private fun loadRemoteSchema(
      remoteUrl: URI,
      remoteAuthHeaderName: String?,
      remoteAuthHeaderValue: String?
   ): List<TaxiDocument> {
      val versionedSources = schemaLoader.load(remoteUrl, remoteAuthHeaderName, remoteAuthHeaderValue)
      val sourceCodes = versionedSources.map { SourceCode(it.name, it.content, language = it.language) }
      val (messages, schema) = Compiler(sourceCodes)
         .compileWithMessages()
      failIfHasCompilationErrors(messages)
      return listOf(schema)
   }
}

