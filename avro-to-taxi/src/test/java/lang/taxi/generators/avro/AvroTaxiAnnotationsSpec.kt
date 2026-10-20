package lang.taxi.generators.avro

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import lang.taxi.TaxiDocument
import lang.taxi.compiled
import lang.taxi.generators.GeneratedTaxiCode
import lang.taxi.generators.Level
import lang.taxi.types.Annotation
import org.intellij.lang.annotations.Language

/**
 * `taxi.annotations`: annotations declared in an Avro schema, added to the generated fields,
 * models and enums.
 */
class AvroTaxiAnnotationsSpec : DescribeSpec({
   val avroField = AvroFieldAnnotation.NAME
   val avroMessage = AvroMessageAnnotation.NAME

   fun generate(@Language("json") avsc: String): GeneratedTaxiCode = TaxiGenerator().generate(avsc, "person.avsc")

   fun compile(generated: GeneratedTaxiCode): TaxiDocument = generated.taxi.compiled()

   fun TaxiDocument.annotationsOf(model: String, field: String): List<Annotation> =
      objectType(model).field(field).annotations.map { Annotation(it.name, it.parameters) }

   /** A `Person` record in namespace `acme`, with [fields] and the [recordProperties] given */
   fun person(@Language("json") fields: String, @Language("json") recordProperties: String = ""): String = """
      {
         "type": "record",
         "name": "Person",
         "namespace": "acme",
         ${if (recordProperties.isBlank()) "" else "$recordProperties,"}
         "fields": [ $fields ]
      }
   """.trimIndent()

   describe("annotations on a field") {
      it("are added to the field, after the generator's @AvroField") {
         val generated = generate(
            person(
               """
               { "name": "id", "type": "string", "taxi.annotations": ["@Id", "@com.acme.Indexed", "@Cache(ttl = 30, region = \"eu\", enabled = true)"] }
               """
            )
         )
         generated.messages.shouldBeEmpty()
         compile(generated).annotationsOf("acme.Person", "id").shouldContainExactly(
            Annotation(avroField, mapOf("ordinal" to 0)),
            Annotation("Id"),
            Annotation("com.acme.Indexed"),
            Annotation("Cache", mapOf("ttl" to 30, "region" to "eu", "enabled" to true))
         )
      }

      it("are in the generated taxi, on the field") {
         val generated = generate(person("""{ "name": "id", "type": "string", "taxi.annotations": ["@Id"] }"""))
         generated.concatenatedSource.shouldContain(Regex("""@lang\.taxi\.formats\.AvroField\(ordinal = 0\)\s+@Id\s+id : """))
      }

      it("can be declared as a single string, which can hold several") {
         val generated = generate(person("""{ "name": "id", "type": "string", "taxi.annotations": "@Id @Indexed" }"""))
         compile(generated).annotationsOf("acme.Person", "id").map { it.name }.shouldContainExactly(avroField, "Id", "Indexed")
      }

      it("sit beside taxi.dataType") {
         val generated = generate(
            person(
               """
               { "name": "id", "type": "string", "taxi.dataType": { "name": "acme.PersonId", "create": true }, "taxi.annotations": ["@Id"] }
               """
            )
         )
         val field = compile(generated).objectType("acme.Person").field("id")
         field.type.qualifiedName.shouldBe("acme.PersonId")
         field.annotations.map { it.name }.shouldContainExactly(avroField, "Id")
      }

      it("are on the field when its type is a nullable union") {
         val generated = generate(
            person(
               """
               { "name": "email", "type": ["null", "string"], "taxi.annotations": ["@Sensitive"] }
               """
            )
         )
         val field = compile(generated).objectType("acme.Person").field("email")
         field.nullable.shouldBe(true)
         field.annotations.map { it.name }.shouldContainExactly(avroField, "Sensitive")
      }

      it("are on the field, not the model, when its type is a record declared inline") {
         val generated = generate(
            person(
               """
               {
                  "name": "address",
                  "taxi.annotations": ["@Embedded"],
                  "type": { "type": "record", "name": "Address", "fields": [ { "name": "street", "type": "string" } ] }
               }
               """
            )
         )
         val compiled = compile(generated)
         compiled.annotationsOf("acme.Person", "address").map { it.name }.shouldContainExactly(avroField, "Embedded")
         compiled.objectType("acme.person.Address").annotations.map { it.qualifiedName }.shouldContainExactly(avroMessage)
      }
   }

   describe("annotations on a record") {
      it("are added to the model, after the generator's @AvroMessage") {
         val generated = generate(
            person(
               """{ "name": "id", "type": "string" }""",
               recordProperties = """"taxi.annotations": ["@Entity(table = \"people\")"]"""
            )
         )
         generated.messages.shouldBeEmpty()
         compile(generated).objectType("acme.Person").annotations.map { Annotation(it.name, it.parameters) }.shouldContainExactly(
            Annotation(avroMessage),
            Annotation("Entity", mapOf("table" to "people"))
         )
      }

      it("are read from a record declared inline as a field's type") {
         val generated = generate(
            person(
               """
               {
                  "name": "address",
                  "type": {
                     "type": "record",
                     "name": "Address",
                     "taxi.annotations": ["@Embeddable"],
                     "fields": [ { "name": "street", "type": "string" } ]
                  }
               }
               """
            )
         )
         compile(generated).objectType("acme.person.Address").annotations.map { it.qualifiedName }
            .shouldContainExactly(avroMessage, "Embeddable")
      }

      it("are added to every model generated from the record, and a problem is reported once") {
         // `director` declares `Contact`; `producer` references it by name, and is generated as
         // a second model
         val generated = generate(
            person(
               """
               {
                  "name": "director",
                  "type": {
                     "type": "record",
                     "name": "Contact",
                     "taxi.annotations": ["@Audited", "not an annotation"],
                     "fields": [ { "name": "name", "type": "string", "taxi.annotations": ["Id"] } ]
                  }
               },
               { "name": "producer", "type": "Contact" }
               """
            )
         )
         generated.messages.shouldHaveSize(2)
         generated.messages.map { it.message }.let { messages ->
            messages.single { it.contains("declared on record acme.Contact") }
            messages.single { it.contains("declared on field 'name' of record acme.Contact") }
         }
         val compiled = compile(generated)
         compiled.objectType("acme.person.Director").annotations.map { it.qualifiedName }.shouldContainExactly(avroMessage, "Audited")
         compiled.objectType("acme.person.Producer").annotations.map { it.qualifiedName }.shouldContainExactly(avroMessage, "Audited")
      }
   }

   describe("annotations on an enum") {
      it("are added to the enum") {
         val generated = generate(
            person(
               """
               {
                  "name": "status",
                  "type": { "type": "enum", "name": "Status", "symbols": ["ACTIVE", "RETIRED"], "taxi.annotations": ["@Sensitive"] }
               }
               """
            )
         )
         generated.messages.shouldBeEmpty()
         compile(generated).enumType("acme.person.Status").annotations.map { it.qualifiedName }.shouldContainExactly("Sensitive")
      }
   }

   describe("annotations that can't be used") {
      it("are reported and left out when they can't be read, keeping the rest") {
         val generated = generate(person("""{ "name": "id", "type": "string", "taxi.annotations": ["@Id", "not an annotation"] }"""))
         generated.messages.single().level.shouldBe(Level.WARN)
         generated.messages.single().message.shouldContain("'not an annotation' declared on field 'id' of record acme.Person")
         compile(generated).annotationsOf("acme.Person", "id").map { it.name }.shouldContainExactly(avroField, "Id")
      }

      it("are reported when they're not a list of strings") {
         val generated = generate(person("""{ "name": "id", "type": "string", "taxi.annotations": { "name": "Id" } }"""))
         generated.messages.single().message.shouldContain("should be a list of strings")
         compile(generated).annotationsOf("acme.Person", "id").map { it.name }.shouldContainExactly(avroField)
      }

      it("can't replace the generator's @AvroField or @AvroMessage, which say how messages are read") {
         val generated = generate(
            person(
               """
               { "name": "id", "type": "string", "taxi.annotations": ["@AvroField(ordinal = 5)", "@Id"] }
               """,
               recordProperties = """"taxi.annotations": ["@lang.taxi.formats.AvroMessage", "@Entity"]"""
            )
         )
         generated.messages.shouldHaveSize(2)
         generated.messages.forEach { it.level.shouldBe(Level.WARN) }
         generated.messages.map { it.message }.let { messages ->
            messages.single { it.contains("@AvroField declared on field 'id'") }
               .shouldContain("the generator writes @$avroField there itself")
            messages.single { it.contains("@lang.taxi.formats.AvroMessage declared on record acme.Person") }
               .shouldContain("can't be replaced")
         }
         val compiled = compile(generated)
         compiled.annotationsOf("acme.Person", "id").shouldContainExactly(
            Annotation(avroField, mapOf("ordinal" to 0)),
            Annotation("Id")
         )
         compiled.objectType("acme.Person").annotations.map { it.qualifiedName }.shouldContainExactly(avroMessage, "Entity")
      }

      it("are reported when declared on a field's inline type schema rather than the field") {
         val generated = generate(
            person(
               """
               { "name": "id", "type": { "type": "string", "taxi.annotations": ["@Id"] } },
               { "name": "email", "type": ["null", { "type": "string", "taxi.annotations": ["@Sensitive"] }] }
               """
            )
         )
         generated.messages.shouldHaveSize(2)
         generated.messages[0].message.shouldContain("The taxi.annotations on the type of field 'id' of record acme.Person has been ignored")
         generated.messages[0].message.shouldContain("declared on the field, next to its name and type")
         generated.messages[1].message.shouldContain("field 'email'")
         val compiled = compile(generated)
         compiled.annotationsOf("acme.Person", "id").map { it.name }.shouldContainExactly(avroField)
         compiled.annotationsOf("acme.Person", "email").map { it.name }.shouldContainExactly(avroField)
      }
   }
})
