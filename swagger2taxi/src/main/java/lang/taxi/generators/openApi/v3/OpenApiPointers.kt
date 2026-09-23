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

   fun responseSchema(operationPath: String, responseCode: String, mediaType: String): String =
      append(operationPath, "responses", responseCode, "content", mediaType, "schema")
}
