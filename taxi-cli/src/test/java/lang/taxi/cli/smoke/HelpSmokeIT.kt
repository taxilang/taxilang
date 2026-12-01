package lang.taxi.cli.smoke

import io.kotest.matchers.collections.shouldBeSorted
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test

@SmokeTest("help")
class HelpSmokeIT {

   @Test
   fun `--help prints the usage, the options for taxi, and one line per command in alphabetical order`(cli: TaxiCli) {
      val directory = cli.project()
      val result = cli.taxi("--help", dir = directory).shouldSucceed()
      result.stdout.shouldContain("Usage: taxi [options] <command> [command options]")
      result.stdout.shouldContain("-d, --debug")
      result.stdout.shouldContain(Regex("-p, --project <value> +The directory of the taxi project \\(default: the current directory\\)"))
      result.stdout.shouldContain("Commands:")
      result.stdout.shouldContain(Regex("\n  build +Builds the current taxi project\n"))
      result.stdout.shouldContain("Run 'taxi <command> --help' to see a command's options.")
      // Not every command's options, and not the directory it was run in
      result.stdout.shouldNotContain("--includeOrbital")
      result.stdout.shouldNotContain("Main options")
      result.stdout.shouldNotContain(directory.toString())

      val commands = result.stdout.lineSequence()
         .dropWhile { it != "Commands:" }.drop(1)
         .takeWhile { it.isNotBlank() }
         .filter { it.startsWith("  ") && !it.startsWith("   ") }
         .map { it.trim().substringBefore(" ") }
         .toList()
      commands.shouldContain("build")
      commands.shouldBeSorted()
   }

   @Test
   fun `with no arguments, -h, or help, prints the same help`(cli: TaxiCli) {
      val help = cli.taxi("--help").shouldSucceed().stdout
      cli.taxi().shouldSucceed().stdout.shouldBe(help)
      cli.taxi("-h").shouldSucceed().stdout.shouldBe(help)
      cli.taxi("help").shouldSucceed().stdout.shouldBe(help)
   }

   @Test
   fun `help for a command, before or after the command, shows its options and an example`(cli: TaxiCli) {
      val help = cli.taxi("init", "--help").shouldSucceed().stdout
      help.shouldContain("Usage: taxi init [options]")
      help.shouldContain("Creates a new taxi project in the current directory")
      help.shouldContain("--group <value>")
      help.shouldContain("--includeOrbital <true|false>")
      help.shouldContain("Example:\n  taxi init --group com.acme")

      cli.taxi("init", "-h").shouldSucceed().stdout.shouldBe(help)
      cli.taxi("help", "init").shouldSucceed().stdout.shouldBe(help)
      cli.taxi("--help", "init").shouldSucceed().stdout.shouldBe(help)
   }

   @Test
   fun `help for a command that needs a project works outside one`(cli: TaxiCli) {
      cli.taxi("build", "--help", dir = cli.project())
         .shouldSucceed()
         .stdout.shouldContain("Usage: taxi build")
   }

   @Test
   fun `help for a command doesn't need its required options`(cli: TaxiCli) {
      val help = cli.taxi("import", "--help").shouldSucceed().stdout
      help.shouldContain("Usage: taxi import [options] <format>")
      help.shouldContain(Regex("--profile <value> +Required. The import profile"))
   }

   @Test
   fun `help works in a directory with a broken taxi conf`(cli: TaxiCli) {
      val project = cli.project { file("taxi.conf", "name: demo/broken\nplugins: {") }
      cli.taxi("--help", dir = project).shouldSucceed().stdout.shouldContain("Commands:")
      cli.taxi("--version", dir = project).shouldSucceed()
   }

   @Test
   fun `help for a command that doesn't exist is a usage error`(cli: TaxiCli) {
      cli.taxi("help", "buld")
         .shouldFail(2)
         .stderr.shouldContain("Unknown command 'buld'. Did you mean 'build'?")
   }

   @Test
   fun `--help with a command that doesn't exist is the same usage error as without it`(cli: TaxiCli) {
      val withoutHelp = cli.taxi("buld").shouldFail(2)
      withoutHelp.stderr.shouldContain("Unknown command 'buld'. Did you mean 'build'?")
      listOf(listOf("buld", "--help"), listOf("--help", "buld"), listOf("-h", "buld"), listOf("-p", ".", "buld", "-h")).forEach { args ->
         val result = cli.taxi(*args.toTypedArray()).shouldFail(2)
         result.stderr.shouldBe(withoutHelp.stderr)
         result.stdout.shouldBe("")
      }
   }

   @Test
   fun `help for a command with a required argument works`(cli: TaxiCli) {
      listOf("set-version", "version-bump").forEach { command ->
         cli.taxi(command, "--help").shouldSucceed().stdout.shouldContain("Usage: taxi $command")
         cli.taxi("--help", command).shouldSucceed().stdout.shouldContain("Usage: taxi $command")
         cli.taxi("help", command).shouldSucceed().stdout.shouldContain("Usage: taxi $command")
      }
   }
}
