package lang.taxi.generators

import com.fasterxml.jackson.core.json.JsonReadFeature
import com.fasterxml.jackson.databind.json.JsonMapper
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import lang.taxi.sources.SourceLocation

class JsonSourceDocumentSpec : DescribeSpec({
   val source = """
      {
         // a comment, which the mapper below accepts
         "name": "Film",
         "fields": [
            { "name": "title", "type": "string" },
            {
               "name": "director",
               "type": "string"
            }
         ]
      }
   """.trimIndent()
   val mapper = JsonMapper.builder().enable(JsonReadFeature.ALLOW_JAVA_COMMENTS).build()
   val document = JsonSourceDocument.parse(source, "film.avsc", mapper, "avro")

   describe("locating elements") {
      it("records where every value starts, by pointer") {
         val title = document.compilationUnitAt("/fields/0")
         title.shouldNotBeNull()
         title.location.shouldBe(SourceLocation(5, 7))
         title.source.sourceName.shouldBe("film.avsc")
         title.source.language.shouldBe("avro")
         title.source.content.shouldBe("""{"name":"title","type":"string"}""")
         document.compilationUnitAt("/fields/1")!!.location.shouldBe(SourceLocation(6, 7))
      }

      it("maps a location back to the pointer of the value starting there") {
         document.pointerAt(SourceLocation(6, 7)).shouldBe("/fields/1")
         document.pointerAt(SourceLocation(1, 1)).shouldBe("")
         document.pointerAt(SourceLocation(2, 2)).shouldBeNull()
      }

      it("has no element where nothing is") {
         document.nodeAt("/fields/7").shouldBeNull()
         document.compilationUnitAt("/fields/7").shouldBeNull()
      }
   }

   describe("writing") {
      it("serialises the tree with the mapper it was parsed with") {
         val written = JsonSourceDocument.parse(source, "film.avsc", mapper, "avro").apply {
            (nodeAt("/fields/0") as com.fasterxml.jackson.databind.node.ObjectNode).put("doc", "The title")
         }.write()
         written.shouldBe("""{"name":"Film","fields":[{"name":"title","type":"string","doc":"The title"},{"name":"director","type":"string"}]}""")
      }
   }
})
