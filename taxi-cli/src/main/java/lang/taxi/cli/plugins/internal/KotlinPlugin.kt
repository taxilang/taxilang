package lang.taxi.cli.plugins.internal

import lang.taxi.TaxiDocument
import lang.taxi.cli.plugins.InternalPlugin
import lang.taxi.generators.ModelGenerator
import lang.taxi.generators.Processor
import lang.taxi.generators.TaxiProjectEnvironment
import lang.taxi.generators.WritableSource
import lang.taxi.generators.kotlin.KotlinGenerator
import lang.taxi.plugins.Artifact
import lang.taxi.plugins.PluginWithConfig
import org.apache.maven.model.Build
import org.apache.maven.model.Model
import org.apache.maven.model.Plugin
import org.apache.maven.model.PluginExecution
import org.springframework.boot.info.BuildProperties
import org.springframework.stereotype.Component
import java.nio.file.Paths
import java.util.*

@Component
class KotlinPlugin(val buildInfo: BuildProperties?) : InternalPlugin, ModelGenerator, PluginWithConfig<KotlinPluginConfig> {
   private lateinit var config: KotlinPluginConfig

   val taxiVersion: String
      get() {
         return config.taxiVersion ?: buildInfo?.version ?: "develop"
      }

   /**
    * The Kotlin version written into the generated pom.
    *
    * An explicit `kotlinVersion` in taxi.conf wins. Otherwise this is the Kotlin version taxi-cli
    * itself was built with: the root pom's `kotlin.version`, recorded into build-info.properties
    * by the spring-boot-maven-plugin (see `additionalProperties` in taxi-cli/pom.xml). When no
    * build info is present (tests, running from an IDE) the stdlib on the classpath - which the
    * same property pins - is used.
    *
    * It must track the build rather than be a literal: `taxi-annotations` is compiled with the
    * repo's `kotlin.version`, and a generated project on an older compiler cannot read its
    * metadata (ORB-1249).
    */
   val kotlinVersion: String
      get() {
         return config.kotlinVersion
            ?: buildInfo?.get(KOTLIN_VERSION_BUILD_PROPERTY)
            ?: KotlinVersion.CURRENT.toString()
      }

   /**
    * The Kotlin language version. Explicit config wins, otherwise `major.minor` of [kotlinVersion].
    */
   val kotlinLanguageVersion: String
      get() {
         return config.kotlinLanguageVersion
            ?: kotlinVersion.split('.').take(2).joinToString(".")
      }

   override fun setConfig(config: KotlinPluginConfig) {
      this.config = config
   }


   override fun generate(taxi: TaxiDocument, processors: List<Processor>, environment: TaxiProjectEnvironment): List<WritableSource> {
      val outputPathRoot = if (config.maven == null) Paths.get(config.outputPath) else environment.outputPath.resolve("src/main/java")
      val defaultPackageName =
         config.generatedTypeNamesPackageName ?:
         environment.project.identifier.name.organisation
         .replace("/",".")
         .replace("@","")

      val generator: KotlinGenerator = KotlinGenerator(
         typeNamesTopLevelPackageName = defaultPackageName,
         typesOrNamespaces = config.types
      )
      val sources = generator.generate(taxi, processors, environment)
         .map { RelativeWriteableSource(outputPathRoot, it) }

      val mavenGenerated = if (config.maven != null) {
         applyMavenConfiguration(taxi, processors, environment)

      } else emptyList()

      return sources + mavenGenerated
   }

   private fun applyMavenConfiguration(taxi: TaxiDocument, processors: List<Processor>, environment: TaxiProjectEnvironment): List<WritableSource> {
      val mavenKotinConfigurer: MavenModelConfigurer = { model: Model ->
         model.dependencies.add(org.apache.maven.model.Dependency().apply {
            groupId = "org.jetbrains.kotlin"
            artifactId = "kotlin-stdlib"
            version = property("kotlin.version")
         })
         model.dependencies.add(org.apache.maven.model.Dependency().apply {
            groupId = "org.taxilang"
            artifactId = "taxi-annotations"
            version = property("taxi.version")
         })


         if (model.properties == null) {
            model.properties = Properties()
         }
         model.properties.set("maven.compiler.source", config.jvmTarget)
         model.properties.set("maven.compiler.target", config.jvmTarget)

         model.properties.set("kotlin.version", kotlinVersion)
         model.properties.set("taxi.version", taxiVersion)

         if (model.build == null) {
            model.build = Build()
         }

         model.build.addPlugin(Plugin().apply {
            groupId = "org.jetbrains.kotlin"
            artifactId = "kotlin-maven-plugin"
            version = property("kotlin.version")

            executions.add(PluginExecution().apply {
               id = "compile"
               phase = "compile"
               goals = listOf("compile")
            })
         })

         model
      }
      val mavenGenerator = MavenPomGeneratorPlugin(mavenKotinConfigurer)
      mavenGenerator.setConfig(config.maven!!)

      return mavenGenerator.generate(taxi, processors, environment)
   }

   private fun property(s: String) = "\${$s}"

   override val artifact = Artifact.parse("kotlin")

   companion object {
      /**
       * Key under which the build records the Kotlin version it compiled against.
       * Written as `build.kotlin.version` in META-INF/build-info.properties; [BuildProperties]
       * strips the `build.` prefix.
       */
      const val KOTLIN_VERSION_BUILD_PROPERTY = "kotlin.version"
   }
}

data class KotlinPluginConfig(
   val outputPath: String = "kotlin",
   /**
    * Defaults to the Kotlin version taxi-cli was built with - see [KotlinPlugin.kotlinVersion].
    */
   val kotlinVersion: String? = null,
   /**
    * Defaults to `major.minor` of the resolved kotlinVersion - see [KotlinPlugin.kotlinLanguageVersion].
    */
   val kotlinLanguageVersion: String? = null,
   val jvmTarget: String = "21",
   val maven: MavenGeneratorPluginConfig?,
   val taxiVersion: String? = null,
   // Will default to the organisation name from the project if not defined
   val generatedTypeNamesPackageName: String? = null,
   /**
    * A list of namespaces or types to generate.
    * If left empty, then all types will be generated.
    * Can contain:
    * - Namespaces (e.g., "com.foo") - generates all types within that namespace
    * - Specific types (e.g., "com.foo.Bar") - generates only that type
    */
   val types: List<String> = emptyList()
)

