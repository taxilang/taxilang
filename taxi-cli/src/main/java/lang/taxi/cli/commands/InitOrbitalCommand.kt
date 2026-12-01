package lang.taxi.cli.commands

import com.beust.jcommander.Parameter
import com.beust.jcommander.Parameters
import lang.taxi.cli.CliOptions
import lang.taxi.cli.CommandFailedException
import lang.taxi.cli.UsageException
import lang.taxi.cli.utils.Terminals
import lang.taxi.cli.utils.log
import lang.taxi.cli.utils.readLineOrNull
import lang.taxi.generators.TaxiEnvironment
import org.jline.reader.LineReader
import org.springframework.stereotype.Component
import java.net.URI


@Component
@Parameters(commandDescription = "Downloads and runs the Orbital start script to launch a local developers instance of Orbital")
class InitOrbitalCommand(private val prompt: LineReader, private val options: CliOptions) : ProjectlessShellCommand {
   override val name: String = "orbital"

   override val examples = listOf("taxi orbital", "taxi orbital --yes --version 0.36.0")

   // Null means "don't set ORBITAL_VERSION": the start script then uses its own default tag, so
   // `taxi orbital` and `curl ... | bash` launch the same build (ORB-1252). Previously this was
   // "latest" while the script defaulted to "next".
   @Parameter(
      names = ["-v", "--version"],
      required = false,
      description = "The version of Orbital to use.  If not provided, the start script's own default is used"
   )
   var orbitalVersion: String? = null

   @Parameter(
      names = ["-u", "--url"],
      required = false,
      description = "Specifies the url to download the start script from.  Defaults to start.orbitalhq.com"
   )
   var url: String = "https://start.orbitalhq.com"

   @Parameter(
      names = ["-y", "--yes"],
      required = false,
      description = "Skip the confirmation prompt and run the start script immediately. Needed when there's no terminal to confirm on (eg., in a script)"
   )
   var skipConfirmation: Boolean = false

   override fun execute(environment: TaxiEnvironment) {
      val scriptUrl = "$url/start.sh"

      log().info("This will download and run the Orbital start script from $scriptUrl")
      log().info("It's equivalent to running:")
      log().info("   curl -sSL $scriptUrl | bash")

      if (!skipConfirmation) {
         confirm(inTerminal = Terminals.isInteractive)
      }

      log().info("Downloading start script from $scriptUrl")
      val script = URI.create(scriptUrl).toURL().readText()

      log().info("Running start script")
      val process = ProcessBuilder("bash")
         .directory(environment.projectRoot.toFile())
         .redirectOutput(ProcessBuilder.Redirect.INHERIT)
         .redirectError(ProcessBuilder.Redirect.INHERIT)
         .also { it.environment().putAll(startScriptEnvironment()) }
         .start()

      process.outputStream.use { it.write(script.toByteArray()) }
      val exitCode = process.waitFor()

      if (exitCode != 0) {
         // Exits with the script's own exit code, so a script running taxi orbital sees why it failed
         throw CommandFailedException("The Orbital start script failed, with exit code $exitCode.", exitCode = exitCode)
      }
   }

   /**
    * Waits for the user to press enter. The start script is downloaded from the internet and starts
    * Docker containers, so it's only run without asking when --yes is given. When there's nobody to ask
    * (no terminal, as when a script or an agent runs taxi, or --quiet) it fails, saying to pass --yes.
    */
   internal fun confirm(inTerminal: Boolean) {
      val whyNotConfirmed = when {
         options.quietMode -> "prompting is turned off (--quiet)"
         !inTerminal -> "there's no terminal to confirm on"
         prompt.readLineOrNull("Press enter to continue (or Ctrl+C to cancel)... ") == null -> "stdin was closed"
         else -> return
      }
      throw UsageException(
         "Didn't run the Orbital start script: it needs confirming, and $whyNotConfirmed.",
         name,
         hint = "To run it without confirming, pass --yes: taxi orbital --yes"
      )
   }

   /**
    * Environment variables passed to the start script. ORBITAL_VERSION is only set when the
    * user asked for a specific version; otherwise the script's own default applies.
    */
   internal fun startScriptEnvironment(): Map<String, String> {
      return orbitalVersion?.let { mapOf("ORBITAL_VERSION" to it) } ?: emptyMap()
   }
}
