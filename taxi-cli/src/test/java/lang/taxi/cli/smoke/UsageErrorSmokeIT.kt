package lang.taxi.cli.smoke

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test

/**
 * A wrong command line is reported in a line or two on stderr, saying what was wrong and what to run next,
 * and exits with 2.
 */
@SmokeTest
class UsageErrorSmokeIT {

   private fun CliResult.shouldBeUsageError(vararg expectedLines: String) {
      shouldFail(2)
      stderr.trim().lines().shouldBe(expectedLines.toList())
      stdout.shouldBe("")
      output.shouldNotContain("Exception")
      output.shouldNotContain("Main options")
   }

   @Test
   fun `an unknown command suggests the closest one`(cli: TaxiCli) {
      cli.taxi("buld").shouldBeUsageError(
         "Unknown command 'buld'. Did you mean 'build'?",
         "Run 'taxi --help' to see the commands."
      )
   }

   @Test
   fun `an unknown option suggests the closest one, and points to the command's help`(cli: TaxiCli) {
      cli.taxi("init", "--nmae", "demo").shouldBeUsageError(
         "Unknown option '--nmae' for 'taxi init'. Did you mean '--name'?",
         "Run 'taxi init --help' for usage."
      )
   }

   @Test
   fun `missing required options are named`(cli: TaxiCli) {
      cli.taxi("import", "rdf").shouldBeUsageError(
         "Missing required options for 'taxi import': --output, --profile.",
         "Run 'taxi import --help' for usage."
      )
   }

   @Test
   fun `a missing argument is described`(cli: TaxiCli) {
      cli.taxi("set-version", dir = cli.project { taxiConf(name = "demo/versions") }).shouldBeUsageError(
         "Missing argument for 'taxi set-version': the new version of the project.",
         "Run 'taxi set-version --help' for usage."
      )
   }

   @Test
   fun `an argument that isn't expected is reported`(cli: TaxiCli) {
      cli.taxi("set-version", "2.0.0", "extra", dir = cli.project { taxiConf(name = "demo/versions") }).shouldBeUsageError(
         "Unexpected argument 'extra' for 'taxi set-version'. It takes only one.",
         "Run 'taxi set-version --help' for usage."
      )
   }

   @Test
   fun `an option without its value is reported`(cli: TaxiCli) {
      cli.taxi("build", "-p").shouldBeUsageError(
         "Option -p needs a value.",
         "Run 'taxi --help' to see the commands."
      )
   }
}
