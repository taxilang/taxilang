package lang.taxi.generators.openApi.v3

import io.swagger.v3.oas.models.PathItem

/**
 * Builds the JSON pointers (RFC 6901, with the `#` prefix OpenAPI uses in `$ref`s) that the
 * generator records as [lang.taxi.generators.SourceLocation.path] for each member it generates.
 *
 * One place owns the shape of these paths so that the generator and [lang.taxi.generators.openApi.OpenApiSourceAnnotator]
 * agree on them: every path here addresses the schema object an `x-taxi-type` extension can be
 * written into.
 */
object OpenApiPointers {
   const val ROOT = "#"

   /**
    * Escapes one pointer segment: `~` and `/` are the only characters with meaning in a
    * pointer, and OpenAPI paths (`/pets/{id}`) and media types (`application/json`) contain `/`.
    */
   fun escape(segment: String): String = segment.replace("~", "~0").replace("/", "~1")

   fun append(path: String, vararg segments: String): String =
      segments.fold(path) { acc, segment -> "$acc/${escape(segment)}" }

   fun componentSchema(name: String): String = append(ROOT, "components", "schemas", name)

   /** Whether [path] is a schema declared in `components/schemas`, rather than one declared inline */
   fun isComponentSchema(path: String): Boolean {
      val componentSchemas = append(ROOT, "components", "schemas") + "/"
      return path.startsWith(componentSchemas) && !path.removePrefix(componentSchemas).contains('/')
   }

   /** The schema of a property declared directly on a schema object */
   fun property(schemaPath: String, propertyName: String): String = append(schemaPath, "properties", propertyName)

   /** The schema of a property declared in the [index]th `allOf` part of a composed schema */
   fun allOfProperty(schemaPath: String, index: Int, propertyName: String): String =
      append(schemaPath, "allOf", index.toString(), "properties", propertyName)

   fun items(arraySchemaPath: String): String = append(arraySchemaPath, "items")

   fun pathItem(path: String): String = append(ROOT, "paths", path)

   fun operation(path: String, method: PathItem.HttpMethod): String =
      append(pathItem(path), method.name.lowercase())

   fun requestBodySchema(operationPath: String, mediaType: String): String =
      append(operationPath, "requestBody", "content", mediaType, "schema")

   /**
    * Where the `x-taxi-annotations` of the member the generator recorded at [pointer] are
    * written. For most members that's the element itself. A parameter and a request body are
    * recorded at their schema, which is where their type is declared; their annotations
    * belong to the parameter or request body object around it.
    */
   fun annotationsTarget(pointer: String): String {
      val parameterSchema = PARAMETER_SCHEMA.matchEntire(pointer)
      if (parameterSchema != null) return parameterSchema.groupValues[1]
      val requestBodySchema = REQUEST_BODY_SCHEMA.matchEntire(pointer)
      if (requestBodySchema != null) return requestBodySchema.groupValues[1]
      return pointer
   }

   /** Whether [pointer] is a parameter declared in `components/parameters`, to be used by reference */
   fun isComponentParameter(pointer: String): Boolean = COMPONENT_PARAMETER.matches(pointer)

   // Segments are escaped, so a segment never contains a '/'
   private val PARAMETER_SCHEMA = Regex("""(#/paths/[^/]+(?:/[^/]+)?/parameters/\d+|#/components/parameters/[^/]+)/schema""")
   private val REQUEST_BODY_SCHEMA = Regex("""(#/paths/[^/]+/[^/]+/requestBody)/content/[^/]+/schema""")
   private val COMPONENT_PARAMETER = Regex("""#/components/parameters/[^/]+""")

   fun responseSchema(operationPath: String, responseCode: String, mediaType: String): String =
      append(operationPath, "responses", responseCode, "content", mediaType, "schema")
}
