package lang.taxi.generators.avro

import lang.taxi.TaxiDocument
import lang.taxi.generators.GeneratedTaxiCode
import lang.taxi.generators.Logger
import lang.taxi.generators.SchemaWriter
import org.apache.avro.Schema
import java.nio.file.Path

class TaxiGenerator(
   private val schemaWriter: SchemaWriter = SchemaWriter(),
   private val logger: Logger = Logger()
) {

   fun generate(schemaFile: Path):Pair<TaxiDocument,GeneratedTaxiCode>  {
      val avroSchema = Schema.Parser().parse(schemaFile.toFile())
      return generate(avroSchema)
   }
   fun generate(avroSchema:String):Pair<TaxiDocument,GeneratedTaxiCode>  {
      val schema = Schema.Parser().parse(avroSchema)
      return generate(schema)
   }

   /**
    * Generates a Taxi doc, and associated source code for the avro schema.
    * Note that the original avro schema is embedded in the compilation units of the
    * generated types. This is needed for serialization / deserialization
    */
   fun generate(avroSchema: Schema): Pair<TaxiDocument,GeneratedTaxiCode> {
      val generatedTypes = AvroTypeMapper(avroSchema, logger).generateTypes()
      val taxiDoc = TaxiDocument(generatedTypes, emptySet())
      val taxi = schemaWriter.generateSchemas(listOf(taxiDoc))
      return taxiDoc to GeneratedTaxiCode(taxi, logger.messages)
   }
}
