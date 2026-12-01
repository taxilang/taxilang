package lang.taxi.cli.smoke

import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test

/**
 * Every run logs to .taxi/debug.log in the directory it runs in. `--debug` (before or after the command) adds debug logging,
 * and prints the stack trace of a failure.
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
   fun `--debug can also come after the command`(cli: TaxiCli) {
      cli.taxi("build", "--debug", dir = cli.sample("references-std-lib"))
         .shouldSucceed()
         .output.shouldContain("Debug logging enabled")
   }

   @Test
   fun `a failure prints only its message, and its stack trace goes to the log file`(cli: TaxiCli) {
      val project = cli.project { taxiConf(name = "demo/versions") }
      val result = cli.taxi("version-bump", "sideways", dir = project).shouldFail(2)
      result.stderr.shouldContain("Can't bump the 'sideways' part of the version. Use major, minor or patch.")
      result.output.shouldNotContain("UsageException")
      result.output.shouldNotContain("\tat ")

      project.resolve(".taxi/debug.log").text().shouldContain("lang.taxi.cli.UsageException: Can't bump the 'sideways' part")
   }

   @Test
   fun `with --debug, a failure also prints its stack trace`(cli: TaxiCli) {
      val project = cli.project { taxiConf(name = "demo/versions") }
      cli.taxi("version-bump", "sideways", "--debug", dir = project)
         .shouldFail(2)
         .stderr.shouldContain("lang.taxi.cli.UsageException: Can't bump the 'sideways' part")
   }
}
