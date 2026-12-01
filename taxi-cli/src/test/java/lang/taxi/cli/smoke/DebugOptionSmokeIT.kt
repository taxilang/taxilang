package lang.taxi.cli.smoke

import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test

/**
 * Every run logs to .taxi/debug.log in the directory it runs in. `--debug` (before the command) adds debug logging.
 */
@SmokeTest
class DebugOptionSmokeIT {

   @Test
   fun `--debug adds debug logging to the log file`(cli: TaxiCli) {
      val project = cli.sample("references-std-lib")
      cli.taxi("--debug", "build", dir = project)
         .shouldSucceed()
         .output.shouldContain("Debug logging enabled")

      val log = project.resolve(".taxi/debug.log").text()
      log.shouldContain("DEBUG")
      log.shouldContain("Reading config at")
   }

   @Test
   fun `without --debug, the log file has no debug logging`(cli: TaxiCli) {
      val project = cli.sample("references-std-lib")
      cli.taxi("build", dir = project).shouldSucceed()

      project.resolve(".taxi/debug.log").text().shouldNotContain("DEBUG")
   }

   @Test
   @OnlyOn(Distribution.JAVA, reason = "Spring evaluates its auto-configuration conditions at runtime only on the JVM; the native binary has them evaluated at build time")
   fun `--debug also prints Spring's conditions report`(cli: TaxiCli) {
      cli.taxi("--debug", "build", dir = cli.sample("references-std-lib"))
         .shouldSucceed()
         .output.shouldContain("CONDITIONS EVALUATION REPORT")
   }

   @Test
   @OnlyOn(Distribution.NATIVE, reason = "Spring evaluates its auto-configuration conditions at runtime only on the JVM; the native binary has them evaluated at build time")
   fun `--debug doesn't print Spring's conditions report`(cli: TaxiCli) {
      cli.taxi("--debug", "build", dir = cli.sample("references-std-lib"))
         .shouldSucceed()
         .output.shouldNotContain("CONDITIONS EVALUATION REPORT")
   }

   @Test
   fun `--debug after the command is rejected`(cli: TaxiCli) {
      // Current behaviour: options for the CLI as a whole must come before the command
      cli.taxi("build", "--debug", dir = cli.sample("references-std-lib"))
         .shouldFail()
         .output.shouldContain("Was passed main parameter '--debug'")
   }
}
