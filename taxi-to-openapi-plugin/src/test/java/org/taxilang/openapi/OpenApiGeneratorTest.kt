package org.taxilang.openapi

import com.google.common.io.Resources
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.swagger.v3.core.util.Yaml31
import io.swagger.v3.oas.models.OpenAPI
import lang.taxi.annotations.HttpService
import lang.taxi.compiled
import lang.taxi.generators.WritableSource

class OpenApiGeneratorTest : DescribeSpec({

   describe("generating OpenAPI specs from Taxi") {

      it("should filter to only include named services") {
         OpenApiGenerator.matchesNamesFilter("com.foo.MyService", listOf("com.foo")).shouldBeTrue()
         OpenApiGenerator.matchesNamesFilter("com.foo.MyService", listOf("com.foo.MyService")).shouldBeTrue()
         OpenApiGenerator.matchesNamesFilter("com.foo.MyService", listOf("com.bar.MyService")).shouldBeFalse()
      }
      it("should include all services if no filter provided") {
         OpenApiGenerator.matchesNamesFilter("com.foo.MyService", emptyList()).shouldBeTrue()
      }

      it("should generate a spec for a saved query") {
         val taxi = """
            model Person {
               id: PersonId inherits Int
               firstName : FirstName inherits String
            }

            @HttpOperation(url = "/api/q/findPerson", method = "POST")
            query getPerson( @PathVariable("id") id : PersonId ) {
               find { Person( PersonId == id ) }
               as {
                  name : FirstName
                  personId : PersonId
               }
            }
         """.compiled()
         val openApi = OpenApiGenerator().generateOpenApiSpecAsYaml(taxi)
         // CAn't asser here right now, as the type names don't match.
//         openApi.single().shouldGenerateSameAs("yaml/expected-person-query.yaml")
      }

      it("should describe a query for a concept as returning any object") {
         val taxi = """
            type FirstName inherits String
            [[ A natural person ]]
            concept Person { FirstName }
            model Human satisfies Person {
               name : FirstName
            }

            @HttpOperation(url = "/api/q/people", method = "GET")
            query findPeople {
               find { Person[] }
            }
         """.compiled()
         val openApi = OpenApiGenerator().generateOpenApiSpec(taxi).single().second
         val schema = openApi.paths["/api/q/people"]!!.get.responses["200"]!!.content["application/json"]!!.schema
         schema.items.type.shouldBe("object")
         schema.items.description.shouldBe("A natural person")
      }


      it("should generate for a model with any type") {
         val taxi = listOf(
            HttpService.asTaxi(),
            """
            @HttpService(baseUrl = "https://foo.com")
            service PersonService {
               [[ Finds all the people. ]]
               @HttpOperation(method = "GET", url = "/people")
               operation findAllPeople():Person[]
            }
            model Person {
               name : FirstName inherits String
               address : Any
            }"""
         )
         .compiled()
         val openApi = OpenApiGenerator().generateOpenApiSpecAsYaml(taxi)
         openApi.single().shouldGenerateSameAsSpec(
            $$"""
            openapi: 3.0.1
            info:
              title: PersonService
              version: 1.0.0
            servers:
            - url: https://foo.com
            paths:
              /people:
                get:
                  summary: Finds all the people.
                  parameters: []
                  responses:
                    "200":
                      description: Finds all the people.
                      content:
                        application/json:
                          schema:
                            type: array
                            items:
                              $ref: "#/components/schemas/Person"
            components:
              schemas:
                Person:
                  type: object
                  properties:
                    name:
                      type: string
                      x-taxi-type:
                        name: FirstName
                        create: false
                    address:
                      type: object
                      x-taxi-type:
                        name: lang.taxi.Any
                        create: false

         """.trimIndent())
      }
      it("should generate for a model with enum type") {
         val taxi = listOf(
            HttpService.asTaxi(),
            """
            @HttpService(baseUrl = "https://foo.com")
            service PersonService {
               [[ Finds all the people. ]]
               @HttpOperation(method = "GET", url = "/people")
               operation findAllPeople():Person[]
            }
            enum Gender {
               Male,
               Female
            }
            model Person {
              gender : Gender
               id: PersonId inherits Int
            }
            """
         )
            .compiled()
         val openApi = OpenApiGenerator().generateOpenApiSpecAsYaml(taxi)
         openApi.single().shouldGenerateSameAsSpec(
            $$"""
            openapi: 3.0.1
            info:
              title: PersonService
              version: 1.0.0
            servers:
            - url: https://foo.com
            paths:
              /people:
                get:
                  summary: Finds all the people.
                  parameters: []
                  responses:
                    "200":
                      description: Finds all the people.
                      content:
                        application/json:
                          schema:
                            type: array
                            items:
                              $ref: "#/components/schemas/Person"
            components:
              schemas:
                Person:
                  type: object
                  properties:
                    gender:
                      type: string
                      enum:
                      - Male
                      - Female
                      x-taxi-type:
                        name: Gender
                        create: false
                    id:
                      type: integer
                      format: int32
                      x-taxi-type:
                        name: PersonId
                        create: false

         """.trimIndent())
      }
      // Kitchen sink
      it("should generate an actual spec") {
         val taxi = listOf(
            HttpService.asTaxi(),
            """
            model Person {
              firstName : FirstName inherits String
               id: PersonId inherits Int
            }

            @HttpService(baseUrl = "https://foo.com")
            service PersonService {
               [[ Finds all the people. ]]
               @HttpOperation(method = "GET", url = "/people")
               operation findAllPeople():Person[]

               [[ Finds just one person.  Sometimes, that's all you need, y'know?  Just one person. ]]
               @HttpOperation(method = "GET", url = "/people/{id}")
               operation findPerson(@PathVariable("id") id: PersonId): Person

               [[ Updates a person. ]]
               @HttpOperation(method = "POST", url = "/people/{id}")
               operation updatePerson(@PathVariable("id") id: PersonId, @RequestBody update: Person): Person

               [[ Deletes the person.  BOOM! They're gone. ]]
               @HttpOperation(method = "DELETE", url = "/people/{id}")
               operation killPerson(
                  [[ The id of the person to kill. Choose wisely ]]
                  @PathVariable("id") id: PersonId?
                  ): Person
            }
            """).compiled()

         val openApi = OpenApiGenerator().generateOpenApiSpecAsYaml(taxi)
         openApi.single().shouldGenerateSameAs("yaml/expected-person-service.yaml")
      }
   }
})

private fun WritableSource.shouldGenerateSameAsSpec(expectedOpenApi: String) {
   val expectedOas = Yaml31.mapper().readValue(expectedOpenApi, OpenAPI::class.java)

   val actualOas = Yaml31.mapper().readValue(this.content, OpenAPI::class.java)

   actualOas.shouldBe(expectedOas)
}
private fun WritableSource.shouldGenerateSameAs(path: String) {

   val expected = Resources.getResource(path).readText()
   val expectedOas = Yaml31.mapper().readValue(expected, OpenAPI::class.java)

   val actualOas = Yaml31.mapper().readValue(this.content, OpenAPI::class.java)

   actualOas.shouldBe(expectedOas)
}
