package lang.taxi.cli.smoke

import io.kotest.matchers.collections.shouldContainExactly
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
   fun `without a terminal to confirm on, carries on, and leaves the version to the start script`(cli: TaxiCli) {
      LocalHttpServer { startScript }.use { server ->
         val directory = cli.project()
         cli.taxi("orbital", "--url", server.url, dir = directory)
            .shouldSucceed()
            .output.shouldContain("stdin is not an interactive terminal - continuing without confirmation")

         directory.resolve("start-script-ran.txt").text().trim().shouldBe("ORBITAL_VERSION=unset")
      }
   }
}
