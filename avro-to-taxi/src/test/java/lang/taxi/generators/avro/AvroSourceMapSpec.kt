package lang.taxi.generators.avro

import com.google.common.io.Resources
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import lang.taxi.generators.JsonSourceDocument
import lang.taxi.generators.Logger
import lang.taxi.generators.MemberRef
import lang.taxi.generators.SourceMap
import lang.taxi.sources.SourceCodeLanguages
import lang.taxi.types.CompilationUnit
import org.apache.avro.Schema

/** The text of a test resource */
fun avroResource(name: String): String = Resources.getResource(name).readText()

/**
 * Fields are located as the [CompilationUnit] the generated objects carry: the file, the
 * field object's text, and where it starts. These tests check the location by asking the
 * document which element starts there - the same lookup [AvroSourceAnnotator] does - and
 * comparing the JSON pointer, which is easier to read than a line and column.
 */
class AvroSourceMapSpec : DescribeSpec({

   fun locations(fileName: String): Pair<SourceMap, JsonSourceDocument> {
      val avsc = avroResource(fileName)
      return TaxiGenerator().generate(avsc, fileName).sourceMap to AvroSourceDocument.parse(avsc, fileName)
   }

   /** The pointer of the element a field's location points at */
   fun Pair<SourceMap, JsonSourceDocument>.pathOf(typeName: String, fieldName: String): String {
      val (sourceMap, document) = this
      val location = sourceMap.locationOf(MemberRef.FieldRef(typeName, fieldName))
      location.shouldNotBeNull()
      location.source.language.shouldBe(SourceCodeLanguages.AVRO)
      location.source.sourceName.shouldBe(document.sourceName)
      val pointer = document.pointerAt(location.location)
      pointer.shouldNotBeNull()
      return pointer
   }

   describe("locating fields") {
      val film = locations("film.avsc")

      it("locates the root record's fields, as the field object") {
         film.pathOf("com.example.media.Film", "title").shouldBe("/fields/0")
         film.pathOf("com.example.media.Film", "crew").shouldBe("/fields/5")
         val title = film.first.locationOf(MemberRef.FieldRef("com.example.media.Film", "title"))!!
         title.source.content.shouldBe("""{"name":"title","type":"string"}""")
      }

      it("locates the fields of a record declared inline as a field's type") {
         film.pathOf("com.example.media.film.Director", "name").shouldBe("/fields/1/type/fields/0")
         film.pathOf("com.example.media.film.Director", "age").shouldBe("/fields/1/type/fields/1")
      }

      it("locates the fields of a record referenced by name at its declaration") {
         // `producer` refers to `Person`, declared by `director`: a second model is generated,
         // but its fields are the one field object each
         film.pathOf("com.example.media.film.Producer", "name").shouldBe("/fields/1/type/fields/0")
         // ... and through a nullable union and an array, for `crew`
         film.pathOf("com.example.StageHand", "age").shouldBe("/fields/1/type/fields/1")
      }

      it("follows arrays, nullable unions, and single-type unions") {
         val addressBook = locations("addressBook.avsc")
         addressBook.pathOf("simple.AddressBook", "people").shouldBe("/fields/0")
         addressBook.pathOf("simple.addressbook.People", "email").shouldBe("/fields/0/type/items/fields/2")
         addressBook.pathOf("simple.addressbook.people.Phones", "number")
            .shouldBe("/fields/0/type/items/fields/3/type/items/fields/0")
      }

      it("locates every generated field") {
         val (sourceMap, _) = film
         // Film 6, Director 2, Producer 2, StageHand 2
         sourceMap.locations.keys.filterIsInstance<MemberRef.FieldRef>().size.shouldBe(12)
      }

      it("locates the fields of a schema whose root is an array") {
         locations("addressBookArray.avsc").pathOf("simple.AddressBook", "people").shouldBe("/items/fields/0")
      }
   }

   describe("locating models and enums") {
      /** The pointer of the element a type's location points at */
      fun Pair<SourceMap, JsonSourceDocument>.pathOf(typeName: String): String? {
         val (sourceMap, document) = this
         return sourceMap.locationOf(MemberRef.TypeRef(typeName))?.let { document.pointerAt(it.location) }
      }

      it("locates a model at the record it was generated from") {
         val film = locations("film.avsc")
         film.pathOf("com.example.media.Film").shouldBe("")
         film.pathOf("com.example.media.film.Director").shouldBe("/fields/1/type")
      }

      it("locates every model generated from one record at that record's declaration") {
         // `producer` and `crew` refer to `Person` by name
         val film = locations("film.avsc")
         film.pathOf("com.example.media.film.Producer").shouldBe("/fields/1/type")
         film.pathOf("com.example.StageHand").shouldBe("/fields/1/type")
      }

      it("locates an enum at its declaration") {
         locations("addressBook.avsc").pathOf("simple.addressbook.people.phones.Type")
            .shouldBe("/fields/0/type/items/fields/3/type/items/fields/1/type")
      }

      it("leaves the model's own compilation unit as the record's schema, which reads its messages") {
         val avsc = avroResource("film.avsc")
         val schema = Schema.Parser().parse(avsc)
         val types = AvroTypeMapper(schema, Logger(), "film.avsc", AvroSourceDocument.parse(avsc, "film.avsc")).generateTypes()
         val director = types.single { it.qualifiedName == "com.example.media.film.Director" }
         director.compilationUnits.single().source.content.shouldBe(schema.getField("director").schema().toString(true))
      }
   }

   describe("the file-name maps") {
      it("are filled as before") {
         val (sourceMap, _) = locations("film.avsc")
         sourceMap.getSourceFileNameForType("com.example.media.Film").shouldBe(listOf("film.avsc"))
      }
   }

   describe("generating from a parsed schema") {
      it("locates nothing, as the schema's text isn't known") {
         val schema = Schema.Parser().parse(avroResource("film.avsc"))
         val generated = TaxiGenerator().generate(schema, "film.avsc")
         generated.sourceMap.locations.shouldBeEmpty()
         generated.concatenatedSource.shouldContain("model Film")
      }
   }
})
