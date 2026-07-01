package lang.taxi.generators.openApi.v3


import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.oas.models.Operation
import io.swagger.v3.oas.models.PathItem
import io.swagger.v3.oas.models.parameters.HeaderParameter
import io.swagger.v3.oas.models.parameters.Parameter
import io.swagger.v3.oas.models.parameters.PathParameter
import io.swagger.v3.oas.models.parameters.QueryParameter
import io.swagger.v3.oas.models.responses.ApiResponse
import lang.taxi.annotations.HttpHeader
import lang.taxi.annotations.HttpOperation
import lang.taxi.annotations.HttpPathVariable
import lang.taxi.annotations.HttpQueryVariable
import lang.taxi.annotations.HttpRequestBody
import lang.taxi.generators.Logger
import lang.taxi.generators.NamingUtils.replaceIllegalCharacters
import lang.taxi.generators.openApi.OperationIdProvider
import lang.taxi.services.Service
import lang.taxi.services.operations.constraints.Constraint
import lang.taxi.types.*
import lang.taxi.types.Annotation

class OpenApiServiceMapper(
   private val openAPI: OpenAPI,
   private val typeGenerator: OpenApiTypeMapper,
   private val logger: Logger
) {
   fun generateServices(basePath: String? = null): Set<Service> {
      val basePathFromSwagger = openAPI.servers?.firstOrNull()?.url
      val basePathToUse = listOfNotNull(basePath, basePathFromSwagger).firstOrNull()
      if (basePathToUse == null) {
         logger.error("No URL provided in the set of servers, and no manual basePath provided")
         return emptySet()
      }
      val services = openAPI.paths.map { (pathMapping, pathOperation) ->
         generateService(basePathToUse, pathOperation, pathMapping)
      }.toSet()
      return services
   }

   private fun generateService(basePathToUse: String, pathOperation: PathItem, pathMapping: String): Service {
      val operations = pathOperation.readOperationsMap()
         .filter { canSupport(it.value) }
         .map { (method, operation) ->
            generateOperation(
               method,
               operation,
               (basePathToUse.removeSuffix("/") + "/" + pathMapping.removePrefix("/"))
            )
         }
      val derivedServiceName = pathMapping.split("/")
         .joinToString(separator = "") {
            it.removeSurrounding("{", "}").replaceIllegalCharacters().capitalize()
         } + "Service"
      val qualifiedServiceName = "${typeGenerator.defaultNamespace}.$derivedServiceName"
      return Service(
         qualifiedServiceName,
         operations,
         annotations = emptyList(),
         compilationUnits = emptyList(),
         typeDoc = pathOperation.description,
      )
   }

   private fun generateOperation(
      method: PathItem.HttpMethod,
      openApiOperation: Operation,
      pathMapping: String
   ): lang.taxi.services.Operation {
      val annotations = listOf(
         HttpOperation(method = method.name, url = pathMapping)
      )
      val swaggerParams = openApiOperation.parameters ?: emptyList()

      val parameters = swaggerParams.map { swaggerParam ->
         val annotations = getParamAnnotations(swaggerParam)
         val type = getParamType(swaggerParam)
         val taxiDoc: String? = swaggerParam.description ?: swaggerParam.schema.description
         val constraints = emptyList<Constraint>()
         val nullable = !swaggerParam.required
         lang.taxi.services.Parameter(
            annotations,
            type,
            swaggerParam.name.replaceIllegalCharacters(),
            constraints,
            typeDoc = taxiDoc,
            nullable = nullable
         )
      }
      val operationId = OperationIdProvider.getOperationId(openApiOperation, pathMapping, method)
      val requestBodyParam =
         openApiOperation.requestBody?.let { requestBody ->
            requestBody.content?.values?.firstOrNull()?.schema?.let { requestBodySchema ->
               val type = typeGenerator.generateUnnamedTypeRecursively(
                  requestBodySchema,
                  operationId + "Body",
                  listOf(Modifier.PARAMETER_TYPE)
               )
               lang.taxi.services.Parameter(
                  annotations = listOf(HttpRequestBody.toAnnotation()),
                  type = type,
                  name = type.toQualifiedName().typeName.decapitalize(),
                  constraints = emptyList(),
                  // requestBody.required defaults to false in the OpenAPI spec,
                  // so a body is only non-nullable when explicitly marked required.
                  nullable = requestBody.required != true
               )
            }
         }
      val returnType = getReturnType(openApiOperation, operationId)

      return lang.taxi.services.Operation(
         operationId,
         openApiOperation.getOperationKind(method),
         annotations.toAnnotations(),
         parameters + listOfNotNull(requestBodyParam),
         returnType,
         listOf(CompilationUnit.unspecified()),
         typeDoc = openApiOperation.description,
      )
   }

   private fun getReturnType(openApiOperation: Operation, operationId: String): Type {
      val successfulResponses = openApiOperation.responses.mapNotNull { (responseCodeStr, response) ->
         val responseCode = responseCodeStr.toIntOrNull() ?: return@mapNotNull null
         if (responseCode in 200..299) {
            responseCode to response
         } else null
      }.toMap().toSortedMap()

      return if (successfulResponses.isNotEmpty()) {
         getReturnType(successfulResponses[successfulResponses.firstKey()]!!, operationId)
      } else {
         VoidType.VOID
      }
   }

   private fun getReturnType(response: ApiResponse, operationId: String): Type {
      if (response.content == null) {
         return VoidType.VOID
      }
      val mediaType = response.content.entries.first().value
      if (mediaType.schema == null) {
         if (mediaType.examples != null && mediaType.examples.isNotEmpty()) {
            return PrimitiveType.ANY
         }
         if (mediaType.example != null) {
            return PrimitiveType.ANY
         }
      }
      return typeGenerator.generateUnnamedTypeRecursively(mediaType.schema, operationId, listOf(Modifier.CLOSED))
   }

   private fun getParamType(swaggerParam: Parameter): Type {
      if (swaggerParam.`$ref` != null) {
         TODO("Support for a parameter type without an OpenAPI schema reference is not supported - $swaggerParam")
      } else {
         return typeGenerator.generateUnnamedTypeRecursively(
            swaggerParam.schema,
            swaggerParam.name,
            listOf(Modifier.PARAMETER_TYPE)
         )
      }


   }

   private fun getParamAnnotations(param: Parameter): List<Annotation> {
      return when (param) {
         is QueryParameter -> listOf(HttpQueryVariable(param.name).toAnnotation())
         is PathParameter -> listOf(HttpPathVariable(param.name).toAnnotation())
         is HeaderParameter -> listOf(HttpHeader(param.name).toAnnotation())
         else -> emptyList()
      }
   }

   private fun canSupport(operation: Operation): Boolean {
      // TODO
      return true
   }

}
