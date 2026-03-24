package lang.taxilang.maven

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.google.common.io.Resources
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldHaveSize
import java.net.URI
import java.nio.file.Path
import kotlin.io.path.toPath

class TaxiMavenProjectBuilderTest : DescribeSpec({

   describe("Maven Taxi project builder") {
      it("finds and returns the queries") {
         val builder = taxiMavenProjectBuilder()
         val (schema, queries) = builder.loadSchemaAndQueriesInSourceRoot("basic-query/taxi.conf".asResourcePath())
         queries.shouldHaveSize(3)
      }


      it("returns a builder having loaded remote sources") {
         val remoteSource = listOf(VersionedSource(
            "flights.taxi",
            """
type FlightNumber inherits String
type Origin inherits AirportCode
type Destination inherits AirportCode


type AirportCode inherits String

model Flight {
   number : FlightNumber
   origin: Origin
   destination : Destination
}
            """.trimIndent(),
            packageIdentifier = null,
            "taxi",
            "flights.taxi"
         ))
         val remoteSourceJson = jacksonObjectMapper().writeValueAsString(remoteSource)
         val builder = taxiMavenProjectBuilder(loader = loaderRespondingWith(remoteSourceJson))
         val (schema, queries) = builder.loadSchemaAndQueriesInSourceRoot(
            "queries-with-remote-sources/taxi.conf".asResourcePath(),
            remoteUrl = URI.create("http://localhost:9022")  // any non-null value to trigger load
         )
         queries.shouldHaveSize(3)

      }
   }
})

fun String.asResourcePath(): Path {
   return Resources.getResource(this)
      .toURI().toPath()
}

fun taxiMavenProjectBuilder(loader: OrbitalSchemaLoader = OrbitalSchemaLoader()): TaxiMavenProjectBuilder {
   return TaxiMavenProjectBuilder(loader)
}

