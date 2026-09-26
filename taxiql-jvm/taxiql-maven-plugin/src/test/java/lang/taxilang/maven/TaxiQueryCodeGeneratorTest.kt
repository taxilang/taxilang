package lang.taxilang.maven

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import lang.taxi.Compiler
import lang.taxi.TaxiDocument
import lang.taxi.errors
import lang.taxi.generators.WritableSource
import lang.taxi.query.TaxiQlQuery
import org.antlr.v4.runtime.CharStreams

class TaxiQueryCodeGeneratorTest : StringSpec({

   // -------------------------------------------------------------------------
   // Helpers
   // -------------------------------------------------------------------------

   fun schema(src: String): TaxiDocument {
      val (messages, doc) = Compiler(listOf(CharStreams.fromString(src, "schema.taxi")))
         .compileWithMessages()
      check(messages.errors().isEmpty()) {
         "Schema compilation failed:\n${messages.errors().joinToString("\n") { it.detailMessage }}"
      }
      return doc
   }

   /** Finds the single source file whose filename matches [name], failing clearly if not found. */
   fun List<WritableSource>.withFileName(name: String): WritableSource =
      singleOrNull { it.path.endsWith(name) }
         ?: error("No generated file named '$name'. Files generated: ${map { it.path }}")

   val flightSchema = schema(
      """
      namespace com.example
      type Flight {
          flightNumber: String
          origin: String
          destination: String
      }
      """.trimIndent()
   )

   // -------------------------------------------------------------------------
   // Streaming queries
   // -------------------------------------------------------------------------

   "streaming query uses the element type, not the StreamType wrapper" {
      // Regression: stream { Flight } was generating StreamableTaxiQlQuery<Stream>
      // instead of StreamableTaxiQlQuery<Flight>
      val queries = flightSchema.compileQuery(
         """
         namespace com.example
         query FindLiveFlights {
            stream { Flight }
         }
      """
      )
      val sources = TaxiQueryCodeGenerator(flightSchema).generate(queries)

      val queryFile = sources.withFileName("FindLiveFlightsQuery.java")
      queryFile.content shouldContain "StreamableTaxiQlQuery<Flight>"
      queryFile.content shouldNotContain "StreamableTaxiQlQuery<Stream>"
   }

   "streaming query implements StreamableTaxiQlQuery but not UnaryTaxiQlQuery" {
      val sources = TaxiQueryCodeGenerator(flightSchema).generate(
         flightSchema.compileQuery(
            """
         namespace com.example
         query FindLiveFlights {
            stream { Flight }
         }
      """
         )
      )

      val queryFile = sources.withFileName("FindLiveFlightsQuery.java")
      queryFile.content shouldContain "implements StreamableTaxiQlQuery<Flight>"
      queryFile.content shouldContain "TypeReference<Flight> getStreamType()"
      queryFile.content shouldContain "return new TypeReference<Flight>() {}"
      queryFile.content shouldNotContain "UnaryTaxiQlQuery"
   }

   // -------------------------------------------------------------------------
   // Unary (single-result) queries
   // -------------------------------------------------------------------------

   "find single-result query implements UnaryTaxiQlQuery but not StreamableTaxiQlQuery" {
      val sources = TaxiQueryCodeGenerator(flightSchema).generate(
         flightSchema.compileQuery(
            """
         namespace com.example
         query FindFlight {
            find { Flight }
         }
      """
         )
      )

      val queryFile = sources.withFileName("FindFlightQuery.java")
      queryFile.content shouldContain "implements UnaryTaxiQlQuery<Flight>"
      queryFile.content shouldContain "TypeReference<Flight> getResponseType()"
      queryFile.content shouldContain "return new TypeReference<Flight>() {}"
      queryFile.content shouldNotContain "StreamableTaxiQlQuery"
   }

   // -------------------------------------------------------------------------
   // Array (find-all) queries
   // -------------------------------------------------------------------------

   "find array query implements both UnaryTaxiQlQuery<List<T>> and StreamableTaxiQlQuery<T>" {
      val sources = TaxiQueryCodeGenerator(flightSchema).generate(
         flightSchema.compileQuery(
            """
         namespace com.example
         query FindAllFlights {
            find { Flight[] }
         }
      """
         )
      )

      val queryFile = sources.withFileName("FindAllFlightsQuery.java")
      queryFile.content shouldContain "UnaryTaxiQlQuery<List<Flight>>"
      queryFile.content shouldContain "StreamableTaxiQlQuery<Flight>"
      // response type uses TypeReference<List<T>> — Jackson can deserialize this correctly
      queryFile.content shouldContain "TypeReference<List<Flight>> getResponseType()"
      queryFile.content shouldContain "return new TypeReference<List<Flight>>() {}"
      // stream type uses the element type
      queryFile.content shouldContain "TypeReference<Flight> getStreamType()"
      queryFile.content shouldContain "return new TypeReference<Flight>() {}"
   }

   "fields of anonymous result types are generated correctly" {
      val (schema, queries) = schema(
         """
         namespace com.acme
         model Flight {
            number : FlightNumber inherits String
            capacity : Capacity inherits Int
         }
      """.trimIndent()
      )
         .queryAndSchema(
            """
            namespace com.acme

            query FindFlight {
               find { Flight[] } as {
                     id : FlightNumber
                     seats : Capacity
               }[]
            }
         """.trimIndent()

         )
      val sources = TaxiQueryCodeGenerator(schema).generate(queries)
      sources.withFileName("FindFlightResult.java")
         .content
         .shouldContain("""public record FindFlightResult(
    @DataType(value = "com.acme.FlightNumber", imported = true) String id,
    @DataType(value = "com.acme.Capacity", imported = true) Integer seats) {
}""")
   }

   "fields of nested anonymous result types are generated correctly" {
      val (schema, queries) = schema(
         """
         namespace com.acme
         model Flight {
            number : FlightNumber inherits String
            capacity : Capacity inherits Int
         }
      """.trimIndent()
      )
         .queryAndSchema(
            """
            namespace com.acme

            query FindFlight {
               find { Flight[] } as {
                  identifiers: {
                     id : FlightNumber
                  }
                  capacity: {
                     seats : Capacity
                  }
               }[]
            }
         """.trimIndent()

         )
      val sources = TaxiQueryCodeGenerator(schema).generate(queries)
      sources
   }

   // -------------------------------------------------------------------------
   // Parameterized queries
   // -------------------------------------------------------------------------

   val parameterizedSchema = schema(
      """
      namespace com.example
      type FlightNumber inherits String
      type DepartDate inherits String
      type Flight {
          flightNumber: FlightNumber
      }
      """.trimIndent()
   )

   "parameterized unary query still implements plain UnaryTaxiQlQuery" {
      val (combinedSchema, queries) = parameterizedSchema.queryAndSchema(
         """
         namespace com.example
         query FindFlight(flightId: FlightNumber) {
            find { Flight }
         }
         """.trimIndent()
      )
      val sources = TaxiQueryCodeGenerator(combinedSchema).generate(queries)

      val queryFile = sources.withFileName("FindFlightQuery.java")
      queryFile.content shouldContain "implements UnaryTaxiQlQuery<Flight>"
   }

   "parameterized query has constructor with typed fields" {
      val (combinedSchema, queries) = parameterizedSchema.queryAndSchema(
         """
         namespace com.example
         query FindFlight(flightId: FlightNumber) {
            find { Flight }
         }
         """.trimIndent()
      )
      val sources = TaxiQueryCodeGenerator(combinedSchema).generate(queries)

      val queryFile = sources.withFileName("FindFlightQuery.java")
      queryFile.content shouldContain "String flightId"
      queryFile.content shouldContain "@DataType"
   }

   "parameterized query implements getArguments returning a map of inputs" {
      val (combinedSchema, queries) = parameterizedSchema.queryAndSchema(
         """
         namespace com.example
         query FindFlight(flightId: FlightNumber) {
            find { Flight }
         }
         """.trimIndent()
      )
      val sources = TaxiQueryCodeGenerator(combinedSchema).generate(queries)

      val queryFile = sources.withFileName("FindFlightQuery.java")
      queryFile.content shouldContain "getArguments()"
      queryFile.content shouldContain """args.put("flightId", flightId)"""
   }

   "multi-parameter query constructor includes all parameters" {
      val (combinedSchema, queries) = parameterizedSchema.queryAndSchema(
         """
         namespace com.example
         query FindFlight(flightId: FlightNumber, departDate: DepartDate) {
            find { Flight }
         }
         """.trimIndent()
      )
      val sources = TaxiQueryCodeGenerator(combinedSchema).generate(queries)

      val queryFile = sources.withFileName("FindFlightQuery.java")
      queryFile.content shouldContain "String flightId"
      queryFile.content shouldContain "String departDate"
      queryFile.content shouldContain """args.put("flightId", flightId)"""
      queryFile.content shouldContain """args.put("departDate", departDate)"""
   }

   "non-parameterized query implements getArguments returning empty map" {
      val sources = TaxiQueryCodeGenerator(flightSchema).generate(
         flightSchema.compileQuery(
            """
            namespace com.example
            query FindFlight {
               find { Flight }
            }
            """
         )
      )

      val queryFile = sources.withFileName("FindFlightQuery.java")
      queryFile.content shouldContain "Map.of()"
      queryFile.content shouldNotContain "args.put"
   }

   "parameterized query does not generate a separate Input class" {
      val (combinedSchema, queries) = parameterizedSchema.queryAndSchema(
         """
         namespace com.example
         query FindFlight(flightId: FlightNumber) {
            find { Flight }
         }
         """.trimIndent()
      )
      val sources = TaxiQueryCodeGenerator(combinedSchema).generate(queries)

      sources.none { it.path.endsWith("FindFlightInput.java") } shouldBe true
   }

   // -------------------------------------------------------------------------
   // Naming and packaging
   // -------------------------------------------------------------------------

   "generated class name is <QueryName>Query in the query's namespace package" {
      val sources = TaxiQueryCodeGenerator(flightSchema).generate(
         flightSchema.compileQuery(
            """
         namespace com.example.aviation
         query SearchFlights {
            find { Flight }
         }
      """
         )
      )

      val queryFile = sources.withFileName("SearchFlightsQuery.java")
      queryFile.content shouldContain "package com.example.aviation"
      queryFile.content shouldContain "class SearchFlightsQuery"
   }

   "getTaxiQl() uses a Java text block containing the query source" {
      val sources = TaxiQueryCodeGenerator(flightSchema).generate(
         flightSchema.compileQuery(
            """
         namespace com.example
         query FindFlight {
            find { Flight }
         }
      """
         )
      )

      val queryFile = sources.withFileName("FindFlightQuery.java")
      // Must use a text block (triple-quote), not string concatenation
      queryFile.content shouldContain "getTaxiQl()"
      queryFile.content shouldContain "\"\"\""
      queryFile.content shouldContain "FindFlight"
      queryFile.content shouldNotContain "+ \""
   }

   // -------------------------------------------------------------------------
   // Type graph generation
   // -------------------------------------------------------------------------

   "model class is generated for the query result type" {
      val sources = TaxiQueryCodeGenerator(flightSchema).generate(
         flightSchema.compileQuery(
            """
         namespace com.example
         query FindFlight {
            find { Flight }
         }
      """
         )
      )

      sources.any { it.path.endsWith("Flight.java") } shouldBe true
   }

   "multiple queries produce one query class each" {
      val sources = TaxiQueryCodeGenerator(flightSchema).generate(
         flightSchema.compileQuery(
            """
         namespace com.example
         query FindFlight {
            find { Flight }
         }
         query FindAllFlights {
            find { Flight[] }
         }
         query StreamFlights {
            stream { Flight }
         }
      """
         )
      )

      sources.count { it.path.toString().endsWith("Query.java") } shouldBe 3
      sources.any { it.path.toString().endsWith("FindFlightQuery.java") } shouldBe true
      sources.any { it.path.toString().endsWith("FindAllFlightsQuery.java") } shouldBe true
      sources.any { it.path.toString().endsWith("StreamFlightsQuery.java") } shouldBe true
   }

   "a query for a concept returns a map, as a concept has no class of its own" {
      val personSchema = schema(
         """
         namespace com.example
         type FirstName inherits String
         concept Person { FirstName }
         model Human satisfies Person {
            name : FirstName
         }
         """.trimIndent()
      )
      val sources = TaxiQueryCodeGenerator(personSchema).generate(
         personSchema.compileQuery(
            """
         namespace com.example
         query FindPeople {
            find { Person[] }
         }
      """
         )
      )

      val queryFile = sources.withFileName("FindPeopleQuery.java")
      queryFile.content shouldContain "UnaryTaxiQlQuery<List<Map<String, Object>>>"
      queryFile.content shouldContain "StreamableTaxiQlQuery<Map<String, Object>>"
      sources.none { it.path.endsWith("Person.java") } shouldBe true
   }

})

private fun TaxiDocument.compileQuery(string: String): List<TaxiQlQuery> {
   return Compiler(listOf(CharStreams.fromString(string, "test-query.taxi")), importSources = listOf(this))
      .queries().filter { query -> query.compilationUnits.any { it.source.sourceName == "test-query.taxi" } }
}

private fun TaxiDocument.queryAndSchema(string: String): Pair<TaxiDocument, List<TaxiQlQuery>> {
   val schema = Compiler(listOf(CharStreams.fromString(string, "test-query.taxi")), importSources = listOf(this))
      .compile()
   val queries = schema
      .queries.filter { query -> query.compilationUnits.any { it.source.sourceName == "test-query.taxi" } }
   return schema to queries
}
