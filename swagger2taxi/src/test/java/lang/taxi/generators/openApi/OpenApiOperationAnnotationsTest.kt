package lang.taxi.generators.openApi

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import lang.taxi.TaxiDocument
import lang.taxi.compiled
import lang.taxi.generators.GeneratedTaxiCode
import lang.taxi.generators.Level
import lang.taxi.services.Operation
import org.intellij.lang.annotations.Language
import org.junit.jupiter.api.Test

/**
 * `x-taxi-annotations` on operations, parameters and request bodies: added to the generated
 * operation and its parameters, after the annotations the generator writes itself.
 */
class OpenApiOperationAnnotationsTest {
   private val namespace = "acme"
   private val service = "$namespace.PeopleIdService"

   private fun generate(spec: String): GeneratedTaxiCode =
      TaxiGenerator().generateAsStrings(spec, namespace, primitiveScalars)

   private fun TaxiDocument.getPerson(): Operation = service(service).operation("getPerson")
   private fun Operation.annotationNames() = annotations.map { it.qualifiedName }
   private fun Operation.parameterAnnotationNames(name: String) = parameters.single { it.name == name }.annotations.map { it.qualifiedName }

   @Language("yaml")
   private fun spec(@Language("yaml") operationExtensions: String = "", @Language("yaml") idParameter: String = "") = """
openapi: "3.0.0"
info:
  version: 1.0.0
  title: People
servers:
  - url: http://people.acme.com
paths:
  /people/{id}:
    parameters:
      - name: id
        in: path
        required: true
        schema:
          type: string
${idParameter.prependIndent("        ")}
    get:
      operationId: getPerson
${operationExtensions.prependIndent("      ")}
      parameters:
        - name: verbose
          in: query
          schema:
            type: boolean
          x-taxi-annotations: ["@Deprecated(reason = \"Use detail\")"]
        - name: X-Trace
          in: header
          schema:
            type: string
          x-taxi-annotations: ["@Sensitive"]
        - ${'$'}ref: '#/components/parameters/Region'
      responses:
        '200':
          description: The person
          content:
            text/plain:
              schema:
                type: string
    post:
      operationId: updatePerson
      requestBody:
        x-taxi-annotations: ["@Audited"]
        content:
          application/json:
            schema:
              type: object
              properties:
                name:
                  type: string
      responses:
        '200':
          description: Done
components:
  parameters:
    Region:
      name: region
      in: query
      schema:
        type: string
      x-taxi-annotations: ["@Regional"]
""".trimStart()

   @Test
   fun `annotations on an operation follow the generated ones`() {
      val generated = generate(spec(operationExtensions = """x-taxi-annotations: ["@Cached(ttl = 30)", "@com.acme.Audited"]"""))
      generated.messages.shouldBeEmpty()
      val operation = generated.taxi.compiled().getPerson()
      operation.annotationNames().shouldContainExactly("taxi.http.HttpOperation", "Cached", "com.acme.Audited")
      operation.annotations[1].parameters.shouldBe(mapOf("ttl" to 30))
      generated.concatenatedSource.shouldContain(Regex("""@taxi\.http\.HttpOperation\(.*\)\s+@Cached\(ttl = 30\)\s+@com\.acme\.Audited\s+operation getPerson"""))
   }

   @Test
   fun `an operation annotation can't replace the generated HttpOperation, and is reported`() {
      val generated = generate(
         spec(
            operationExtensions = """x-taxi-annotations: ["@HttpOperation(method = \"POST\", url = \"http://elsewhere\")", "@taxi.http.HttpOperation(method = \"PUT\", url = \"http://elsewhere\")", "@Cached"]"""
         )
      )
      generated.messages.shouldHaveSize(2)
      generated.messages.map { it.level }.toSet().shouldBe(setOf(Level.WARN))
      generated.messages.first().message.shouldContain("@HttpOperation declared on operation getPerson (GET /people/{id}) has been ignored")
      val operation = generated.taxi.compiled().getPerson()
      operation.annotationNames().shouldContainExactly("taxi.http.HttpOperation", "Cached")
      operation.annotations.first().parameters["method"].shouldBe("GET")
      operation.annotations.first().parameters["url"].shouldBe("http://people.acme.com/people/{id}")
   }

   @Test
   fun `annotations on parameters follow the generated ones, wherever the parameter is declared`() {
      val generated = generate(spec(idParameter = """x-taxi-annotations: ["@Id"]"""))
      generated.messages.shouldBeEmpty()
      val operation = generated.taxi.compiled().getPerson()
      // Declared on the path item
      operation.parameterAnnotationNames("id").shouldContainExactly("taxi.http.PathVariable", "Id")
      // Declared on the operation
      operation.parameterAnnotationNames("verbose").shouldContainExactly("taxi.http.QueryVariable", "Deprecated")
      operation.parameters.single { it.name == "verbose" }.annotations.last().parameters.shouldBe(mapOf("reason" to "Use detail"))
      operation.parameterAnnotationNames("X_Trace").shouldContainExactly("taxi.http.HttpHeader", "Sensitive")
      // Declared in components/parameters, used by reference
      operation.parameterAnnotationNames("region").shouldContainExactly("taxi.http.QueryVariable", "Regional")
      generated.concatenatedSource.shouldContain(Regex("""@taxi\.http\.PathVariable\(value = "id"\)\s+@Id id : String"""))
   }

   @Test
   fun `a parameter annotation can't replace the generated one, and is reported`() {
      val generated = generate(spec(idParameter = """x-taxi-annotations: ["@PathVariable(value = \"other\")", "@Id"]"""))
      // The parameter is declared on the path item, so it's reported for each operation using it
      generated.messages.map { it.message.substringBefore(" has been ignored") }.shouldContainExactly(
         "The taxi annotation @PathVariable declared on parameter id of operation getPerson",
         "The taxi annotation @PathVariable declared on parameter id of operation updatePerson",
      )
      val id = generated.taxi.compiled().getPerson().parameters.single { it.name == "id" }
      id.annotations.map { it.qualifiedName }.shouldContainExactly("taxi.http.PathVariable", "Id")
      id.annotations.first().parameters["value"].shouldBe("id")
   }

   @Test
   fun `annotations on a parameter's schema are reported, as they belong on the parameter`() {
      @Language("yaml")
      val spec = spec().replace(
         """
          x-taxi-annotations: ["@Sensitive"]
""",
         """
            x-taxi-annotations: ["@Sensitive"]
"""
      )
      val generated = generate(spec)
      generated.messages.single().message.shouldContain("on the schema of parameter X-Trace of operation getPerson has been ignored")
      generated.taxi.compiled().getPerson().parameterAnnotationNames("X_Trace").shouldContainExactly("taxi.http.HttpHeader")
   }

   @Test
   fun `annotations on a request body follow the generated RequestBody`() {
      val generated = generate(spec())
      val body = generated.taxi.compiled().service(service).operation("updatePerson").parameters.last()
      body.annotations.map { it.qualifiedName }.shouldContainExactly("taxi.http.RequestBody", "Audited")
   }
}
