package lang.taxi.cli.smoke

import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test

@SmokeTest("version-bump", "set-version")
class VersionSmokeIT {

   @Test
   fun `version-bump increments part of the version in taxi conf`(cli: TaxiCli) {
      val project = cli.project { taxiConf(name = "demo/versions", version = "0.1.0") }

      cli.taxi("version-bump", "patch", dir = project)
         .shouldSucceed()
         .output.shouldContain("Version updated from 0.1.0 to 0.1.1")
      project.resolve("taxi.conf").text().shouldContain("version=\"0.1.1\"")

      cli.taxi("version-bump", "minor", dir = project).shouldSucceed()
      project.resolve("taxi.conf").text().shouldContain("version=\"0.2.0\"")
   }

   @Test
   fun `set-version sets the version in taxi conf`(cli: TaxiCli) {
      val project = cli.project { taxiConf(name = "demo/versions", version = "0.1.0") }

      cli.taxi("set-version", "1.2.3", dir = project)
         .shouldSucceed()
         .output.shouldContain("Version updated from 0.1.0 to 1.2.3")
      project.resolve("taxi.conf").text().shouldContain("version=\"1.2.3\"")
   }

   @Test
   fun `set-version rejects a version that isn't semver`(cli: TaxiCli) {
      val project = cli.project { taxiConf(name = "demo/versions", version = "0.1.0") }

      cli.taxi("set-version", "banana", dir = project)
         .shouldFail()
         .output.shouldContain("banana is not a valid version.")
      project.resolve("taxi.conf").text().shouldContain("version: 0.1.0")
   }
}
