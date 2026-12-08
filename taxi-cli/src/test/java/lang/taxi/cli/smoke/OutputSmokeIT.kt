package lang.taxi.cli.smoke

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import kotlin.io.path.deleteExisting

/**
 * What taxi prints, whatever the command. The smoke tests run taxi with its output going to files, as a
 * script or an agent would.
 */
@SmokeTest
class OutputSmokeIT {

   @Test
   fun `output going to a file isn't coloured`(cli: TaxiCli) {
      val result = cli.taxi("build", dir = cli.sample("references-std-lib")).shouldSucceed()
      result.wroteColourCodes.shouldBe(false)
   }

   @Test
   fun `a build prints the result, without a banner or dependency resolution noise or JDK warnings`(cli: TaxiCli) {
      val result = cli.taxi("build", dir = cli.sample("references-std-lib")).shouldSucceed()
      result.stdout.shouldContain("Compilation succeeded")
      result.output.shouldNotContain(Regex("Taxi \\d"))
      result.output.shouldNotContain("Fetching dependencies")
      result.output.shouldNotContain("Attempting to resolve")
      result.output.shouldNotContain("sun.misc.Unsafe")
      result.output.shouldNotContain("WARNING:")
   }

   @Test
   fun `quiet mode prints only the result`(cli: TaxiCli) {
      // Writing the lock file of RDF files is an info line
      RdfAnnotationsPackage.installFor(cli)
      val project = cli.project {
         file("taxi.conf", "name: demo/quiet\nversion: 0.1.0\nadditionalSources: { \"@taxi/rdf\" = \"rdf/*.ttl\" }\n${RdfAnnotationsPackage.DEPENDENCY}")
         file("rdf/fi.ttl", "<https://ontology.acme.example/fi/Bond> a <http://www.w3.org/2002/07/owl#Class> .")
      }
      val lockFile = project.resolve("rdf/ontology-import.lock.json")
      cli.taxi("build", dir = project).shouldSucceed()
         .stdout.shouldContain("Wrote rdf/ontology-import.lock.json")

      lockFile.deleteExisting()
      val quiet = cli.taxi("-q", "build", dir = project).shouldSucceed()
      quiet.stdout.trim().shouldBe("Compilation succeeded")
      quiet.stderr.shouldBe("")
      lockFile.deleteExisting()
      cli.taxi("build", "--quiet", dir = project).shouldSucceed().stdout.trim().shouldBe("Compilation succeeded")
   }

   @Test
   fun `quiet mode still prints errors`(cli: TaxiCli) {
      val project = cli.project {
         taxiConf(name = "demo/errors")
         file("src/bad.taxi", "model Person { name : Nme }")
      }
      val result = cli.taxi("build", "-q", dir = project).shouldFail(1)
      result.stderr.shouldContain("src/bad.taxi:1:23: error: Nme is not a defined type")
      result.stderr.shouldContain("Build failed: 1 error")
   }

   @Test
   fun `quiet mode doesn't prompt, and names the option to pass instead`(cli: TaxiCli) {
      val project = cli.project()
      val result = cli.taxi("init", "-q", "--group", "demo", dir = project, stdin = "answer\nanswer\n").shouldFail(2)
      result.stderr.shouldContain("No value provided for 'Project name' and prompting is turned off (--quiet). Pass it with --name")
      result.stdout.shouldNotContain("Project name")
   }
}
