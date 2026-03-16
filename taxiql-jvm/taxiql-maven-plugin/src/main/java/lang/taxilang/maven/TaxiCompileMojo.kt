package lang.taxilang.maven

import lang.taxi.Compiler
import lang.taxi.TaxiDocument
import lang.taxi.errors
import lang.taxi.packages.ImporterConfig
import lang.taxi.packages.TaxiSourcesLoader
import org.antlr.v4.runtime.CharStreams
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
import org.taxilang.packagemanager.PackageManager
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths

/**
 * Compiles `.taxiql` query files and generates strongly-typed Java sources.
 *
 * Schema is loaded from a local `taxi.conf` file (or an Orbital server URL — not yet implemented).
 * Query files are discovered recursively in [queryDirectory] and compiled against the schema.
 * Generated sources are written to [outputDirectory] and registered as a Maven compile source root.
 */
@Mojo(name = "generate-sources", defaultPhase = LifecyclePhase.GENERATE_SOURCES)
class TaxiCompileMojo : AbstractMojo() {

   /**
    * Path to the `taxi.conf` file that defines the Taxi schema, or an Orbital server base URL
    * (e.g. `https://my-orbital-server.example.com`).
    *
    * Remote Orbital loading is not yet implemented; supply a local `taxi.conf` path for now.
    */
   @Parameter(property = "taxi.schemaSource", required = true)
   lateinit var schemaSource: String

   /**
    * Directory that is scanned recursively for `.taxiql` query files.
    */
   @Parameter(defaultValue = "\${project.basedir}/src/main/taxiql", property = "taxi.queryDirectory")
   lateinit var queryDirectory: File

   /**
    * Directory where generated Java sources will be written and registered as a compile source root.
    */
   @Parameter(defaultValue = "\${project.build.directory}/generated-sources/taxi", required = true)
   lateinit var outputDirectory: File

   @Parameter(defaultValue = "\${project}", readonly = true, required = true)
   lateinit var project: MavenProject

   // Use Maven's already-initialised aether components rather than bootstrapping
   // a new RepositorySystem via RepositorySystemSupplier, which causes classloader
   // conflicts between Maven's bundled aether and the one in the plugin realm.
   @Component
   lateinit var repositorySystem: RepositorySystem

   @Parameter(defaultValue = "\${repositorySystemSession}", readonly = true)
   lateinit var repoSession: RepositorySystemSession

   @Parameter(defaultValue = "\${project.remoteProjectRepositories}", readonly = true)
   lateinit var remoteRepos: List<RemoteRepository>

   override fun execute() {
      val schema = loadSchema()

      if (!queryDirectory.exists()) {
         log.info("Query directory $queryDirectory does not exist, skipping generation")
         return
      }

      val taxiqlFiles = queryDirectory.walkTopDown()
         .filter { it.isFile && it.extension == "taxiql" }
         .toList()

      if (taxiqlFiles.isEmpty()) {
         log.info("No .taxiql files found in $queryDirectory, skipping generation")
         return
      }

      log.info("Found ${taxiqlFiles.size} .taxiql file(s) in $queryDirectory")

      val inputs = taxiqlFiles.map { CharStreams.fromPath(it.toPath()) }
      val codegen = TaxiQueryCodeGenerator(schema)

      val generated = try {
         codegen.generate(inputs)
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

   private fun loadSchema(): TaxiDocument {
      if (schemaSource.startsWith("http")) {
         throw MojoExecutionException(
            "Remote schema loading from an Orbital server is not yet implemented. " +
               "Please supply a local path to a taxi.conf file via <schemaSource>."
         )
      }

      val configPath = Paths.get(schemaSource)
      if (!Files.exists(configPath)) {
         throw MojoFailureException("Schema source not found: $schemaSource")
      }

      log.info("Loading Taxi schema from $configPath")
      val taxiSources = TaxiSourcesLoader.loadPackageAndDependencies(configPath.toAbsolutePath()) { taxiPackageProject ->
         // Construct PackageManager using Maven's provided RepositorySystem/Session,
         // bypassing RepositorySystemProvider.build() / RepositorySystemSupplier entirely.
         PackageManager(
            ImporterConfig.forProject(taxiPackageProject),
            repositorySystem,
            repoSession
         )
      }
      val (messages, doc) = Compiler(taxiSources).compileWithMessages()

      val errors = messages.errors()
      if (errors.isNotEmpty()) {
         errors.forEach { log.error("Taxi schema error: ${it.detailMessage}") }
         throw MojoFailureException("Taxi schema compilation failed with ${errors.size} error(s)")
      }
      return doc
   }
}

class TaxiCompilationException(message: String, cause: Throwable? = null) : Exception(message, cause)
