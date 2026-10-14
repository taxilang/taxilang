package lang.taxi.generators.avro

import lang.taxi.TaxiDocument
import lang.taxi.generators.GeneratedTaxiCode
import lang.taxi.generators.JsonSourceDocument
import lang.taxi.generators.Logger
import lang.taxi.generators.SchemaWriter
import lang.taxi.generators.SourceMap
import org.apache.avro.Schema
import org.apache.avro.SchemaParseException
import java.net.URI
import java.nio.file.Path
import kotlin.io.path.readText

class TaxiGenerator(
   private val schemaWriter: SchemaWriter = SchemaWriter(),
   private val logger: Logger = Logger()
) {

   fun generate(schemaFile: Path): GeneratedTaxiCode {
      return generate(schemaFile.readText(), schemaFile.toAbsolutePath().toString())
   }

   /**
    * Generates from the schema's text, so every generated field is also located in it
    * ([SourceMap.locations]), for [AvroSourceAnnotator] to write metadata back to.
    */
   fun generate(avroSchema: String, path: String): GeneratedTaxiCode {
      val schema = try {
         Schema.Parser().parse(avroSchema)
      } catch (e:SchemaParseException) {
         throw RuntimeException("Avro file $path is invalid: ${e.message}")
      }
      return generate(schema, path, AvroSourceDocument.parse(avroSchema, path))
   }

   /**
    * Generates a Taxi doc, and associated source code for the avro schema.
    * Note that the original avro schema is embedded in the compilation units of the
    * generated types. This is needed for serialization / deserialization.
    *
    * The schema's text isn't known here, so nothing is located ([SourceMap.locations] is
    * empty). Generate from the text to locate members.
    */
   fun generate(avroSchema: Schema, uri: String): GeneratedTaxiCode = generate(avroSchema, uri, null)

   private fun generate(avroSchema: Schema, uri: String, sourceDocument: JsonSourceDocument?): GeneratedTaxiCode {
      val typeMapper = AvroTypeMapper(avroSchema, logger, uri, sourceDocument)
      val generatedTypes = typeMapper.generateTypes()
      val taxiDoc = TaxiDocument(generatedTypes, emptySet())
      val taxi = schemaWriter.generateSchemas(listOf(taxiDoc))
      val sourceMap = SourceMap.forMembers(uri, generatedTypes).copy(locations = typeMapper.locations)
      return GeneratedTaxiCode(taxi, logger.messages, sourceMap = sourceMap)
   }
}
