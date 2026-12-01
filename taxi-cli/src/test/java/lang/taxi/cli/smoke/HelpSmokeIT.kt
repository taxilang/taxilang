package lang.taxi.cli.smoke

import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test

@SmokeTest
class HelpSmokeIT {

   @Test
   fun `--help prints the options and commands`(cli: TaxiCli) {
      val result = cli.taxi("--help").shouldSucceed()
      result.output.shouldContain("Usage: taxi [options] [command] [command options]")
      result.output.shouldContain("--debug, -d")
      result.output.shouldContain("Commands:")
      // The order of the commands differs between distributions, so don't depend on it
      result.output.shouldContain("build      Builds the current taxi project")
   }

   @Test
   fun `with no arguments, prints the same usage`(cli: TaxiCli) {
      val result = cli.taxi().shouldSucceed()
      result.output.shouldContain("Usage: taxi [options] [command] [command options]")
      result.output.shouldContain("Commands:")
   }

   @Test
   fun `--help after a command is rejected, as it's taken as an argument to the command`(cli: TaxiCli) {
      // Current behaviour: help for one command isn't supported. `taxi --help` lists every command's options.
      val result = cli.taxi("build", "--help").shouldFail()
      result.output.shouldContain("Was passed main parameter '--help' but no main parameter was defined")
   }

   @Test
   fun `a command that needs a project says how to create one`(cli: TaxiCli) {
      val emptyDirectory = cli.project()
      // Current behaviour: logged as an error, but the exit code is 0
      val result = cli.taxi("build", dir = emptyDirectory).shouldSucceed()
      result.output.shouldContain("The build command requires a project to run against.  Try running 'taxi init' to get started")
   }
}
