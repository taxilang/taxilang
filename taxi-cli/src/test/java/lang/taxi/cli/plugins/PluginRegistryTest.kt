package lang.taxi.cli.plugins

import com.typesafe.config.ConfigFactory
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import lang.taxi.cli.plugins.internal.OpenApiGeneratorPlugin
import lang.taxi.plugins.Artifact
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.BeanCreationException

class PluginRegistryTest {

   private val externalPlugin = Artifact.parse("acme/some-plugin")
   private val openApiPlugin = Artifact.parse("taxi/open-api")

   @Test
   fun `in a native executable, a project declaring a plugin that isn't built in fails with a clear error`() {
      val error = shouldThrow<ExternalPluginsNotSupportedException> {
         PluginRegistry(
            internalPlugins = listOf(OpenApiGeneratorPlugin()),
            requiredPlugins = mapOf(openApiPlugin to ConfigFactory.empty(), externalPlugin to ConfigFactory.empty()),
            inNativeImage = true
         )
      }
      error.artifacts.shouldContainExactly(externalPlugin)
      error.message!!.shouldContain("acme/some-plugin")
      error.message!!.shouldContain("native executable")
   }

   @Test
   fun `in a native executable, built in plugins are available`() {
      val openApi = OpenApiGeneratorPlugin()
      val registry = PluginRegistry(
         internalPlugins = listOf(openApi),
         requiredPlugins = mapOf(openApiPlugin to ConfigFactory.empty()),
         inNativeImage = true
      )
      registry.declaredPlugins.shouldContainExactly(openApi)
      registry.pluginProvidedComponents.shouldBe(emptyList())
   }

   @Test
   fun `on the JVM, an unresolved external plugin is reported as before`() {
      val error = shouldThrow<IllegalStateException> {
         PluginRegistry(
            internalPlugins = listOf(OpenApiGeneratorPlugin()),
            requiredPlugins = mapOf(externalPlugin to ConfigFactory.empty()),
            inNativeImage = false
         )
      }
      error.message!!.shouldContain("The following plugins were not resolved: acme/some-plugin/latest")
   }

   @Test
   fun `the failure analyzer explains the error and what to do instead of printing a stack trace`() {
      // Spring wraps the exception thrown while creating the plugin registry bean
      val failure = BeanCreationException("pluginRegistry", "Failed", ExternalPluginsNotSupportedException(listOf(externalPlugin)))
      val analysis = ExternalPluginsNotSupportedFailureAnalyzer().analyze(failure)!!
      analysis.description.shouldContain("acme/some-plugin/latest")
      analysis.action.shouldContain("JVM")
   }
}
