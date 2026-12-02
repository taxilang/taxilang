package lang.taxi.cli.smoke

import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.paths.shouldExist
import io.kotest.matchers.string.shouldContain
import lang.taxi.cli.smoke.LocalHttpServer.Response
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.io.path.readBytes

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

   /**
    * A project that depends on demo/lib. [more] is added to its taxi.conf.
    */
   private fun TaxiCli.app(more: String = ""): Path = project("app") {
      taxiConf(
         name = "demo/app", more = """
         dependencies: {
            demo/lib: 0.1.0
         }
      """ + more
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

   @Test
   fun `a project can depend on a package installed in the local repository`(cli: TaxiCli) {
      cli.taxi("install", dir = cli.library()).shouldSucceed()

      cli.taxi("build", dir = cli.app())
         .shouldSucceed()
         .output.shouldContain("Compilation succeeded")
   }

   @Test
   fun `a project can depend on a package in a taxihub`(cli: TaxiCli) {
      val library = cli.library()
      cli.taxi("package", dir = library).shouldSucceed()
      val packageFiles = mapOf(
         "/repository/taxi/demo/lib/0.1.0/taxi.conf" to library.resolve("taxi.conf").readBytes(),
         "/repository/taxi/demo/lib/0.1.0/lib-0.1.0.zip" to library.resolve("lib-0.1.0.taxi.zip").readBytes(),
      )
      LocalHttpServer { request ->
         packageFiles[request.path]?.let { Response(200, it, "application/octet-stream") } ?: Response(404)
      }.use { hub ->
         val app = cli.app(
            """
            repositories: [
               { name: "taxihub", url: "${hub.url}/", type: taxihub }
            ]
         """
         )
         cli.taxi("build", dir = app)
            .shouldSucceed()
            .output.shouldContain("Compilation succeeded")

         hub.requests.map { it.toString() }.shouldContainExactlyInAnyOrder(
            "GET /repository/taxi/demo/lib/0.1.0/taxi.conf",
            "GET /repository/taxi/demo/lib/0.1.0/lib-0.1.0.zip",
         )
         cli.home.resolve(".taxi/repository/demo/lib/0.1.0/bundle/taxi.conf").text().shouldContain("name: demo/lib")
      }
   }
}
