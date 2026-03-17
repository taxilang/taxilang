package lang.taxilang.maven

import lang.taxi.TaxiDocument
import org.apache.maven.plugin.AbstractMojo
import org.apache.maven.plugin.MojoExecutionException
import org.apache.maven.plugin.MojoFailureException
import org.apache.maven.plugins.annotations.Component
import org.apache.maven.plugins.annotations.LifecyclePhase
import org.apache.maven.plugins.annotations.Mojo
import org.apache.maven.plugins.annotations.Parameter
import org.apache.maven.project.MavenProject
import org.eclipse.aether.RepositorySystem
import org.eclipse.aether.RepositorySystemSession
import org.eclipse.aether.repository.RemoteRepository
import java.io.File
import java.nio.file.Paths
import lang.taxi.query.TaxiQlQuery as CompilerQuery

/**
 * Compiles `.taxiql` query files and generates strongly-typed Java sources.
 *
 * Schema is loaded from a local `taxi.conf` file (or an Orbital server URL — not yet implemented).
 * Queries found in the schema defined in [schemaSource] are generated
 * Generated sources are written to [outputDirectory] and registered as a Maven compile source root.
 */
@Mojo(name = "generate-sources", defaultPhase = LifecyclePhase.GENERATE_SOURCES)
open class TaxiCompileMojo : AbstractMojo() {

   /**
    * Path to the `taxi.conf` file that defines the Taxi schema, or an Orbital server base URL
    * (e.g. `https://my-orbital-server.example.com`).
    *
    * Remote Orbital loading is not yet implemented; supply a local `taxi.conf` path for now.
    */
   @Parameter(property = "taxi.schemaSource", required = true)
   lateinit var schemaSource: String

   /**
    * Directory where generated Java sources will be written and registered as a compile source root.
    */
   @Parameter(defaultValue = "\${project.build.directory}/generated-sources/taxi", required = true)
   lateinit var outputDirectory: File

   @Parameter(defaultValue = "\${project}", readonly = true, required = true)
   lateinit var project: MavenProject

   override fun execute() {
      log.info("Starting TaxiQL query generation")
      val (schema, queries) = loadSchema()

      val codegen = TaxiQueryCodeGenerator(schema)

      val generated = try {
         codegen.generate(queries)
      } catch (e: TaxiCompilationException) {
         throw MojoFailureException(e.message)
      }

      outputDirectory.mkdirs()
      generated.forEach { source ->
         val file = outputDirectory.toPath().resolve(source.path).toFile()
         file.parentFile.mkdirs()
         file.writeText(source.content)
         log.debug("  Generated: ${source.path}")
      }

      project.addCompileSourceRoot(outputDirectory.absolutePath)
      log.info("Generation complete: ${generated.size} file(s) written to $outputDirectory")
   }

   private fun loadSchema(): Pair<TaxiDocument, List<CompilerQuery>> {
      if (schemaSource.startsWith("http")) {
         throw MojoExecutionException(
            "Remote schema loading from an Orbital server is not yet implemented. " +
               "Please supply a local path to a taxi.conf file via <schemaSource>."
         )
      }

      val configPath = Paths.get(schemaSource)

      return TaxiMavenProjectBuilder(configPath,log)
         .loadSchemaAndQueriesInSourceRoot()
   }
}

class TaxiCompilationException(message: String, cause: Throwable? = null) : Exception(message, cause)
