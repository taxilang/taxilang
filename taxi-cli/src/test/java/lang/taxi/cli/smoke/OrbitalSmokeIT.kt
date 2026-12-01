package lang.taxi.cli.smoke

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.paths.shouldNotExist
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import lang.taxi.cli.smoke.LocalHttpServer.Response
import org.junit.jupiter.api.Test

/**
 * `taxi orbital` downloads a start script and runs it with bash. Here the script comes from a server
 * started by the test, and only writes a file saying it ran, so nothing real is launched.
 */
@SmokeTest("orbital")
class OrbitalSmokeIT {

   private val startScript = Response(200, """echo "ORBITAL_VERSION=${'$'}{ORBITAL_VERSION:-unset}" > start-script-ran.txt""")

   @Test
   fun `downloads and runs the start script, passing the version asked for`(cli: TaxiCli) {
      LocalHttpServer { startScript }.use { server ->
         val directory = cli.project()
         cli.taxi("orbital", "--yes", "--url", server.url, "--version", "9.9.9", dir = directory)
            .shouldSucceed()
            .output.shouldContain("Running start script")

         server.requests.map { it.toString() }.shouldContainExactly("GET /start.sh")
         directory.resolve("start-script-ran.txt").text().trim().shouldBe("ORBITAL_VERSION=9.9.9")
      }
   }

   @Test
   fun `without a version, leaves the version to the start script`(cli: TaxiCli) {
      LocalHttpServer { startScript }.use { server ->
         val directory = cli.project()
         cli.taxi("orbital", "--yes", "--url", server.url, dir = directory).shouldSucceed()

         directory.resolve("start-script-ran.txt").text().trim().shouldBe("ORBITAL_VERSION=unset")
      }
   }

   @Test
   fun `without a terminal to confirm on, doesn't run the start script unless --yes is given`(cli: TaxiCli) {
      LocalHttpServer { startScript }.use { server ->
         val directory = cli.project()
         val result = cli.taxi("orbital", "--url", server.url, dir = directory).shouldFail(2)
         result.stderr.shouldContain("Didn't run the Orbital start script: it needs confirming, and there's no terminal to confirm on.")
         result.stderr.shouldContain("To run it without confirming, pass --yes: taxi orbital --yes")

         server.requests.shouldBeEmpty()
         directory.resolve("start-script-ran.txt").shouldNotExist()
      }
   }

   @Test
   fun `exits with the start script's exit code when it fails`(cli: TaxiCli) {
      LocalHttpServer { Response(200, "exit 3") }.use { server ->
         cli.taxi("orbital", "--yes", "--url", server.url, dir = cli.project())
            .shouldFail(3)
            .stderr.shouldContain("The Orbital start script failed, with exit code 3.")
      }
   }
}
