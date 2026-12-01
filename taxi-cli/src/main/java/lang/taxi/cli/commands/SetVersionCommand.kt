package lang.taxi.cli.commands

import com.beust.jcommander.Parameter
import com.beust.jcommander.Parameters
import com.github.zafarkhaja.semver.Version
import lang.taxi.cli.utils.VersionUpdater
import lang.taxi.cli.UsageException
import lang.taxi.cli.utils.resultLog
import lang.taxi.generators.TaxiProjectEnvironment
import org.springframework.stereotype.Component

@Component
@Parameters(commandDescription = "Sets the version of the taxi project to a specific value")
class SetVersionCommand(private val versionUpdater: VersionUpdater) : ProjectShellCommand {
   @Parameter(required = true, description = "The new version of the project")
   lateinit var version: String

   override val name: String = "set-version"

   override val examples = listOf("taxi set-version 1.2.0")

   override fun execute(environment: TaxiProjectEnvironment) {
      val newVersion: Version = try {
         Version.valueOf(version)
      } catch (e: Exception) {
         throw UsageException("$version is not a valid version. Use a semantic version, such as 1.2.0.", name, cause = e)
      }
      val semVer: Version = Version.valueOf(environment.project.version)

      resultLog.info("Version updated from ${semVer.normalVersion} to $newVersion")
      versionUpdater.write(environment.projectRoot.resolve("taxi.conf"), newVersion.normalVersion)
   }
}
