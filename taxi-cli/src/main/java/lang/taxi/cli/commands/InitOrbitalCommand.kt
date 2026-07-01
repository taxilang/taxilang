package lang.taxi.cli.commands

import com.beust.jcommander.Parameter
import com.beust.jcommander.Parameters
import lang.taxi.cli.utils.log
import lang.taxi.generators.TaxiEnvironment
import org.jline.reader.LineReader
import org.springframework.stereotype.Component
import java.net.URI


@Component
@Parameters(commandDescription = "Downloads and runs the Orbital start script to launch a local developers instance of Orbital")
class InitOrbitalCommand(private val prompt: LineReader) : ProjectlessShellCommand {
   override val name: String = "orbital"

   @Parameter(
      names = ["-v", "--version"],
      required = false,
      description = "The version of Orbital to use.  Defaults to latest if not provided"
   )
   var orbitalVersion: String = "latest"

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
         prompt.readLine("Press enter to continue (or Ctrl+C to cancel)... ")
      }

      log().info("Downloading start script from $scriptUrl")
      val script = URI.create(scriptUrl).toURL().readText()

      log().info("Running start script")
      val process = ProcessBuilder("bash")
         .directory(environment.projectRoot.toFile())
         .redirectOutput(ProcessBuilder.Redirect.INHERIT)
         .redirectError(ProcessBuilder.Redirect.INHERIT)
         .also { it.environment()["ORBITAL_VERSION"] = orbitalVersion }
         .start()

      process.outputStream.use { it.write(script.toByteArray()) }
      val exitCode = process.waitFor()

      if (exitCode != 0) {
         log().error("The Orbital start script exited with code $exitCode")
      }
   }
}
