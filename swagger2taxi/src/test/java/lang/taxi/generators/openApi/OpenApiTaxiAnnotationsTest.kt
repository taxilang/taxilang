package lang.taxi.generators.openApi

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import lang.taxi.TaxiDocument
import lang.taxi.compiled
import lang.taxi.generators.GeneratedTaxiCode
import lang.taxi.generators.Level
import lang.taxi.types.Annotation
import org.intellij.lang.annotations.Language
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/**
 * `x-taxi-annotations`: annotations declared in the spec, added to the generated fields and types.
 */
class OpenApiTaxiAnnotationsTest {
   private val namespace = "acme"

   private fun generate(spec: String): GeneratedTaxiCode =
      TaxiGenerator().generateAsStrings(spec, namespace, primitiveScalars)

   private fun compile(generated: GeneratedTaxiCode): TaxiDocument = generated.taxi.compiled()

   private fun TaxiDocument.annotationsOf(model: String, field: String): List<Annotation> =
      objectType("$namespace.$model").field(field).annotations.map { Annotation(it.name, it.parameters) }

   /** [test], once per OpenAPI version */
   private fun inEachVersion(name: String, test: (version: String) -> Unit): List<DynamicTest> =
      listOf("3.0.0", "3.1.0").map { version -> dynamicTest("$name (OpenAPI $version)") { test(version) } }

   @Language("yaml")
   private fun personSpec(version: String, @Language("yaml") personProperties: String, @Language("yaml") personExtensions: String = "") = """
openapi: "$version"
info:
  version: 1.0.0
  title: People
paths: {}
components:
  schemas:
    PersonId:
      type: string
    Person:
      type: object
${personExtensions.prependIndent("      ")}
      properties:
${personProperties.prependIndent("        ")}
""".trimStart()

   @TestFactory
   fun `annotations on a property are added to the field`() = inEachVersion("field annotations") { version ->
      val generated = generate(
         personSpec(
            version, """
name:
  type: string
  x-taxi-annotations: ["@Id", "@com.acme.Indexed", "@Cache(ttl = 30, region = \"eu\", enabled = true)"]
""".trim()
         )
      )
      generated.messages.shouldBeEmpty()
      generated.concatenatedSource.shouldContain("@Id")
      compile(generated).annotationsOf("Person", "name").shouldContainExactly(
         Annotation("Id"),
         Annotation("com.acme.Indexed"),
         Annotation("Cache", mapOf("ttl" to 30, "region" to "eu", "enabled" to true))
      )
   }

   @Test
   fun `the generated taxi has the annotation on the field`() {
      val generated = generate(
         personSpec(
            "3.0.0", """
id:
  type: string
  x-taxi-annotations: ["@Id"]
""".trim()
         )
      )
      generated.concatenatedSource.shouldContain(Regex("""@Id\s+id : String"""))
   }

   @Test
   fun `one string can hold several annotations`() {
      val generated = generate(
         personSpec(
            "3.0.0", """
name:
  type: string
  x-taxi-annotations: "@Id @Cache(ttl = 30)"
""".trim()
         )
      )
      compile(generated).annotationsOf("Person", "name").map { it.name }.shouldContainExactly("Id", "Cache")
   }

   @Test
   fun `annotations on a component schema are added to the model`() {
      val generated = generate(
         personSpec(
            "3.0.0",
            personProperties = """
name:
  type: string
""".trim(),
            personExtensions = """x-taxi-annotations: ["@Entity(table = \"people\")"]"""
         )
      )
      compile(generated).objectType("$namespace.Person").annotations.single().let {
         it.name.shouldBe("Entity")
         it.parameters.shouldBe(mapOf("table" to "people"))
      }
   }

   @Test
   fun `annotations on a scalar or enum component schema are added to the type`() {
      @Language("yaml")
      val spec = """
openapi: "3.0.0"
info:
  version: 1.0.0
  title: People
paths: {}
components:
  schemas:
    PersonId:
      type: string
      x-taxi-annotations: ["@Sensitive"]
    Status:
      type: string
      enum: [Active, Retired]
      x-taxi-annotations: ["@Sensitive"]
    Person:
      type: object
      properties:
        id:
          ${'$'}ref: '#/components/schemas/PersonId'
        status:
          ${'$'}ref: '#/components/schemas/Status'
""".trimStart()
      val compiled = compile(generate(spec))
      compiled.objectType("$namespace.PersonId").annotations.map { it.name }.shouldContainExactly("Sensitive")
      compiled.enumType("$namespace.Status").annotations.map { it.name }.shouldContainExactly("Sensitive")
   }

   @Test
   fun `an inline object property's annotations are on the field, not the anonymous model`() {
      val generated = generate(
         personSpec(
            "3.0.0", """
address:
  type: object
  x-taxi-annotations: ["@Embedded"]
  properties:
    street:
      type: string
""".trim()
         )
      )
      val compiled = compile(generated)
      compiled.annotationsOf("Person", "address").map { it.name }.shouldContainExactly("Embedded")
      compiled.objectType("$namespace.AnonymousTypePersonAddress").annotations.shouldBeEmpty()
   }

   @Test
   fun `an annotation that can't be read is reported and left out, keeping the rest`() {
      val generated = generate(
         personSpec(
            "3.0.0", """
name:
  type: string
  x-taxi-annotations: ["@Id", "not an annotation"]
""".trim()
         )
      )
      generated.messages.single().level.shouldBe(Level.WARN)
      generated.messages.single().message.shouldContain("'not an annotation' declared on property 'name' of Person")
      compile(generated).annotationsOf("Person", "name").shouldContainExactly(Annotation("Id"))
   }

   @Test
   fun `a bad annotation on a component used several times is reported once`() {
      @Language("yaml")
      val spec = """
openapi: "3.0.0"
info:
  version: 1.0.0
  title: People
paths: {}
components:
  schemas:
    PersonId:
      type: string
      x-taxi-annotations: ["Sensitive"]
    Person:
      type: object
      properties:
        id:
          ${'$'}ref: '#/components/schemas/PersonId'
        managerId:
          ${'$'}ref: '#/components/schemas/PersonId'
""".trimStart()
      val generated = generate(spec)
      generated.messages.single().message.shouldContain("declared on schema PersonId")
      compile(generated).objectType("$namespace.PersonId").annotations.shouldBeEmpty()
   }

   @Test
   fun `in OpenAPI 3_0 annotations next to a ref are dropped by the parser, and reported`() {
      val generated = generate(
         personSpec(
            "3.0.0", """
id:
  ${'$'}ref: '#/components/schemas/PersonId'
  x-taxi-annotations: ["@Id"]
""".trim()
         )
      )
      val compiled = compile(generated)
      compiled.objectType("$namespace.Person").field("id").type.qualifiedName.shouldBe("$namespace.PersonId")
      compiled.annotationsOf("Person", "id").shouldBeEmpty()
      generated.messages.single().level.shouldBe(Level.WARN)
      generated.messages.single().message.shouldContain("allOf: [{ \$ref: '#/components/schemas/PersonId' }]")
   }

   @Test
   fun `in OpenAPI 3_1 annotations next to a ref are read`() {
      val generated = generate(
         personSpec(
            "3.1.0", """
id:
  ${'$'}ref: '#/components/schemas/PersonId'
  x-taxi-annotations: ["@Id"]
""".trim()
         )
      )
      generated.messages.shouldBeEmpty()
      val compiled = compile(generated)
      compiled.objectType("$namespace.Person").field("id").type.qualifiedName.shouldBe("$namespace.PersonId")
      compiled.annotationsOf("Person", "id").shouldContainExactly(Annotation("Id"))
   }

   @TestFactory
   fun `a ref wrapped in allOf carries annotations, and is typed as the referenced component`() =
      inEachVersion("allOf-wrapped ref") { version ->
         val generated = generate(
            personSpec(
               version, """
id:
  allOf:
    - ${'$'}ref: '#/components/schemas/PersonId'
  x-taxi-annotations: ["@Id"]
""".trim()
            )
         )
         generated.messages.shouldBeEmpty()
         val compiled = compile(generated)
         compiled.objectType("$namespace.Person").field("id").type.qualifiedName.shouldBe("$namespace.PersonId")
         compiled.annotationsOf("Person", "id").shouldContainExactly(Annotation("Id"))
         generated.concatenatedSource.shouldContain(Regex("""@Id\s+id : PersonId"""))
      }

   @Test
   fun `a ref wrapped in allOf without annotations is generated as before`() {
      // Unchanged by x-taxi-annotations support: a subtype of the referenced component
      val generated = generate(
         personSpec(
            "3.0.0", """
id:
  allOf:
    - ${'$'}ref: '#/components/schemas/PersonId'
""".trim()
         )
      )
      compile(generated).objectType("$namespace.Person").field("id").type.qualifiedName.shouldBe("$namespace.AnonymousTypePersonId")
   }
}
