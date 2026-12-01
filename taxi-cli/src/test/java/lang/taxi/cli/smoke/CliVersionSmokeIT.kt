package lang.taxi.cli.smoke

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldMatch
import org.junit.jupiter.api.Test

/**
 * The version of taxi itself. (For the version of a project, see [VersionSmokeIT].)
 */
@SmokeTest("version")
class CliVersionSmokeIT {

   @Test
   fun `--version and version print the version of taxi and nothing else`(cli: TaxiCli) {
      val version = cli.taxi("--version").shouldSucceed().stdout
      version.trim().shouldMatch(Regex("""taxi \d+\.\d+\.\d+(-SNAPSHOT)?( @[0-9a-f]+)?"""))
      cli.taxi("version").shouldSucceed().stdout.shouldBe(version)
   }

   @Test
   fun `init keeps its own --version option (as does orbital, see OrbitalSmokeIT)`(cli: TaxiCli) {
      val project = cli.project()
      cli.taxi("init", "--group", "demo", "--name", "versioned", "--version", "2.3.4", "--includeOrbital", "false", dir = project)
         .shouldSucceed()
      project.resolve("taxi.conf").text().shouldContain("version: 2.3.4")
   }
}
