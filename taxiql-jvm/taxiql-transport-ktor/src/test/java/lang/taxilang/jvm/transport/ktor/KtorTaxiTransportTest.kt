package lang.taxilang.jvm.transport.ktor

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.ktor.client.*
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import com.fasterxml.jackson.core.type.TypeReference
import lang.taxilang.jvm.core.StreamableTaxiQlQuery
import lang.taxilang.jvm.core.UnaryTaxiQlQuery
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private data class Person(val name: String, val age: Int)

private fun unaryQuery(taxiQl: String = "find { Person[] }") = object : UnaryTaxiQlQuery<Person> {
   override val taxiQl = taxiQl
   override val responseType = object : TypeReference<Person>() {}
}

private fun streamQuery(taxiQl: String = "stream { Person[] }") = object : StreamableTaxiQlQuery<Person> {
   override val taxiQl = taxiQl
   override val streamType = object : TypeReference<Person>() {}
}

private fun mockClient(handler: MockRequestHandler): HttpClient =
   HttpClient(MockEngine { handler(it) })

class KtorTaxiTransportTest : StringSpec({

   "execute POSTs taxiQl to /api/taxiql" {
      var capturedBody: String? = null
      var capturedPath: String? = null

      val client = mockClient { request ->
         capturedPath = request.url.fullPath
         capturedBody = request.body.toByteArray().decodeToString()
         respond(
            content = """{"name":"Alice","age":30}""",
            status = HttpStatusCode.OK,
            headers = headersOf(HttpHeaders.ContentType, "application/json"),
         )
      }

      KtorTaxiTransport("http://localhost", httpClient = client).use { transport ->
         transport.execute(unaryQuery("find { Person[] }"))
      }

      capturedPath shouldBe "/api/taxiql"
      capturedBody shouldBe "find { Person[] }"
   }

   "execute deserializes JSON response to the expected type" {
      val client = mockClient {
         respond(
            content = """{"name":"Bob","age":42}""",
            status = HttpStatusCode.OK,
            headers = headersOf(HttpHeaders.ContentType, "application/json"),
         )
      }

      val result = KtorTaxiTransport("http://localhost", httpClient = client).use { transport ->
         transport.execute(unaryQuery())
      }

      result.name shouldBe "Bob"
      result.age shouldBe 42
   }

   "execute sends auth headers provided by authHeaderProvider" {
      var capturedAuth: String? = null

      val client = mockClient { request ->
         capturedAuth = request.headers[HttpHeaders.Authorization]
         respond(
            content = """{"name":"Alice","age":30}""",
            status = HttpStatusCode.OK,
            headers = headersOf(HttpHeaders.ContentType, "application/json"),
         )
      }

      KtorTaxiTransport(
         baseUrl = "http://localhost",
         authHeaderProvider = { mapOf("Authorization" to "Bearer secret-token") },
         httpClient = client,
      ).use { transport ->
         transport.execute(unaryQuery())
      }

      capturedAuth shouldBe "Bearer secret-token"
   }

   "stream POSTs taxiQl to /api/taxiql with SSE accept header" {
      var capturedPath: String? = null
      var capturedBody: String? = null
      var capturedAccept: String? = null

      val sseBody = "data: {\"name\":\"Alice\",\"age\":30}\n\n"

      val client = mockClient { request ->
         capturedPath = request.url.fullPath
         capturedBody = request.body.toByteArray().decodeToString()
         capturedAccept = request.headers[HttpHeaders.Accept]
         respond(
            content = sseBody,
            status = HttpStatusCode.OK,
            headers = headersOf(HttpHeaders.ContentType, "text/event-stream;charset=UTF-8"),
         )
      }

      val latch = CountDownLatch(1)
      KtorTaxiTransport("http://localhost", httpClient = client).use { transport ->
         transport.stream(streamQuery("stream { Person[] }")).subscribe(object : Subscriber<Person> {
            override fun onSubscribe(s: Subscription) = s.request(Long.MAX_VALUE)
            override fun onNext(item: Person) {}
            override fun onError(t: Throwable) = latch.countDown()
            override fun onComplete() = latch.countDown()
         })
         latch.await(5, TimeUnit.SECONDS)
      }

      capturedPath shouldBe "/api/taxiql"
      capturedBody shouldBe "stream { Person[] }"
      capturedAccept shouldBe "text/event-stream"
   }

   "stream deserializes each SSE data event to the expected type" {
      val sseBody = """
         data: {"name":"Alice","age":30}

         data: {"name":"Bob","age":25}

      """.trimIndent()

      val client = mockClient {
         respond(
            content = sseBody,
            status = HttpStatusCode.OK,
            headers = headersOf(HttpHeaders.ContentType, "text/event-stream;charset=UTF-8"),
         )
      }

      val results = mutableListOf<Person>()
      val latch = CountDownLatch(1)

      KtorTaxiTransport("http://localhost", httpClient = client).use { transport ->
         transport.stream(streamQuery()).subscribe(object : Subscriber<Person> {
            override fun onSubscribe(s: Subscription) = s.request(Long.MAX_VALUE)
            override fun onNext(item: Person) = results.add(item).let {}
            override fun onError(t: Throwable) = latch.countDown()
            override fun onComplete() = latch.countDown()
         })
         latch.await(5, TimeUnit.SECONDS)
      }

      results shouldHaveSize 2
      results[0].name shouldBe "Alice"
      results[0].age shouldBe 30
      results[1].name shouldBe "Bob"
      results[1].age shouldBe 25
   }

   "flow deserializes each SSE data event to the expected type" {
      val sseBody = """
         data: {"name":"Alice","age":30}

         data: {"name":"Bob","age":25}

      """.trimIndent()

      val client = mockClient {
         respond(
            content = sseBody,
            status = HttpStatusCode.OK,
            headers = headersOf(HttpHeaders.ContentType, "text/event-stream;charset=UTF-8"),
         )
      }

      val results = KtorTaxiTransport("http://localhost", httpClient = client).use { transport ->
         runBlocking { transport.flow(streamQuery()).toList() }
      }

      results shouldHaveSize 2
      results[0].name shouldBe "Alice"
      results[0].age shouldBe 30
      results[1].name shouldBe "Bob"
      results[1].age shouldBe 25
   }

   "flow sends auth headers" {
      var capturedAuth: String? = null

      val client = mockClient { request ->
         capturedAuth = request.headers[HttpHeaders.Authorization]
         respond(
            content = "data: {\"name\":\"Alice\",\"age\":30}\n\n",
            status = HttpStatusCode.OK,
            headers = headersOf(HttpHeaders.ContentType, "text/event-stream;charset=UTF-8"),
         )
      }

      KtorTaxiTransport(
         baseUrl = "http://localhost",
         authHeaderProvider = { mapOf("Authorization" to "Bearer flow-token") },
         httpClient = client,
      ).use { transport ->
         runBlocking { transport.flow(streamQuery()).toList() }
      }

      capturedAuth shouldBe "Bearer flow-token"
   }

   "stream sends auth headers" {
      var capturedAuth: String? = null

      val client = mockClient { request ->
         capturedAuth = request.headers[HttpHeaders.Authorization]
         respond(
            content = "data: {\"name\":\"Alice\",\"age\":30}\n\n",
            status = HttpStatusCode.OK,
            headers = headersOf(HttpHeaders.ContentType, "text/event-stream;charset=UTF-8"),
         )
      }

      val latch = CountDownLatch(1)
      KtorTaxiTransport(
         baseUrl = "http://localhost",
         authHeaderProvider = { mapOf("Authorization" to "Bearer stream-token") },
         httpClient = client,
      ).use { transport ->
         transport.stream(streamQuery()).subscribe(object : Subscriber<Person> {
            override fun onSubscribe(s: Subscription) = s.request(Long.MAX_VALUE)
            override fun onNext(item: Person) {}
            override fun onError(t: Throwable) = latch.countDown()
            override fun onComplete() = latch.countDown()
         })
         latch.await(5, TimeUnit.SECONDS)
      }

      capturedAuth shouldBe "Bearer stream-token"
   }
})
