package lang.taxilang.maven

import lang.taxi.Compiler
import lang.taxi.TaxiDocument
import lang.taxi.errors
import lang.taxi.packages.ImporterConfig
import lang.taxi.packages.TaxiSourcesLoader
import lang.taxi.query.TaxiQlQuery
import org.apache.maven.plugin.MojoFailureException
import org.apache.maven.plugin.logging.Log
import org.apache.maven.plugin.logging.SystemStreamLog
import org.eclipse.aether.RepositorySystem
import org.eclipse.aether.RepositorySystemSession
import org.taxilang.packagemanager.PackageManager
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.toPath

class TaxiMavenProjectBuilder(
   val pathToConfFile: Path,
   val log: Log = SystemStreamLog(),
) {

   /**
    * Returns the full compiled taxi query, along with ONLY the TaxiQL queries
    * that were provided in configured source directory.
    *
    * If queries were defined in import sources, they are not included.
    */
   fun loadSchemaAndQueriesInSourceRoot(): Pair<TaxiDocument, List<TaxiQlQuery>> {
      if (!Files.exists(pathToConfFile)) {
         throw MojoFailureException("Expected a taxi.conf file, but one was not found: $pathToConfFile")
      }
      log.info("Loading Taxi schema from $pathToConfFile")
      val taxiProject =
         TaxiSourcesLoader.loadPackageAndDependencies(pathToConfFile.toAbsolutePath())
      val (messages, taxiSchema) = Compiler(taxiProject).compileWithMessages()

      val errors = messages.errors()
      if (errors.isNotEmpty()) {
         errors.forEach { log.error("Taxi schema error: ${it.detailMessage}") }
         throw MojoFailureException("Taxi schema compilation failed with ${errors.size} error(s)")
      }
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
}
