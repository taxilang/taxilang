package lang.taxilang.maven

import lang.taxi.TaxiDocument
import org.apache.maven.plugin.AbstractMojo
import org.apache.maven.plugin.MojoExecutionException
import org.apache.maven.plugin.MojoFailureException
import org.apache.maven.plugins.annotations.LifecyclePhase
import org.apache.maven.plugins.annotations.Mojo
import org.apache.maven.plugins.annotations.Parameter
import org.apache.maven.project.MavenProject
import java.io.File
import java.net.URI
import lang.taxi.query.TaxiQlQuery as CompilerQuery

/**
 * Compiles `.taxiql` query files and generates strongly-typed Java sources.
 *
 * Schema is loaded from a local `taxi.conf` file (or an Orbital server URL — not yet implemented).
 * Queries found in the schema defined in [taxiConfPath] are generated
 * Generated sources are written to [outputDirectory] and registered as a Maven compile source root.
 */
@Mojo(name = "generate-sources", defaultPhase = LifecyclePhase.GENERATE_SOURCES)
open class TaxiCompileMojo : AbstractMojo() {

   /**
    * Path to the `taxi.conf` file that defines the Taxi schema of the local project
    * (ie., the project containing the queries that should be compiled)
    */
   @Parameter(property = "taxi.taxiConfPath", required = true, defaultValue = $$"${project.basedir}/src/main/taxi/taxi.conf")
   lateinit var taxiConfPath: File

   /**
    * Base url of a remote Orbital server to load a schema from.
    * (eg: https://orbital.acme.internal or http://localhost:9022)
    * (ie., the project containing the queries that should be compiled)
    */
   @Parameter(property = "taxi.remote.url", required = false)
   var remoteUrl: URI? = null

   @Parameter(property = "taxi.remote.authHeaderName", required = false, defaultValue = "Authorization")
   var remoteAuthHeaderName: String? = null


   @Parameter(property = "taxi.remote.authHeaderValue", required = false)
   var remoteAuthHeaderValue: String? = null

   /**
    * Directory where generated Java sources will be written and registered as a compile source root.
    */
   @Parameter(defaultValue = $$"${project.build.directory}/generated-sources/taxi", required = true)
   lateinit var outputDirectory: File

   @Parameter(defaultValue = $$"${project}", readonly = true, required = true)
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
      val configPath = taxiConfPath.toPath()

      return TaxiMavenProjectBuilder(OrbitalSchemaLoader(log), log)
         .loadSchemaAndQueriesInSourceRoot(configPath, remoteUrl, remoteAuthHeaderName, remoteAuthHeaderValue)
   }
}

class TaxiCompilationException(message: String, cause: Throwable? = null) : Exception(message, cause)
