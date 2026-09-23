package lang.taxi.generators.openApi

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper
import com.google.common.annotations.VisibleForTesting
import lang.taxi.generators.GeneratedTaxiCode
import lang.taxi.generators.NoOpTypeRecommender
import lang.taxi.generators.SchemaWriter
import lang.taxi.generators.TypeRecommender
import lang.taxi.generators.UntypedScalarTyping
import lang.taxi.generators.openApi.v3.OpenApiTaxiGenerator

data class GeneratorOptions(
   val serviceBasePath: String? = null,
   /**
    * The name of the file the spec came from, recorded against every generated member in
    * [GeneratedTaxiCode.sourceMap]. The generator only receives the spec's text, so the
    * caller says what it was called; the default is a placeholder for callers that don't have
    * a file (a spec fetched from a url, a test).
    */
   val sourceFileName: String = DEFAULT_SOURCE_FILE_NAME,
   /**
    * Asked how to type each scalar property, parameter and response the spec doesn't type
    * with `x-taxi-type`. The default recommends nothing, leaving them to [untypedScalars].
    */
   val typeRecommender: TypeRecommender = NoOpTypeRecommender,
   /**
    * How a scalar property, parameter or response is typed when the spec doesn't type it
    * with `x-taxi-type` and [typeRecommender] doesn't select a type either.
    */
   val untypedScalars: UntypedScalarTyping = UntypedScalarTyping.SemanticType
) {
   companion object {
      const val DEFAULT_SOURCE_FILE_NAME = "openapi"
   }
}

class TaxiGenerator(
   private val schemaWriter: SchemaWriter = SchemaWriter()
) {

   fun readSchemaVersion(source: String): String? {
      return when (detectVersion(source)) {
         SwaggerVersion.SWAGGER_2 -> error("OpenAPI versions earlier than 3.0 are no longer supported")
         SwaggerVersion.OPEN_API -> OpenApiTaxiGenerator(schemaWriter).parseVersion(source)
      }
   }

   fun generateAsStrings(
      source: String,
      defaultNamespace: String,
      generatorOptions: GeneratorOptions = GeneratorOptions()
   ): GeneratedTaxiCode {
      return when (detectVersion(source)) {
         SwaggerVersion.SWAGGER_2 -> error("OpenAPI versions earlier than 3.0 are no longer supported")
         SwaggerVersion.OPEN_API -> OpenApiTaxiGenerator(schemaWriter).generateAsStrings(
            source,
            defaultNamespace,
            generatorOptions
         )
      }
   }

   @VisibleForTesting
   internal fun detectVersion(source: String): SwaggerVersion {
      return if (source.trim().startsWith("{")) {
         detectRightVersionFromSource(source, ObjectMapper())
      } else {
         detectRightVersionFromSource(source, YAMLMapper())
      }
   }

   private fun detectRightVersionFromSource(source: String, mapper: ObjectMapper): SwaggerVersion {
      val keys = mapper.readTree(source).fieldNames().asSequence().toList()
      return when {
         keys.contains("openapi") -> SwaggerVersion.OPEN_API
         keys.contains("swagger") -> SwaggerVersion.SWAGGER_2
         else -> error("Unable to determine the swagger version")
      }
   }

   enum class SwaggerVersion {
      SWAGGER_2,
      OPEN_API
   }


}
