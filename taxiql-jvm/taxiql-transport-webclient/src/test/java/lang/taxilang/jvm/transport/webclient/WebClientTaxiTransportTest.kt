package lang.taxilang.jvm.transport.webclient

import com.sun.net.httpserver.HttpServer
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import com.fasterxml.jackson.core.type.TypeReference
import lang.taxilang.jvm.core.QueryFailureException
import lang.taxilang.jvm.core.StreamableTaxiQlQuery
import lang.taxilang.jvm.core.UnaryTaxiQlQuery
import org.springframework.web.reactive.function.client.WebClient
import reactor.test.StepVerifier
import java.net.InetSocketAddress

private data class Person(val name: String, val age: Int)

private fun unaryQuery(taxiQl: String = "find { Person[] }") = object : UnaryTaxiQlQuery<Person> {
   override val taxiQl = taxiQl
   override val arguments: Map<String, Any?> = emptyMap()
   override val responseType = object : TypeReference<Person>() {}
}

private fun streamQuery(taxiQl: String = "stream { Person[] }") = object : StreamableTaxiQlQuery<Person> {
   override val taxiQl = taxiQl
   override val arguments: Map<String, Any?> = emptyMap()
   override val streamType = object : TypeReference<Person>() {}
}

/** Minimal embedded HTTP server that captures the incoming request and returns a fixed response. */
private class TestServer(responseBody: String, contentType: String) : AutoCloseable {
   var capturedPath: String? = null
   var capturedRequestBody: String? = null
   var capturedAccept: String? = null
   var capturedAuthorization: String? = null

   private val server = HttpServer.create(InetSocketAddress(0), 0).also { srv ->
      srv.createContext("/") { exchange ->
         capturedPath = exchange.requestURI.path
         capturedRequestBody = exchange.requestBody.readBytes().decodeToString()
         capturedAccept = exchange.requestHeaders.getFirst("Accept")
         capturedAuthorization = exchange.requestHeaders.getFirst("Authorization")

         val bytes = responseBody.toByteArray()
         exchange.responseHeaders.set("Content-Type", contentType)
         exchange.sendResponseHeaders(200, bytes.size.toLong())
         exchange.responseBody.use { it.write(bytes) }
      }
      srv.start()
   }

   val baseUrl: String get() = "http://localhost:${server.address.port}"

   fun transportWith(authHeaderProvider: () -> Map<String, String> = { emptyMap() }) =
      WebClientTaxiTransport(
         webClient = WebClient.builder().baseUrl(baseUrl).build(),
         authHeaderProvider = authHeaderProvider,
      )

   override fun close() = server.stop(0)
}

class WebClientTaxiTransportTest : StringSpec({

   // --- execute ---

   "execute POSTs QueryMessage JSON to /api/taxiql" {
      TestServer("""{"name":"Alice","age":30}""", "application/json").use { server ->
         server.transportWith().execute(unaryQuery("find { Person[] }")).get()

         server.capturedPath shouldBe "/api/taxiql"
         server.capturedRequestBody shouldContain """"taxiQl":"find { Person[] }""""
      }
   }

   "execute deserializes JSON response to the expected type" {
      TestServer("""{"name":"Bob","age":42}""", "application/json").use { server ->
         val result = server.transportWith().execute(unaryQuery()).get()

         result.name shouldBe "Bob"
         result.age shouldBe 42
      }
   }

   "execute sends auth headers" {
      TestServer("""{"name":"Alice","age":30}""", "application/json").use { server ->
         server.transportWith { mapOf("Authorization" to "Bearer secret-token") }
            .execute(unaryQuery()).get()

         server.capturedAuthorization shouldBe "Bearer secret-token"
      }
   }

   // --- mono ---

   "mono returns deferred single result" {
      TestServer("""{"name":"Carol","age":25}""", "application/json").use { server ->
         StepVerifier.create(server.transportWith().mono(unaryQuery()))
            .expectNextMatches { it.name == "Carol" && it.age == 25 }
            .verifyComplete()
      }
   }

   "mono sends auth headers" {
      TestServer("""{"name":"Alice","age":30}""", "application/json").use { server ->
         StepVerifier.create(
            server.transportWith { mapOf("Authorization" to "Bearer mono-token") }
               .mono(unaryQuery())
         ).expectNextCount(1).verifyComplete()

         server.capturedAuthorization shouldBe "Bearer mono-token"
      }
   }

   // --- stream ---

   "stream POSTs QueryMessage JSON to /api/taxiql with SSE accept header" {
      val sseBody = "data:{\"name\":\"Alice\",\"age\":30}\n\n"
      TestServer(sseBody, "text/event-stream").use { server ->
         StepVerifier.create(server.transportWith().stream(streamQuery("stream { Person[] }")))
            .expectNextCount(1)
            .verifyComplete()

         server.capturedPath shouldBe "/api/taxiql"
         server.capturedRequestBody shouldContain """"taxiQl":"stream { Person[] }""""
         server.capturedAccept shouldBe "text/event-stream"
      }
   }

   "stream deserializes each SSE data event to the expected type" {
      val sseBody = "data:{\"name\":\"Alice\",\"age\":30}\n\ndata:{\"name\":\"Bob\",\"age\":25}\n\n"
      TestServer(sseBody, "text/event-stream").use { server ->
         StepVerifier.create(server.transportWith().stream(streamQuery()))
            .expectNextMatches { it.name == "Alice" && it.age == 30 }
            .expectNextMatches { it.name == "Bob" && it.age == 25 }
            .verifyComplete()
      }
   }

   "stream sends auth headers" {
      val sseBody = "data:{\"name\":\"Alice\",\"age\":30}\n\n"
      TestServer(sseBody, "text/event-stream").use { server ->
         StepVerifier.create(
            server.transportWith { mapOf("Authorization" to "Bearer stream-token") }
               .stream(streamQuery())
         ).expectNextCount(1).verifyComplete()

         server.capturedAuthorization shouldBe "Bearer stream-token"
      }
   }

   "stream signals QueryFailureException when SSE contains an error event" {
      val sseBody = "event:error\ndata:{\"message\":\"No data sources found\"}\n\n"
      TestServer(sseBody, "text/event-stream").use { server ->
         StepVerifier.create(server.transportWith().stream(streamQuery()))
            .expectErrorSatisfies { error ->
               error.shouldBeInstanceOf<QueryFailureException>()
                  .failure.message shouldBe "No data sources found"
            }
            .verify()
      }
   }

   "stream emits results before an error event then signals the error" {
      val sseBody = "data:{\"name\":\"Alice\",\"age\":30}\n\nevent:error\ndata:{\"message\":\"Partial failure\"}\n\n"
      TestServer(sseBody, "text/event-stream").use { server ->
         StepVerifier.create(server.transportWith().stream(streamQuery()))
            .expectNextMatches { it.name == "Alice" && it.age == 30 }
            .expectErrorSatisfies { error ->
               error.shouldBeInstanceOf<QueryFailureException>()
                  .failure.message shouldBe "Partial failure"
            }
            .verify()
      }
   }
})
