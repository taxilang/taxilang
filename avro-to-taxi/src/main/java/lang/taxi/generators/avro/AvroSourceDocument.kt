package lang.taxi.generators.avro

import com.fasterxml.jackson.core.json.JsonReadFeature
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.databind.json.JsonMapper
import lang.taxi.generators.JsonSourceDocument
import lang.taxi.sources.SourceCode
import lang.taxi.sources.SourceCodeLanguages

/**
 * An Avro schema (`.avsc`) as a position-indexed [JsonSourceDocument], read the way Avro's own
 * parser reads it - comments included, which `.avsc` files use in practice.
 */
object AvroSourceDocument {
   private val mapper = JsonMapper.builder()
      .enable(JsonReadFeature.ALLOW_JAVA_COMMENTS)
      .enable(SerializationFeature.INDENT_OUTPUT)
      .build()

   fun parse(source: String, sourceName: String): JsonSourceDocument =
      JsonSourceDocument.parse(source, sourceName, mapper, SourceCodeLanguages.AVRO)

   fun parse(source: SourceCode): JsonSourceDocument = parse(source.content, source.sourceName)
}

/**
 * Builds the JSON pointers (RFC 6901) to the elements of an Avro schema that the generator
 * records locations for.
 *
 * One place owns the shape of these paths so that the generator and [AvroSourceAnnotator]
 * agree on them: a field is `/fields/3` in the schema's root record, and
 * `/fields/1/type/fields/0` in a record declared inline as a field's type.
 */
object AvroPointers {
   const val ROOT = ""

   /** The [index]th field of the record declared at [recordPath] */
   fun field(recordPath: String, index: Int): String = "$recordPath/fields/$index"

   /** The type of the field at [fieldPath] - a name, a type schema, or a union */
   fun fieldType(fieldPath: String): String = "$fieldPath/type"

   /** The [index]th branch of the union at [unionPath] */
   fun unionBranch(unionPath: String, index: Int): String = "$unionPath/$index"

   fun items(arraySchemaPath: String): String = "$arraySchemaPath/items"

   fun values(mapSchemaPath: String): String = "$mapSchemaPath/values"

   private val FIELD = Regex(".*/fields/\\d+")

   /** Whether [path] addresses a field, as [field] builds them */
   fun isField(path: String): Boolean = FIELD.matches(path)
}
