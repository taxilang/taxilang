package lang.taxi.generators

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import lang.taxi.generators.SchemaMetadataAnnotations.ParseResult
import lang.taxi.types.Annotation
import java.math.BigDecimal

class SchemaMetadataAnnotationsSpec : DescribeSpec({

   fun parsed(source: String): List<Annotation> {
      val result = SchemaMetadataAnnotations.parse(source)
      result.shouldBeInstanceOf<ParseResult.Parsed>()
      return result.annotations
   }

   fun invalidReason(source: String): String {
      val result = SchemaMetadataAnnotations.parse(source)
      result.shouldBeInstanceOf<ParseResult.Invalid>()
      return result.reason
   }

   describe("parsing a declaration") {
      it("reads a bare annotation") {
         parsed("@Id").shouldBe(listOf(Annotation("Id")))
      }

      it("reads a qualified name") {
         parsed("@com.acme.Id").shouldBe(listOf(Annotation("com.acme.Id")))
      }

      it("reads empty parentheses as no parameters") {
         parsed("@Id()").shouldBe(listOf(Annotation("Id")))
      }

      it("reads named string, number and boolean parameters") {
         parsed("""@Cache(region = "eu", ttl = 30, ratio = 0.5, enabled = true)""").single()
            .shouldBe(
               Annotation(
                  "Cache",
                  mapOf("region" to "eu", "ttl" to 30, "ratio" to BigDecimal("0.5"), "enabled" to true)
               )
            )
      }

      it("reads single-quoted strings") {
         parsed("@Cache(region = 'eu')").single().parameters.shouldBe(mapOf("region" to "eu"))
      }

      it("reads a single unnamed parameter as value") {
         parsed("""@Name("person")""").single().parameters.shouldBe(mapOf("value" to "person"))
      }

      it("reads several annotations from one string") {
         parsed("@Id @Cache(ttl = 30)\n@com.acme.Indexed").map { it.name }
            .shouldBe(listOf("Id", "Cache", "com.acme.Indexed"))
      }

      it("keeps the text of each annotation as written") {
         val result = SchemaMetadataAnnotations.parse("@Id   @Cache( ttl = 30 )")
         result.shouldBeInstanceOf<ParseResult.Parsed>()
         result.written.shouldBe(listOf("@Id", "@Cache( ttl = 30 )"))
      }

      it("reads a blank declaration as no annotations") {
         parsed("  ").shouldBeEmpty()
      }

      it("rejects text that isn't an annotation") {
         invalidReason("Id").shouldContain("unexpected 'Id'")
      }

      it("rejects an annotation followed by something else") {
         invalidReason("@Id and more").shouldContain("unexpected 'and'")
      }

      it("rejects an unfinished annotation") {
         invalidReason("@Cache(ttl = 30").shouldContain("unexpected '(' at position 7")
      }

      it("rejects an annotation with nothing after the @") {
         invalidReason("@").shouldContain("ends before the annotation is complete")
      }

      it("rejects characters Taxi doesn't use") {
         invalidReason("@Id #").shouldContain("unexpected")
      }

      it("rejects an enum reference as a value") {
         invalidReason("@Cache(eviction = com.acme.Eviction.Lru)").shouldContain("only strings, numbers and booleans")
      }

      it("rejects a list as a value") {
         invalidReason("@Cache(regions = [\"eu\"])").shouldContain("only strings, numbers and booleans")
      }

      it("rejects null as a value") {
         invalidReason("@Cache(region = null)").shouldContain("only strings, numbers and booleans")
      }
   }

   describe("reading declarations from source metadata") {
      it("reads a list of strings") {
         val logger = Logger()
         SchemaMetadataAnnotations.read(listOf("@Id", "@Cache(ttl = 30)"), "Person.id", logger).map { it.name }
            .shouldBe(listOf("Id", "Cache"))
         logger.messages.shouldBeEmpty()
      }

      it("reads a single string") {
         SchemaMetadataAnnotations.read("@Id @Cache(ttl = 30)", "Person.id", Logger()).map { it.name }
            .shouldBe(listOf("Id", "Cache"))
      }

      it("reads nothing when nothing is declared") {
         SchemaMetadataAnnotations.read(null, "Person.id", Logger()).shouldBeEmpty()
      }

      it("warns about a bad declaration, leaves it out, and keeps the rest") {
         val logger = Logger()
         SchemaMetadataAnnotations.read(listOf("@Id", "not an annotation", 42), "Person.id", logger)
            .shouldBe(listOf(Annotation("Id")))
         logger.messages.shouldHaveSize(2)
         logger.messages.map { it.level }.toSet().shouldBe(setOf(Level.WARN))
         logger.messages[0].message.shouldContain("'not an annotation' declared on Person.id has been ignored")
         logger.messages[1].message.shouldContain("42")
      }

      it("warns when the declarations aren't a list or a string") {
         val logger = Logger()
         SchemaMetadataAnnotations.read(mapOf("name" to "Id"), "Person.id", logger).shouldBeEmpty()
         logger.messages.single().message.shouldContain("should be a list of strings")
      }
   }

   describe("matching names") {
      it("matches equal names, and a name without a namespace against the last part of one with") {
         SchemaMetadataAnnotations.sameName("Id", "Id").shouldBe(true)
         SchemaMetadataAnnotations.sameName("Id", "com.acme.Id").shouldBe(true)
         SchemaMetadataAnnotations.sameName("com.acme.Id", "Id").shouldBe(true)
         SchemaMetadataAnnotations.sameName("com.acme.Id", "com.other.Id").shouldBe(false)
         SchemaMetadataAnnotations.sameName("Id", "Identifier").shouldBe(false)
      }
   }

   describe("keeping generated annotations that can't be replaced") {
      val httpOperation = Annotation("taxi.http.HttpOperation", mapOf("method" to "GET", "url" to "http://acme.com"))

      it("leaves out declared annotations with the same name, in full or not, and warns") {
         val logger = Logger()
         SchemaMetadataAnnotations.withoutReplacementsOf(
            kept = listOf(httpOperation),
            declared = listOf(Annotation("taxi.http.HttpOperation"), Annotation("HttpOperation"), Annotation("Id")),
            declaredOn = "operation getPerson",
            logger = logger
         ).shouldBe(listOf(Annotation("Id")))
         logger.messages.shouldHaveSize(2)
         logger.messages.first().message.shouldContain("@taxi.http.HttpOperation declared on operation getPerson has been ignored")
      }

      it("keeps everything when nothing clashes") {
         val logger = Logger()
         SchemaMetadataAnnotations.withoutReplacementsOf(listOf(httpOperation), listOf(Annotation("Id")), "operation getPerson", logger)
            .shouldBe(listOf(Annotation("Id")))
         logger.messages.shouldBeEmpty()
      }
   }

   describe("merging with generated annotations") {
      it("adds declared annotations after generated ones") {
         SchemaMetadataAnnotations.merge(listOf(Annotation("Generated")), listOf(Annotation("Id")))
            .map { it.name }.shouldBe(listOf("Generated", "Id"))
      }

      it("keeps the declared annotation when both have the same name") {
         val declared = Annotation("Cache", mapOf("ttl" to 30))
         SchemaMetadataAnnotations.merge(listOf(Annotation("Cache", mapOf("ttl" to 5))), listOf(declared))
            .shouldBe(listOf(declared))
      }
   }
})
