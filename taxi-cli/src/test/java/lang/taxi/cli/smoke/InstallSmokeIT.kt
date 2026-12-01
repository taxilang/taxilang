package lang.taxi.cli.smoke

import io.kotest.matchers.paths.shouldExist
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.nio.file.Path

@SmokeTest("install")
class InstallSmokeIT {

   private fun TaxiCli.library(): Path = project("lib") {
      taxiConf(name = "demo/lib")
      file("src/lib.taxi", "namespace demo.lib\ntype CustomerId inherits String")
   }

   @Test
   fun `builds the project and installs it into the local repository in the user's home`(cli: TaxiCli) {
      val result = cli.taxi("install", dir = cli.library()).shouldSucceed()
      result.output.shouldContain("Compilation succeeded")
      result.output.shouldContain("Installed  demo/lib/0.1.0")

      val installed = cli.home.resolve(".taxi/repository/demo/lib/0.1.0")
      installed.resolve("lib-0.1.0.zip").shouldExist()
      installed.resolve("bundle/taxi.conf").text().shouldContain("name: demo/lib")
   }

   @Test
   fun `a project can depend on a package installed in the local repository`(cli: TaxiCli) {
      cli.taxi("install", dir = cli.library()).shouldSucceed()

      val app = cli.project("app") {
         taxiConf(
            name = "demo/app", more = """
            dependencies: {
               demo/lib: 0.1.0
            }
         """
         )
         file(
            "src/app.taxi", """
            import demo.lib.CustomerId
            model Customer {
               id : CustomerId
            }
         """
         )
      }
      cli.taxi("build", dir = app)
         .shouldSucceed()
         .output.shouldContain("Compilation succeeded")
   }
}
