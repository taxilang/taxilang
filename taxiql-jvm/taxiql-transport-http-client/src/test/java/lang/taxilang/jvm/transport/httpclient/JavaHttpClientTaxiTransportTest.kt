package lang.taxilang.jvm.transport.httpclient

import com.sun.net.httpserver.HttpServer
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import com.fasterxml.jackson.core.type.TypeReference
import lang.taxilang.jvm.core.QueryFailureException
import lang.taxilang.jvm.core.StreamableTaxiQlQuery
import lang.taxilang.jvm.core.UnaryTaxiQlQuery
import java.net.InetSocketAddress
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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
   @Volatile var requestCount = 0

   private val server = HttpServer.create(InetSocketAddress(0), 0).also { srv ->
      srv.createContext("/") { exchange ->
         requestCount++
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

   override fun close() = server.stop(0)
}

class JavaHttpClientTaxiTransportTest : StringSpec({

   "execute POSTs QueryMessage JSON to /api/taxiql" {
      TestServer("""{"name":"Alice","age":30}""", "application/json").use { server ->
         JavaHttpClientTaxiTransport(server.baseUrl).execute(unaryQuery("find { Person[] }")).get()

         server.capturedPath shouldBe "/api/taxiql"
         server.capturedRequestBody shouldContain """"taxiQl":"find { Person[] }""""
      }
   }

   "execute deserializes JSON response to the expected type" {
      TestServer("""{"name":"Bob","age":42}""", "application/json").use { server ->
         val result = JavaHttpClientTaxiTransport(server.baseUrl).execute(unaryQuery()).get()

         result.name shouldBe "Bob"
         result.age shouldBe 42
      }
   }

   "execute sends auth headers" {
      TestServer("""{"name":"Alice","age":30}""", "application/json").use { server ->
         JavaHttpClientTaxiTransport(
            baseUrl = server.baseUrl,
            authHeaderProvider = { mapOf("Authorization" to "Bearer secret-token") },
         ).execute(unaryQuery()).get()

         server.capturedAuthorization shouldBe "Bearer secret-token"
      }
   }

   "stream POSTs QueryMessage JSON to /api/taxiql with SSE accept header" {
      val sseBody = "data: {\"name\":\"Alice\",\"age\":30}\n\n"
      TestServer(sseBody, "text/event-stream").use { server ->
         val latch = CountDownLatch(1)
         JavaHttpClientTaxiTransport(server.baseUrl)
            .stream(streamQuery("stream { Person[] }"))
            .subscribe(discardingSubscriber(latch))
         latch.await(5, TimeUnit.SECONDS)

         server.capturedPath shouldBe "/api/taxiql"
         server.capturedRequestBody shouldContain """"taxiQl":"stream { Person[] }""""
         server.capturedAccept shouldBe "text/event-stream"
      }
   }

   "stream deserializes each SSE data event to the expected type" {
      val sseBody = "data: {\"name\":\"Alice\",\"age\":30}\n\ndata: {\"name\":\"Bob\",\"age\":25}\n\n"
      TestServer(sseBody, "text/event-stream").use { server ->
         val results = mutableListOf<Person>()
         val latch = CountDownLatch(1)

         JavaHttpClientTaxiTransport(server.baseUrl)
            .stream(streamQuery())
            .subscribe(collectingSubscriber(results, latch))
         latch.await(5, TimeUnit.SECONDS)

         results shouldHaveSize 2
         results[0].name shouldBe "Alice"
         results[0].age shouldBe 30
         results[1].name shouldBe "Bob"
         results[1].age shouldBe 25
      }
   }

   "stream sends auth headers" {
      val sseBody = "data: {\"name\":\"Alice\",\"age\":30}\n\n"
      TestServer(sseBody, "text/event-stream").use { server ->
         val latch = CountDownLatch(1)
         JavaHttpClientTaxiTransport(
            baseUrl = server.baseUrl,
            authHeaderProvider = { mapOf("Authorization" to "Bearer stream-token") },
         ).stream(streamQuery()).subscribe(discardingSubscriber(latch))
         latch.await(5, TimeUnit.SECONDS)

         server.capturedAuthorization shouldBe "Bearer stream-token"
      }
   }

   "stream signals QueryFailureException when SSE contains an error event" {
      val sseBody = "event:error\ndata:{\"message\":\"No data sources found\"}\n\n"
      TestServer(sseBody, "text/event-stream").use { server ->
         var caughtError: Throwable? = null
         val latch = CountDownLatch(1)

         JavaHttpClientTaxiTransport(server.baseUrl)
            .stream(streamQuery())
            .subscribe(errorCapturingSubscriber({ caughtError = it }, latch))
         latch.await(5, TimeUnit.SECONDS)

         caughtError.shouldBeInstanceOf<QueryFailureException>()
            .failure.message shouldBe "No data sources found"
      }
   }

   "stream emits results before an error event then signals the error" {
      val sseBody = "data: {\"name\":\"Alice\",\"age\":30}\n\nevent:error\ndata:{\"message\":\"Partial failure\"}\n\n"
      TestServer(sseBody, "text/event-stream").use { server ->
         val results = mutableListOf<Person>()
         var caughtError: Throwable? = null
         val latch = CountDownLatch(1)

         JavaHttpClientTaxiTransport(server.baseUrl)
            .stream(streamQuery())
            .subscribe(collectingAndErrorSubscriber(results, { caughtError = it }, latch))
         latch.await(5, TimeUnit.SECONDS)

         results shouldHaveSize 1
         results[0].name shouldBe "Alice"
         caughtError.shouldBeInstanceOf<QueryFailureException>()
            .failure.message shouldBe "Partial failure"
      }
   }

   "stream sends the request only when subscribed, and keeps results that arrive before then" {
      val sseBody = "data: {\"name\":\"Alice\",\"age\":30}\n\nevent:error\ndata:{\"message\":\"Partial failure\"}\n\n"
      TestServer(sseBody, "text/event-stream").use { server ->
         val publisher = JavaHttpClientTaxiTransport(server.baseUrl).stream(streamQuery())
         Thread.sleep(200)
         server.requestCount shouldBe 0

         val results = mutableListOf<Person>()
         var caughtError: Throwable? = null
         val latch = CountDownLatch(1)
         publisher.subscribe(collectingAndErrorSubscriber(results, { caughtError = it }, latch))
         latch.await(5, TimeUnit.SECONDS)

         server.requestCount shouldBe 1
         results.map { it.name } shouldBe listOf("Alice")
         caughtError.shouldBeInstanceOf<QueryFailureException>()
      }
   }
})

private fun <T> discardingSubscriber(latch: CountDownLatch) = object : Subscriber<T> {
   override fun onSubscribe(s: Subscription) = s.request(Long.MAX_VALUE)
   override fun onNext(item: T) {}
   override fun onError(t: Throwable) = latch.countDown()
   override fun onComplete() = latch.countDown()
}

private fun <T> collectingSubscriber(target: MutableList<T>, latch: CountDownLatch) = object : Subscriber<T> {
   override fun onSubscribe(s: Subscription) = s.request(Long.MAX_VALUE)
   override fun onNext(item: T) = target.add(item).let {}
   override fun onError(t: Throwable) = latch.countDown()
   override fun onComplete() = latch.countDown()
}

private fun <T> errorCapturingSubscriber(onError: (Throwable) -> Unit, latch: CountDownLatch) = object : Subscriber<T> {
   override fun onSubscribe(s: Subscription) = s.request(Long.MAX_VALUE)
   override fun onNext(item: T) {}
   override fun onError(t: Throwable) { onError(t); latch.countDown() }
   override fun onComplete() = latch.countDown()
}

private fun <T> collectingAndErrorSubscriber(
   target: MutableList<T>,
   onError: (Throwable) -> Unit,
   latch: CountDownLatch,
) = object : Subscriber<T> {
   override fun onSubscribe(s: Subscription) = s.request(Long.MAX_VALUE)
   override fun onNext(item: T) = target.add(item).let {}
   override fun onError(t: Throwable) { onError(t); latch.countDown() }
   override fun onComplete() = latch.countDown()
}
