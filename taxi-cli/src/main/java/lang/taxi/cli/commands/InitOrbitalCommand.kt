package lang.taxi.cli.commands

import com.beust.jcommander.Parameter
import com.beust.jcommander.Parameters
import lang.taxi.cli.utils.log
import lang.taxi.cli.utils.readLineOrNull
import lang.taxi.generators.TaxiEnvironment
import org.jline.reader.LineReader
import org.springframework.stereotype.Component
import java.net.URI


@Component
@Parameters(commandDescription = "Downloads and runs the Orbital start script to launch a local developers instance of Orbital")
class InitOrbitalCommand(private val prompt: LineReader) : ProjectlessShellCommand {
   override val name: String = "orbital"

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
      description = "Skip the confirmation prompt and run the start script immediately."
   )
   var skipConfirmation: Boolean = false

   override fun execute(environment: TaxiEnvironment) {
      val scriptUrl = "$url/start.sh"

      log().info("This will download and run the Orbital start script from $scriptUrl")
      log().info("It's equivalent to running:")
      log().info("   curl -sSL $scriptUrl | bash")

      if (!skipConfirmation) {
         confirm()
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
         log().error("The Orbital start script exited with code $exitCode")
      }
   }

   /**
    * Waits for the user to press enter. When stdin is not an interactive terminal there is
    * nobody to ask, so this carries on rather than crashing with an EndOfFileException.
    */
   internal fun confirm() {
      val answer = prompt.readLineOrNull("Press enter to continue (or Ctrl+C to cancel)... ")
      if (answer == null) {
         log().info("stdin is not an interactive terminal - continuing without confirmation")
      }
   }

   /**
    * Environment variables passed to the start script. ORBITAL_VERSION is only set when the
    * user asked for a specific version; otherwise the script's own default applies.
    */
   internal fun startScriptEnvironment(): Map<String, String> {
      return orbitalVersion?.let { mapOf("ORBITAL_VERSION" to it) } ?: emptyMap()
   }
}
