package lang.taxi.generators.openApi

import io.kotest.matchers.shouldBe
import lang.taxi.generators.hasErrors
import lang.taxi.generators.openApi.BillingOpenApiSpec.NAMESPACE
import lang.taxi.testing.TestHelpers.expectToCompileTheSame
import org.intellij.lang.annotations.Language
import org.junit.jupiter.api.Test

/**
 * OpenAPI 3.1 specs. The swagger parser reads these differently from 3.0 specs: every schema is
 * a `JsonSchema` rather than a `StringSchema`, `ArraySchema` and so on, a schema may list
 * several `type`s (with "null" in place of `nullable`), and references to parameters, request
 * bodies and responses are left as written. The taxi generated should be what the equivalent
 * 3.0 spec generates.
 */
class OpenApi31Test {

   @Test
   fun `the billing spec as 3_1 generates the same taxi as it does as 3_0`() {
      val asOpenApi30 = TaxiGenerator().generateAsStrings(BillingOpenApiSpec.yaml, NAMESPACE)
      val asOpenApi31 = TaxiGenerator().generateAsStrings(BillingOpenApiSpec.yamlAsOpenApi31, NAMESPACE)

      asOpenApi31.messages.hasErrors() shouldBe false
      expectToCompileTheSame(generated = asOpenApi31.taxi, expected = asOpenApi30.concatenatedSource)
   }

   @Test
   fun `scalar formats map to the same types as in 3_0`() {
      openApi31Yaml(
         schemas = """
            Person:
              type: object
              properties:
                name:
                  type: string
                age:
                  type: integer
                  format: int32
                height:
                  type: number
                active:
                  type: boolean
                born:
                  type: string
                  format: date
                lastSeen:
                  type: string
                  format: date-time
                id:
                  type: string
                  format: uuid
                secret:
                  type: string
                  format: password
                homepage:
                  type: string
                  format: uri
         """
      ) shouldGenerate """
         namespace vyne.openApi {
            type uuid inherits String
            type password inherits String

            closed model Person {
               name : String
               age : Int
               height : Decimal
               active : Boolean
               born : Date
               lastSeen : Instant
               id : uuid
               secret : password
               homepage : String
            }
         }
      """
   }

   @Test
   fun `a null type makes a field nullable`() {
      openApi31Yaml(
         schemas = """
            Person:
              type: object
              required: [ name, nickname ]
              properties:
                name:
                  type: string
                nickname:
                  type: [ string, "null" ]
                born:
                  type: [ "null", string ]
                  format: date
         """
      ) shouldGenerate """
         namespace vyne.openApi {
            closed model Person {
               name : String
               nickname : String?
               born : Date?
            }
         }
      """
   }

   @Test
   fun `arrays of scalars, of models and of arrays`() {
      openApi31Yaml(
         schemas = """
            Tag:
              type: object
              properties:
                label:
                  type: string
            Tags:
              type: array
              items:
                ${'$'}ref: "#/components/schemas/Tag"
            Post:
              type: object
              properties:
                keywords:
                  type: array
                  items:
                    type: string
                tags:
                  type: array
                  items:
                    ${'$'}ref: "#/components/schemas/Tag"
                grid:
                  type: array
                  items:
                    type: array
                    items:
                      type: integer
                related:
                  ${'$'}ref: "#/components/schemas/Tags"
                ratings:
                  type: [ array, "null" ]
                  items:
                    type: number
         """
      ) shouldGenerate """
         namespace vyne.openApi {
            closed model Tag {
               label : String
            }

            closed model Post {
               keywords : String[]
               tags : Tag[]
               grid : Array<Array<Int>>
               related : Tag[]
               ratings : Decimal[]?
            }
         }
      """
   }

   @Test
   fun `enums, including a nullable enum`() {
      openApi31Yaml(
         schemas = """
            Order:
              type: object
              properties:
                status:
                  type: string
                  enum: [ pending, shipped ]
                priority:
                  type: [ string, "null" ]
                  enum: [ high, low, null ]
         """
      ) shouldGenerate """
         namespace vyne.openApi {
            enum OrderStatus {
               pending,
               shipped
            }

            enum OrderPriority {
               high,
               low
            }

            closed model Order {
               status : OrderStatus
               priority : OrderPriority?
            }
         }
      """
   }

   @Test
   fun `a component with allOf`() {
      openApi31Yaml(
         schemas = """
            Named:
              type: object
              properties:
                name:
                  type: string
            Organisation:
              allOf:
                - ${'$'}ref: "#/components/schemas/Named"
                - properties:
                    age:
                      type: integer
         """
      ) shouldGenerate """
         namespace vyne.openApi {
            closed model Named {
               name : String
            }

            closed model Organisation inherits Named {
               age : Int
            }
         }
      """
   }

   @Test
   fun `a ref with a description alongside it`() {
      openApi31Yaml(
         schemas = """
            Address:
              type: object
              properties:
                street:
                  type: string
            Person:
              type: object
              properties:
                home:
                  ${'$'}ref: "#/components/schemas/Address"
                  description: Where they live
         """
      ) shouldGenerate """
         namespace vyne.openApi {
            closed model Address {
               street : String
            }

            closed model Person {
               [[ Where they live ]]
               home : Address
            }
         }
      """
   }

   @Test
   fun `referenced parameters, request bodies and responses, and path-level parameters`() {
      openApi31Yaml(
         paths = """
            /people/{id}:
              parameters:
                - ${'$'}ref: "#/components/parameters/Id"
              get:
                operationId: getPerson
                parameters:
                  - ${'$'}ref: "#/components/parameters/Verbose"
                responses:
                  '200':
                    ${'$'}ref: "#/components/responses/Person"
              put:
                operationId: updatePerson
                requestBody:
                  ${'$'}ref: "#/components/requestBodies/Person"
                responses:
                  '200':
                    ${'$'}ref: "#/components/responses/Person"
         """,
         schemas = """
            Person:
              type: object
              properties:
                name:
                  type: string
         """,
         otherComponents = """
            parameters:
              Id:
                name: id
                in: path
                required: true
                schema:
                  type: string
              Verbose:
                name: verbose
                in: query
                schema:
                  type: boolean
            requestBodies:
              Person:
                required: true
                content:
                  application/json:
                    schema:
                      ${'$'}ref: "#/components/schemas/Person"
            responses:
              Person:
                description: A person
                content:
                  application/json:
                    schema:
                      ${'$'}ref: "#/components/schemas/Person"
         """
      ) shouldGenerate """
         namespace vyne.openApi {
            closed parameter model Person {
               name : String
            }

            service PeopleIdService {
               @taxi.http.HttpOperation(method = "GET" , url = "http://people.acme.com/people/{id}")
               operation getPerson(
                  @taxi.http.PathVariable(value = "id") id : String,
                  @taxi.http.QueryVariable(value = "verbose") verbose : Boolean?
               ) : Person
               @taxi.http.HttpOperation(method = "PUT" , url = "http://people.acme.com/people/{id}")
               write operation updatePerson(
                  @taxi.http.PathVariable(value = "id") id : String,
                  @taxi.http.RequestBody person : Person
               ) : Person
            }
         }
      """
   }

   private infix fun String.shouldGenerate(@Language("taxi") expectedTaxi: String) {
      val generated = TaxiGenerator().generateAsStrings(this, "vyne.openApi", primitiveScalars)
      generated.messages.hasErrors() shouldBe false
      expectToCompileTheSame(generated = generated.taxi, expected = expectedTaxi)
   }

   /** A 3.1 spec. Without [paths] it has none, as 3.1 allows. */
   private fun openApi31Yaml(
      @Language("yaml")
      schemas: String = "",
      @Language("yaml")
      paths: String = "",
      @Language("yaml")
      otherComponents: String = ""
   ): String = """
      |openapi: "3.1.0"
      |info:
      |  version: 1.0.0
      |  title: People
      |servers:
      |  - url: http://people.acme.com
      ${if (paths.isBlank()) "" else "|paths:"}
      ${paths.trimIndent().prependIndent("|  ")}
      |components:
      |  schemas:
      ${schemas.trimIndent().prependIndent("|    ").ifBlank { "|    {}" }}
      ${otherComponents.trimIndent().prependIndent("|  ")}
   """.trimMargin()
}
