package lang.taxi.cli.smoke

import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.copyToRecursively
import kotlin.io.path.exists

/**
 * The taxi/rdf package, which declares the annotations on the Taxi converted from RDF files. Every project with RDF
 * files depends on it. It isn't published anywhere yet, so tests install it from its source in this repository.
 */
object RdfAnnotationsPackage {
   private val source: Path = Path.of("../taxi-packages/rdf").toAbsolutePath().normalize()

   /** The line a project with RDF files has in its taxi.conf */
   const val DEPENDENCY = """dependencies: { "taxi/rdf": "0.1.0" }"""

   /** Installs the package into the local repository in the test's home, so projects can depend on it */
   @OptIn(ExperimentalPathApi::class)
   fun installFor(cli: TaxiCli) {
      val copy = cli.directory.resolve("taxi-rdf")
      if (copy.exists()) return
      source.copyToRecursively(copy, followLinks = false, overwrite = false)
      cli.taxi("install", dir = copy).shouldSucceed()
   }
}
