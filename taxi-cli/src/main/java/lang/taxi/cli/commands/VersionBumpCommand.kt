package lang.taxi.cli.commands

import com.beust.jcommander.Parameter
import com.beust.jcommander.Parameters
import com.github.zafarkhaja.semver.Version
import lang.taxi.cli.plugins.internal.ReleaseType
import lang.taxi.cli.utils.VersionUpdater
import lang.taxi.cli.UsageException
import lang.taxi.cli.utils.resultLog
import lang.taxi.generators.TaxiProjectEnvironment
import org.springframework.stereotype.Component

@Component
@Parameters(commandDescription = "Updates the current version in taxi.conf using semver")
class VersionBumpCommand(private val versionUpdater: VersionUpdater) : ProjectShellCommand {
   @Parameter(required = true, description = "The part of the version to bump: major, minor or patch")
   lateinit var increment: String

   override val name: String = "version-bump"

   override val examples = listOf("taxi version-bump minor")

   override fun execute(environment: TaxiProjectEnvironment) {
      val releaseType = ReleaseType.parse(increment)
         ?: throw UsageException("Can't bump the '$increment' part of the version. Use major, minor or patch.", name)
      val semVer: Version = Version.valueOf(environment.project.version)

      val newVersion = when (releaseType) {
         ReleaseType.MAJOR -> semVer.incrementMajorVersion().normalVersion
         ReleaseType.MINOR -> semVer.incrementMinorVersion().normalVersion
         ReleaseType.PATCH -> semVer.incrementPatchVersion().normalVersion
      }
      resultLog.info("Version updated from ${semVer.normalVersion} to $newVersion")
      versionUpdater.write(environment.projectRoot.resolve("taxi.conf"), newVersion)
   }
}
