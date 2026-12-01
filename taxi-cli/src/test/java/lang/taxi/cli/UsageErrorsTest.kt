package lang.taxi.cli

import com.beust.jcommander.JCommander
import com.beust.jcommander.ParameterException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import lang.taxi.cli.commands.ImportCommand
import lang.taxi.cli.commands.InitCommand
import lang.taxi.cli.commands.SetVersionCommand
import lang.taxi.cli.utils.VersionUpdater
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock

class UsageErrorsTest {

   @Test
   fun `an unknown command suggests the closest one`() {
      usageError("buld").message shouldBe "Unknown command 'buld'. Did you mean 'build'?"
   }

   @Test
   fun `an unknown command with nothing close has no suggestion, and points to the help`() {
      val error = usageError("frobnicate")
      error.message shouldBe "Unknown command 'frobnicate'."
      error.hint shouldBe "Run 'taxi --help' to see the commands."
      error.exitCode shouldBe ExitCodes.USAGE_ERROR
   }

   @Test
   fun `an unknown option before the command is reported as an option`() {
      usageError("--debgu").message shouldBe "Unknown option '--debgu'. Did you mean '--debug'?"
   }

   @Test
   fun `an unknown option for a command names the command, and suggests the closest option`() {
      val error = usageError("init", "--nmae", "foo")
      error.message shouldBe "Unknown option '--nmae' for 'taxi init'. Did you mean '--name'?"
      error.hint shouldBe "Run 'taxi init --help' for usage."
   }

   @Test
   fun `an argument a command doesn't take is reported`() {
      usageError("build", "extra").message shouldBe "Unexpected argument 'extra' for 'taxi build'."
      usageError("set-version", "2.0.0", "extra").message shouldBe "Unexpected argument 'extra' for 'taxi set-version'. It takes only one."
   }

   @Test
   fun `missing required options are named`() {
      usageError("import", "rdf").message shouldBe "Missing required options for 'taxi import': --output, --profile."
      usageError("import", "rdf", "--output", "out").message shouldBe "Missing required option for 'taxi import': --profile."
   }

   @Test
   fun `a missing argument is described`() {
      usageError("set-version").message shouldBe "Missing argument for 'taxi set-version': the new version of the project."
   }

   @Test
   fun `an option without its value is reported`() {
      usageError("init", "--name").message shouldBe "Option --name needs a value."
   }

   private fun usageError(vararg args: String): UsageException {
      val commander = JCommander.newBuilder().programName("taxi").addObject(CliOptions()).build()
      mapOf(
         "build" to Any(),
         "init" to InitCommand(mock { }, CliOptions()),
         "import" to ImportCommand(),
         "set-version" to SetVersionCommand(VersionUpdater()),
      ).forEach { (name, command) -> commander.addCommand(name, listOf(command, CliOptions())) }
      val error = shouldThrow<ParameterException> { commander.parse(*args) }
      return UsageErrors.describe(error, commander)
   }
}
