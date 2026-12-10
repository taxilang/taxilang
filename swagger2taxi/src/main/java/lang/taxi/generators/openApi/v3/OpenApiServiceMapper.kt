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
import lang.taxi.generators.NamingUtils
import lang.taxi.generators.NamingUtils.replaceIllegalCharacters
import lang.taxi.generators.SchemaMetadataAnnotations
import lang.taxi.generators.openApi.OpenApiSourceDocument
import lang.taxi.generators.openApi.OperationIdProvider
import lang.taxi.ontology.Intent
import lang.taxi.services.Service
import lang.taxi.services.operations.constraints.Constraint
import lang.taxi.types.*
import lang.taxi.types.Annotation

/**
 * Generates a taxi service for each path in the spec, with an operation for each of its
 * methods.
 *
 * Annotations declared with `x-taxi-annotations` on an operation, a parameter or a request
 * body are added to the generated operation or parameter, after the ones the generator
 * writes itself. Those - `@HttpOperation`, `@PathVariable` and the like - say how the
 * operation is called, so a declared annotation can't replace them: it's left out, with a
 * warning.
 *
 * Intents declared with `x-taxi-satisfies` on an operation are added to its `satisfies` list.
 */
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
      val operationId = OperationIdProvider.getOperationId(openApiOperation, url, method)
      val operationDeclaredOn = "operation $operationId (${method.name} $pathMapping)"
      val annotations = withDeclaredAnnotations(
         generated = listOf(HttpOperation(method = method.name, url = url)).toAnnotations(),
         extensions = openApiOperation.extensions,
         declaredOn = operationDeclaredOn
      )
      val operationPath = OpenApiPointers.operation(pathMapping, method)
      locate(MemberRef.OperationRef(serviceName, operationId), operationPath)
      val swaggerParams = openApiOperation.parameters ?: emptyList()

      val parameters = swaggerParams.mapIndexed { index, swaggerParam ->
         val parameterName = swaggerParam.name.replaceIllegalCharacters()
         val declaredOn = "parameter ${swaggerParam.name} of operation $operationId"
         val annotations = withDeclaredAnnotations(getParamAnnotations(swaggerParam), swaggerParam.extensions, declaredOn)
         warnIfAnnotationsOnParameterSchema(swaggerParam, declaredOn)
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
                     annotations = withDeclaredAnnotations(
                        listOf(HttpRequestBody.toAnnotation()),
                        requestBody.extensions,
                        "the request body of operation $operationId"
                     ),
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
         annotations,
         parameters + listOfNotNull(requestBodyParam),
         returnType,
         listOf(CompilationUnit.unspecified()),
         typeDoc = openApiOperation.description,
         satisfiedIntents = satisfiedIntents(openApiOperation, operationDeclaredOn)
      )
   }

   /**
    * The intents an operation declares it satisfies with `x-taxi-satisfies`.
    * eg: `x-taxi-satisfies: demo.SubmitBondOrder` generates `operation submitOrder(...): OrderAcknowledgement satisfies demo.SubmitBondOrder`.
    * Whether each name is an intent is checked when the generated Taxi is compiled.
    */
   private fun satisfiedIntents(openApiOperation: Operation, declaredOn: String): List<Intent> =
      taxiSatisfies(openApiOperation.extensions, declaredOn, logger).map { declared ->
         Intent.undefined(NamingUtils.qualifyTypeNameIfRaw(declared, typeGenerator.defaultNamespace).fullyQualifiedName)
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

   /**
    * [generated], followed by the annotations declared with `x-taxi-annotations` in
    * [extensions] - less any that would replace a generated one, which are reported.
    */
   private fun withDeclaredAnnotations(
      generated: List<Annotation>,
      extensions: Map<String, Any?>?,
      declaredOn: String
   ): List<Annotation> {
      val declared = SchemaMetadataAnnotations.withoutReplacementsOf(
         kept = generated,
         declared = taxiAnnotations(extensions, declaredOn, logger),
         declaredOn = declaredOn,
         logger = logger
      )
      return SchemaMetadataAnnotations.merge(generated, declared)
   }

   /**
    * A parameter's annotations are declared on the parameter itself, not on its schema,
    * which describes only its type. Ones on the schema would otherwise be ignored silently.
    */
   private fun warnIfAnnotationsOnParameterSchema(param: Parameter, declaredOn: String) {
      if (param.schema?.extensions?.containsKey(TaxiAnnotationsExtension.extensionKey) == true) {
         logger.warn(
            "The ${TaxiAnnotationsExtension.extensionKey} on the schema of $declaredOn has been ignored: " +
               "a parameter's annotations are declared on the parameter, next to its name and 'in'"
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
