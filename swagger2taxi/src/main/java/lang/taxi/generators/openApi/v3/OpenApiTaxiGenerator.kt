package lang.taxi.generators.openApi.v3

import io.swagger.v3.core.util.Yaml
import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.parser.OpenAPIV3Parser
import io.swagger.v3.parser.core.models.ParseOptions
import lang.taxi.TaxiDocument
import lang.taxi.generators.GeneratedTaxiCode
import lang.taxi.generators.Logger
import lang.taxi.generators.SourceMap
import lang.taxi.generators.SchemaWriter
import lang.taxi.generators.openApi.GeneratorOptions
import lang.taxi.generators.openApi.OpenApiSourceDocument
import lang.taxi.types.UnresolvedImportedType

class OpenApiTaxiGenerator(private val schemaWriter: SchemaWriter) {
   fun generateAsStrings(
      source: String,
      defaultNamespace: String,
      options: GeneratorOptions = GeneratorOptions()
   ): GeneratedTaxiCode {
      val logger = Logger()

      val parseOptions = ParseOptions()
      parseOptions.isResolve = true
      val spec = OpenAPIV3Parser().readContents(source, emptyList(), parseOptions)
      // The parser resolves a 3.0 spec's operation refs itself, but not a 3.1 spec's
      if (spec.openAPI.openapi?.startsWith("3.1") == true) {
         OperationReferenceResolver.resolve(spec.openAPI)
      }

      val sourceDocument = OpenApiSourceDocument.parse(source, options.sourceFileName)
      val typeGenerator = OpenApiTypeMapper(spec.openAPI, defaultNamespace, sourceDocument, options.typeRecommender, options.untypedScalars, logger)
      val serviceGenerator = OpenApiServiceMapper(spec.openAPI, typeGenerator, logger, sourceDocument)
      typeGenerator.generateTypes()
      val services = serviceGenerator.generateServices(options.serviceBasePath)
      val types = typeGenerator.generatedTypes
      val taxi = schemaWriter.generateSchemas(listOf(TaxiDocument(types, services, emptySet())))
      return GeneratedTaxiCode(
         taxi,
         logger.messages,
         // Imported types are declared somewhere other than this spec, so aren't mapped to it
         sourceMap = SourceMap.forMembers(options.sourceFileName, types.filterNot { it is UnresolvedImportedType }, services)
            .copy(locations = typeGenerator.locations),
         typeRecommendations = typeGenerator.typeRecommendations
      )
   }

   fun parseVersion(source: String): String? {
      val openApi = Yaml.mapper().readValue(source, OpenAPI::class.java)
      return openApi.info.version
   }
}
