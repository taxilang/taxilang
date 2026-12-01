package lang.taxi.cli.smoke

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.string.shouldContain
import lang.taxi.cli.smoke.LocalHttpServer.Response
import org.junit.jupiter.api.Test
import java.nio.file.Path

/**
 * External plugins are jars downloaded from a plugin repository and loaded at runtime. Only the Java version can do that.
 */
@SmokeTest
class ExternalPluginSmokeIT {

   private fun TaxiCli.projectWithExternalPlugin(pluginRepositoryUrl: String): Path = project {
      taxiConf(
         name = "demo/ext", more = """
         plugins: {
            acme/some-plugin: {}
         }
         pluginSettings: {
            repositories: ["$pluginRepositoryUrl"]
         }
      """
      )
      file("src/a.taxi", "type Foo inherits String")
   }

   @Test
   @OnlyOn(Distribution.JAVA, reason = "external plugins are jars, which only the Java version can load")
   fun `downloads external plugins from the plugin repository`(cli: TaxiCli) {
      // The repository doesn't have the plugin, which shows the CLI asked for it
      LocalHttpServer { Response(404) }.use { pluginRepository ->
         cli.taxi("build", dir = cli.projectWithExternalPlugin(pluginRepository.url))
            .shouldFail()
            .output.shouldContain("The following plugins were not resolved: acme/some-plugin/latest")

         pluginRepository.requests.map { it.toString() }.distinct()
            .shouldContainExactly("GET /artifacts/acme/some-plugin/latest")
      }
   }

   @Test
   @OnlyOn(Distribution.NATIVE, reason = "the native binary can't load plugin jars")
   fun `rejects external plugins, saying to use the Java version`(cli: TaxiCli) {
      LocalHttpServer { Response(404) }.use { pluginRepository ->
         val result = cli.taxi("build", dir = cli.projectWithExternalPlugin(pluginRepository.url)).shouldFail()
         result.output.shouldContain("This project's taxi.conf declares plugins that aren't built in to taxi: acme/some-plugin/latest")
         result.output.shouldContain("Run the Java (JVM) version of the taxi CLI to use these plugins, or remove them from taxi.conf.")

         pluginRepository.requests.shouldBeEmpty()
      }
   }
}
