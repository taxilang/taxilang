package lang.taxi.cli.smoke

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.string.shouldContain
import lang.taxi.cli.smoke.LocalHttpServer.Response
import org.junit.jupiter.api.Test

/**
 * Publishes to servers started by the test, standing in for a Nexus package repository and TaxiHub.
 */
@SmokeTest("publish", "publish-plugin")
class PublishSmokeIT {

   private fun TaxiCli.projectPublishingTo(repositoryUrl: String) = project {
      taxiConf(
         name = "demo/pub", more = """
         publishToRepository: {
            url: "$repositoryUrl"
            settings: { repositoryName: taxi }
         }
      """
      )
      file("src/a.taxi", "type Foo inherits String")
   }

   @Test
   fun `publish uploads the package and its taxi conf to the repository`(cli: TaxiCli) {
      LocalHttpServer { Response(201) }.use { repository ->
         cli.taxi("publish", dir = cli.projectPublishingTo(repository.url))
            .shouldSucceed()
            .output.shouldContain("Artifact uploaded successfully")

         repository.requests.map { it.toString() }.shouldContainExactly(
            "PUT /repository/taxi/demo/pub/0.1.0/pub-0.1.0.zip",
            "PUT /repository/taxi/demo/pub/0.1.0/taxi.conf",
         )
         repository.requests.last().body.decodeToString().shouldContain("name: demo/pub")
      }
   }

   @Test
   fun `publish reports a repository that can't be reached`(cli: TaxiCli) {
      // Nothing listens on port 1. Current behaviour: the error is logged, but the exit code is 0
      cli.taxi("publish", dir = cli.projectPublishingTo("http://127.0.0.1:1/"))
         .shouldSucceed()
         .output.shouldContain("Failed to upload artifact")
   }

   @Test
   fun `publish-plugin uploads the plugin file to TaxiHub`(cli: TaxiCli) {
      val taxiHubResponse = Response(200, """{ "identifier": "acme/thing/1.0.0", "version": "1.0.0" }""", "application/json")
      LocalHttpServer { taxiHubResponse }.use { taxiHub ->
         val project = cli.project {
            taxiConf(
               name = "demo/plugin", more = """
               plugins: {
                  taxi/publish: {
                     taxiHub: "${taxiHub.url}"
                     file: "plugin.jar"
                     id: { group: acme, name: thing }
                     version: "1.0.0"
                  }
               }
            """
            )
            file("plugin.jar", "not really a jar")
         }
         cli.taxi("publish-plugin", dir = project)
            .shouldSucceed()
            .output.shouldContain("Released version 1.0.0 with id of acme/thing/1.0.0")

         val upload = taxiHub.requests.single()
         upload.toString().shouldContain("POST /projects/acme/thing/releases/1.0.0")
         upload.contentType!!.shouldContain("multipart/form-data")
         upload.body.decodeToString().shouldContain("not really a jar")
      }
   }
}
