package lang.taxilang.maven

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.*
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.runBlocking
import org.apache.maven.plugin.MojoExecutionException
import org.apache.maven.plugin.logging.Log
import java.net.URI

/**
 * Example response captured from a real Orbital server — used verbatim in tests
 * so that the deserialization is validated against actual server output.
 */
private val EXAMPLE_RESPONSE = """
[
  {
    "name": "flights.taxi",
    "version": "0.1.0",
    "content": "type FlightNumber inherits String\ntype Origin inherits AirportCode\ntype Destination inherits AirportCode\n\n\ntype AirportCode inherits String\n\nmodel Flight {\n   number : FlightNumber\n   origin: Origin\n   destination : Destination\n}\n",
    "packageIdentifier": {
      "organisation": "com.acme",
      "name": "flights-sdk-example",
      "version": "0.1.0",
      "unversionedId": "com.acme/flights-sdk-example",
      "id": "com.acme/flights-sdk-example/0.1.0",
      "uriSafeId": "com.acme:flights-sdk-example:0.1.0"
    },
    "language": "taxi",
    "path": "/home/martypitt/dev/orbital-demos/java-sdk-example/taxi-project/src/flights.taxi",
    "packageQualifiedName": "[com.acme/flights-sdk-example/0.1.0]/flights.taxi",
    "id": "flights.taxi:0.1.0",
    "contentHash": "445e9b",
    "fullHash": "a26f693fa3766fd80f1443f26d6dc40a5ef000a06dd9489e117c7796a41b6016"
  }
]
""".trimIndent()

/** No-op logger for tests. */
private val noopLog = object : Log {
   override fun isDebugEnabled() = false
   override fun debug(content: CharSequence?) = Unit
   override fun debug(content: CharSequence?, error: Throwable?) = Unit
   override fun debug(error: Throwable?) = Unit
   override fun isInfoEnabled() = false
   override fun info(content: CharSequence?) = Unit
   override fun info(content: CharSequence?, error: Throwable?) = Unit
   override fun info(error: Throwable?) = Unit
   override fun isWarnEnabled() = false
   override fun warn(content: CharSequence?) = Unit
   override fun warn(content: CharSequence?, error: Throwable?) = Unit
   override fun warn(error: Throwable?) = Unit
   override fun isErrorEnabled() = false
   override fun error(content: CharSequence?) = Unit
   override fun error(content: CharSequence?, error: Throwable?) = Unit
   override fun error(error: Throwable?) = Unit
}

/**
 * Returns an [OrbitalSchemaLoader] whose HTTP calls are handled by [handler] instead
 * of making real network requests.
 */
fun loaderWithMockEngine(handler: MockRequestHandler): OrbitalSchemaLoader {
   val mockClient = HttpClient(MockEngine) { engine { addHandler(handler) } }
   return OrbitalSchemaLoader(noopLog, httpClient = mockClient)
}
fun loaderRespondingWith(responseJson: String): OrbitalSchemaLoader {
   return loaderWithMockEngine { request ->
      respond(
         content = responseJson,
         status = HttpStatusCode.OK,
         headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
      )
   }

}

class OrbitalSchemaLoaderTest : StringSpec({

   "parses a valid response into VersionedSource list" {
      val loader = loaderRespondingWith(EXAMPLE_RESPONSE)

      val sources = loader.load(java.net.URI("http://localhost:9022"))

      sources.size shouldBe 1
      with(sources[0]) {
         name shouldBe "flights.taxi"
         language shouldBe "taxi"
         packageQualifiedName shouldBe "[com.acme/flights-sdk-example/0.1.0]/flights.taxi"
         content shouldContain "model Flight"
         packageIdentifier?.organisation shouldBe "com.acme"
         packageIdentifier?.name shouldBe "flights-sdk-example"
         packageIdentifier?.version shouldBe "0.1.0"
      }
   }

   "ignores unknown fields in the response" {
      val loader = loaderRespondingWith("""[{"name":"x.taxi","content":"","packageIdentifier":null,
               "language":"taxi","packageQualifiedName":"x.taxi","unknownFutureField":"ignored"}]"""
         )

      val sources = loader.load(java.net.URI("http://localhost:9022"))
      sources.size shouldBe 1
      sources[0].name shouldBe "x.taxi"
   }

   "throws MojoExecutionException on non-2xx response" {
      val loader = loaderWithMockEngine { _ ->
         respond(content = "Unauthorized", status = HttpStatusCode.Unauthorized)
      }

      val ex = shouldThrow<MojoExecutionException> {
         loader.load(java.net.URI("http://localhost:9022"))
      }
      ex.message shouldContain "401"
   }

   "throws MojoExecutionException on malformed JSON" {
      val loader = loaderWithMockEngine { _ ->
         respond(content = "not json at all", status = HttpStatusCode.OK)
      }

      shouldThrow<MojoExecutionException> {
         loader.load(java.net.URI("http://localhost:9022"))
      }
   }

//   "can load from real server" {
//      OrbitalSchemaLoader()
//         .load(URI.create("http://localhost:9022"))
//   }

   "sends the auth header when configured" {
      var capturedAuthHeader: String? = null

      val loader = loaderWithMockEngine { request ->
         capturedAuthHeader = request.headers["Authorization"]
         respond(
            content = "[]",
            status = HttpStatusCode.OK,
            headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
         )
      }

      loader.load(
         baseUrl = java.net.URI("http://localhost:9022"),
         authHeaderName = "Authorization",
         authHeaderValue = "Bearer my-token",
      )

      capturedAuthHeader shouldBe "Bearer my-token"
   }

   "requests the correct endpoint path" {
      var capturedPath: String? = null

      val loader = loaderWithMockEngine { request ->
         capturedPath = request.url.encodedPath
         respond(
            content = "[]",
            status = HttpStatusCode.OK,
            headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
         )
      }

      loader.load(java.net.URI("http://localhost:9022"))

      capturedPath shouldBe "/api/schemas"
   }
})
