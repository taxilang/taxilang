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
import lang.taxi.generators.MemberRef
import lang.taxi.generators.NamingUtils.replaceIllegalCharacters
import lang.taxi.generators.openApi.OpenApiSourceDocument
import lang.taxi.generators.openApi.OperationIdProvider
import lang.taxi.services.Service
import lang.taxi.services.operations.constraints.Constraint
import lang.taxi.types.*
import lang.taxi.types.Annotation

class OpenApiServiceMapper(
   private val openAPI: OpenAPI,
   private val typeGenerator: OpenApiTypeMapper,
   private val logger: Logger,
   private val sourceDocument: OpenApiSourceDocument
) {
   fun generateServices(basePath: String? = null): Set<Service> {
      val basePathFromSwagger = openAPI.servers?.firstOrNull()?.url
      val basePathToUse = listOfNotNull(basePath, basePathFromSwagger).firstOrNull()
      if (basePathToUse == null) {
         logger.error("No URL provided in the set of servers, and no manual basePath provided")
         return emptySet()
      }
      // `paths` is optional in OpenAPI 3.1, for specs that only declare components or webhooks
      val services = openAPI.paths.orEmpty().map { (pathMapping, pathOperation) ->
         generateService(basePathToUse, pathOperation, pathMapping)
      }.toSet()
      return services
   }

   private fun generateService(basePathToUse: String, pathOperation: PathItem, pathMapping: String): Service {
      val derivedServiceName = pathMapping.split("/")
         .joinToString(separator = "") {
            it.removeSurrounding("{", "}").replaceIllegalCharacters().capitalize()
         } + "Service"
      val qualifiedServiceName = "${typeGenerator.defaultNamespace}.$derivedServiceName"
      locate(MemberRef.ServiceRef(qualifiedServiceName), OpenApiPointers.pathItem(pathMapping))
      val operations = pathOperation.readOperationsMap()
         .filter { canSupport(it.value) }
         .map { (method, operation) ->
            generateOperation(
               qualifiedServiceName,
               method,
               operation,
               pathMapping,
               (basePathToUse.removeSuffix("/") + "/" + pathMapping.removePrefix("/"))
            )
         }
      return Service(
         qualifiedServiceName,
         operations,
         annotations = emptyList(),
         compilationUnits = emptyList(),
         typeDoc = pathOperation.description,
      )
   }

   private fun generateOperation(
      serviceName: String,
      method: PathItem.HttpMethod,
      openApiOperation: Operation,
      /** The path as keyed in the spec's `paths` - where the operation is in the document */
      pathMapping: String,
      /** The path with the server's base url prepended - what the operation is invoked at */
      url: String
   ): lang.taxi.services.Operation {
      val annotations = listOf(
         HttpOperation(method = method.name, url = url)
      )
      val operationId = OperationIdProvider.getOperationId(openApiOperation, url, method)
      val operationPath = OpenApiPointers.operation(pathMapping, method)
      locate(MemberRef.OperationRef(serviceName, operationId), operationPath)
      val swaggerParams = openApiOperation.parameters ?: emptyList()

      val parameters = swaggerParams.mapIndexed { index, swaggerParam ->
         val annotations = getParamAnnotations(swaggerParam)
         val parameterName = swaggerParam.name.replaceIllegalCharacters()
         val parameterRef = MemberRef.OperationParameterRef(serviceName, operationId, parameterName)
         val type = getParamType(swaggerParam, parameterRef, pathMapping, method, operationPath, index)
         val taxiDoc: String? = swaggerParam.description ?: swaggerParam.schema.description
         val constraints = emptyList<Constraint>()
         // `required` is optional, and defaults to false
         val nullable = swaggerParam.required != true
         lang.taxi.services.Parameter(
            annotations,
            type,
            parameterName,
            constraints,
            typeDoc = taxiDoc,
            nullable = nullable
         )
      }
      val requestBodyParam =
         openApiOperation.requestBody?.let { requestBody ->
            requestBody.content?.entries?.firstOrNull()?.let { (mediaTypeName, mediaType) ->
               mediaType.schema?.let { requestBodySchema ->
                  val bodyPath = OpenApiPointers.requestBodySchema(operationPath, mediaTypeName)
                  // The parameter is named after its type, so the member can't be referred to
                  // until the type is known - which is why a scalar body isn't put to the
                  // recommender.
                  val type = typeGenerator.generateUnnamedTypeRecursively(
                     requestBodySchema,
                     operationId + "Body",
                     listOf(Modifier.PARAMETER_TYPE),
                     path = bodyPath,
                     member = null
                  )
                  val bodyName = type.toQualifiedName().typeName.decapitalize()
                  locate(MemberRef.OperationParameterRef(serviceName, operationId, bodyName), bodyPath)
                  lang.taxi.services.Parameter(
                     annotations = listOf(HttpRequestBody.toAnnotation()),
                     type = type,
                     name = bodyName,
                     constraints = emptyList(),
                     // requestBody.required defaults to false in the OpenAPI spec,
                     // so a body is only non-nullable when explicitly marked required.
                     nullable = requestBody.required != true
                  )
               }
            }
         }
      val returnType = getReturnType(openApiOperation, MemberRef.OperationReturnRef(serviceName, operationId), operationPath)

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

   private fun getReturnType(
      openApiOperation: Operation,
      returnRef: MemberRef.OperationReturnRef,
      operationPath: String
   ): Type {
      // Keyed by the numeric code, keeping the code as written so the response can be found
      // in the document again.
      val successfulResponses = openApiOperation.responses.mapNotNull { (responseCodeStr, response) ->
         val responseCode = responseCodeStr.toIntOrNull() ?: return@mapNotNull null
         if (responseCode in 200..299) {
            responseCode to (responseCodeStr to response)
         } else null
      }.toMap().toSortedMap()

      return if (successfulResponses.isNotEmpty()) {
         val (responseCodeStr, response) = successfulResponses[successfulResponses.firstKey()]!!
         getReturnType(response, returnRef, OpenApiPointers.append(operationPath, "responses", responseCodeStr))
      } else {
         VoidType.VOID
      }
   }

   private fun getReturnType(response: ApiResponse, returnRef: MemberRef.OperationReturnRef, responsePath: String): Type {
      if (response.content == null) {
         return VoidType.VOID
      }
      val (mediaTypeName, mediaType) = response.content.entries.first()
      if (mediaType.schema == null) {
         if (mediaType.examples != null && mediaType.examples.isNotEmpty()) {
            return PrimitiveType.ANY
         }
         if (mediaType.example != null) {
            return PrimitiveType.ANY
         }
      }
      val schemaPath = OpenApiPointers.append(responsePath, "content", mediaTypeName, "schema")
      locate(returnRef, schemaPath)
      return typeGenerator.generateUnnamedTypeRecursively(
         mediaType.schema,
         returnRef.operationName,
         listOf(Modifier.CLOSED),
         path = schemaPath,
         member = returnRef
      )
   }

   private fun getParamType(
      swaggerParam: Parameter,
      parameterRef: MemberRef.OperationParameterRef,
      pathMapping: String,
      method: PathItem.HttpMethod,
      operationPath: String,
      index: Int
   ): Type {
      if (swaggerParam.`$ref` != null) {
         TODO("Support for a parameter type without an OpenAPI schema reference is not supported - $swaggerParam")
      } else {
         // The parser merges path-level and referenced parameters into the operation's list,
         // so the parameter's position here says nothing about where it was declared: ask the
         // document. When even that can't find it, the types generated from its schema are
         // still placed under the operation, but the parameter itself gets no location, so it
         // can't be edited in the source.
         val declaredSchemaPath = sourceDocument.parameterSchemaPath(pathMapping, method, swaggerParam)
         if (declaredSchemaPath != null) {
            locate(parameterRef, declaredSchemaPath)
         } else {
            logger.warn("Couldn't find where parameter ${swaggerParam.name} (in: ${swaggerParam.`in`}) of ${method.name} $pathMapping is declared in the spec, so it can't be edited in the source")
         }
         val schemaPath = declaredSchemaPath
            ?: OpenApiPointers.append(operationPath, "parameters", index.toString(), "schema")
         return typeGenerator.generateUnnamedTypeRecursively(
            swaggerParam.schema,
            swaggerParam.name,
            listOf(Modifier.PARAMETER_TYPE),
            path = schemaPath,
            member = parameterRef
         )
      }
   }

   /** Records that [member] was generated from the element at [path], when the document has it */
   private fun locate(member: MemberRef, path: String) {
      typeGenerator.locate(member, path)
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
