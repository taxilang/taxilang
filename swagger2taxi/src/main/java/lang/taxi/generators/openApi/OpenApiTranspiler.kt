package lang.taxi.generators.openApi

import com.typesafe.config.ConfigFactory
import io.github.config4k.extract
import lang.taxi.generators.UntypedScalarTyping
import lang.taxi.generators.combined
import lang.taxi.generators.toTranspileResult
import lang.taxi.generators.transpileError
import lang.taxi.packages.SourceTranspiler
import lang.taxi.packages.SourcesTypes
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TranspileResult
import lang.taxi.packages.fileName
import lang.taxi.packages.location
import lang.taxi.packages.nameInProject
import lang.taxi.sources.SourceCode

/**
 * Converts the OpenAPI specs a project names under `@taxi/openapi` (or the older `@orbital/openapi`) to Taxi.
 *
 * Each spec needs a settings file beside it, named for the spec: `petstore.yaml` reads `petstore.taxi.conf`.
 * See [OpenApiSpecSettings] for what it holds.
 *
 * A settings file can't include other files.
 *
 * Each spec is converted on its own. The Taxi generated from `src/openapi/petstore.yaml` is named
 * `GeneratedFrom_src/openapi/petstore.yaml_<n>.taxi` (the spec's path from the project root), in the project's
 * source directory, though no such file is written.
 * A spec that can't be converted, or has no usable settings file, gives an error, and the other specs are
 * still converted.
 */
class OpenApiTranspiler : SourceTranspiler {
   companion object {
      const val SETTINGS_FILE_SUFFIX = ".taxi.conf"
   }

   override val sourcesTypes = listOf(SourcesTypes.OPENAPI, SourcesTypes.OPENAPI_LEGACY)

   override fun isSettingsFile(fileName: String): Boolean = fileName.endsWith(SETTINGS_FILE_SUFFIX)

   override fun transpile(project: TaxiPackageProject, files: List<SourceCode>): TranspileResult {
      val (settingsFiles, specs) = files.partition { isSettingsFile(it.fileName) }
      val settingsBySpec = settingsFiles.associateBy { it.location.removeSuffix(SETTINGS_FILE_SUFFIX) }
      return specs.map { spec -> transpile(project, spec, settingsBySpec[spec.location.substringBeforeLast('.')]) }.combined()
   }

   private fun transpile(project: TaxiPackageProject, spec: SourceCode, settingsFile: SourceCode?): TranspileResult {
      val specFileName = spec.fileName
      val specName = project.nameInProject(spec)
      if (settingsFile == null) {
         val expectedName = specFileName.substringBeforeLast('.') + SETTINGS_FILE_SUFFIX
         return transpileError(
            spec,
            "The OpenAPI spec $specFileName has no settings file. Add $expectedName beside it, setting " +
               "defaultNamespace (the namespace for the generated Taxi), and optionally serviceBasePath " +
               "(the url to call, if the spec doesn't list its servers)."
         )
      }
      val settings = try {
         ConfigFactory.parseString(settingsFile.content).resolve().extract<OpenApiSpecSettings>()
      } catch (e: Exception) {
         return transpileError(
            settingsFile,
            "The settings file for the OpenAPI spec $specFileName couldn't be read. It must set defaultNamespace. ${e.message}",
            e
         )
      }
      val generated = try {
         TaxiGenerator().generateAsStrings(
            spec.content,
            settings.defaultNamespace,
            GeneratorOptions(
               serviceBasePath = settings.serviceBasePath,
               sourceFileName = specName,
               untypedScalars = settings.untypedScalars
            )
         )
      } catch (e: Exception) {
         return transpileError(spec, "The OpenAPI spec $specFileName couldn't be converted to Taxi: ${e.message ?: e.toString()}", e)
      }
      return generated.toTranspileResult(project, "GeneratedFrom_$specName", spec)
   }
}

/**
 * The settings for one OpenAPI spec, read from the `<spec name>.taxi.conf` file beside it.
 */
data class OpenApiSpecSettings(
   /**
    * The namespace for the generated Taxi.
    */
   val defaultNamespace: String,
   /**
    * The url the generated operations call. When not set, the first of the spec's `servers` is used.
    */
   val serviceBasePath: String? = null,
   /**
    * How to type a scalar the spec doesn't give a Taxi type.
    */
   val untypedScalars: UntypedScalarTyping = UntypedScalarTyping.SemanticType
)
