package lang.taxi.generators.openApi.v3

import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.oas.models.Operation
import io.swagger.v3.oas.models.PathItem
import io.swagger.v3.oas.models.parameters.Parameter
import io.swagger.v3.oas.models.parameters.RequestBody
import io.swagger.v3.oas.models.responses.ApiResponse

/**
 * Prepares the operations of an OpenAPI 3.1 spec the way the swagger parser prepares those
 * of a 3.0 spec, which is the shape the service mapper reads:
 *  - a parameter, request body or response that is a `$ref` to `components` is replaced by
 *    the component it refers to
 *  - parameters declared on a path are added to each of its operations, unless the operation
 *    declares a parameter with the same name and location
 *
 * The parser only does this for 3.0 specs; a 3.1 spec is left as written, so without this a
 * referenced parameter has no name, a referenced response has no content, and path-level
 * parameters are lost.
 *
 * Schema refs are left in place: the type mapper turns those into named types.
 */
object OperationReferenceResolver {

   fun resolve(api: OpenAPI) {
      api.paths?.values?.forEach { pathItem ->
         val pathParameters = pathItem.parameters?.map { resolveParameter(api, it) } ?: emptyList()
         pathItem.readOperations().forEach { operation ->
            resolveOperation(api, operation, pathParameters)
         }
         pathItem.parameters = null
      }
   }

   private fun resolveOperation(api: OpenAPI, operation: Operation, pathParameters: List<Parameter>) {
      val operationParameters = operation.parameters?.map { resolveParameter(api, it) } ?: emptyList()
      // Path parameters go first, as the parser places them for a 3.0 spec
      val inheritedParameters = pathParameters.filter { pathParameter ->
         operationParameters.none { it.name == pathParameter.name && it.`in` == pathParameter.`in` }
      }
      if (inheritedParameters.isNotEmpty() || operation.parameters != null) {
         operation.parameters = (inheritedParameters + operationParameters).toMutableList()
      }
      operation.requestBody = operation.requestBody?.let { resolveRequestBody(api, it) }
      operation.responses?.replaceAll { _, response -> resolveResponse(api, response) }
   }

   private fun resolveParameter(api: OpenAPI, parameter: Parameter): Parameter =
      resolveRef(parameter, { it.`$ref` }, "parameters") { api.components?.parameters }

   private fun resolveRequestBody(api: OpenAPI, requestBody: RequestBody): RequestBody =
      resolveRef(requestBody, { it.`$ref` }, "requestBodies") { api.components?.requestBodies }

   private fun resolveResponse(api: OpenAPI, response: ApiResponse): ApiResponse =
      resolveRef(response, { it.`$ref` }, "responses") { api.components?.responses }

   /**
    * Follows [item]'s `$ref` to the component it names, and that component's own `$ref`, if
    * it has one. An item without a ref, or with a ref to somewhere other than this spec's
    * [componentType] components, is returned as it is.
    */
   private fun <T> resolveRef(
      item: T,
      refOf: (T) -> String?,
      componentType: String,
      components: () -> Map<String, T>?
   ): T {
      val prefix = "#/components/$componentType/"
      var resolved = item
      val seen = mutableSetOf<String>()
      while (true) {
         val ref = refOf(resolved) ?: return resolved
         if (!ref.startsWith(prefix) || !seen.add(ref)) return resolved
         resolved = components()?.get(ref.removePrefix(prefix)) ?: return resolved
      }
   }
}
