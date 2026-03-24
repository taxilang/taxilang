package lang.taxilang.jvm.transport.ktor

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import io.ktor.client.*
import io.ktor.client.engine.cio.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.utils.io.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import lang.taxilang.jvm.core.QueryMessage
import lang.taxilang.jvm.core.StreamableTaxiQlQuery
import lang.taxilang.jvm.core.TaxiTransport
import lang.taxilang.jvm.core.UnaryTaxiQlQuery
import lang.taxilang.jvm.core.SseParser
import lang.taxilang.jvm.core.responseOrError
import org.reactivestreams.FlowAdapters
import org.reactivestreams.Publisher
import java.util.concurrent.CompletableFuture
import java.util.concurrent.SubmissionPublisher

/**
 * A [TaxiTransport] implementation backed by a Ktor HTTP client.
 *
 * @param baseUrl Base URL of the TaxiQL server (e.g. `https://my-server.example.com`)
 * @param authHeaderProvider Called before each request to supply auth headers
 *        (e.g. `{ mapOf("Authorization" to "Bearer $token") }`). Defaults to no headers.
 * @param objectMapper Jackson mapper used for JSON deserialization. Defaults to a
 *        Kotlin-aware mapper.
 * @param httpClient Optional pre-configured [HttpClient]. When supplied the caller is
 *        responsible for closing it. When omitted a CIO-backed client is created and
 *        closed together with this instance.
 */
class KtorTaxiTransport(
   private val baseUrl: String,
   private val authHeaderProvider: () -> Map<String, String> = { emptyMap() },
   private val objectMapper: ObjectMapper = jacksonObjectMapper(),
   httpClient: HttpClient? = null,
) : TaxiTransport, AutoCloseable {

   private val ownsClient = httpClient == null
   private val client: HttpClient = httpClient ?: HttpClient(CIO)

   /**
    * Executes a unary (single-response) TaxiQL query asynchronously.
    *
    * The returned [CompletableFuture] completes with the deserialized response, or
    * completes exceptionally with a [lang.taxilang.jvm.core.QueryFailureException] if
    * the server returns a non-200 response.
    *
    * Prefer [executeForResult] in coroutine code — it participates in structured
    * concurrency and surfaces failures as a [Result] without throwing.
    */
   override fun <T> execute(query: UnaryTaxiQlQuery<T>): CompletableFuture<T> {
      val future = CompletableFuture<T>()
      CoroutineScope(Dispatchers.IO).launch {
         executeForResult(query).fold(
            onSuccess = { future.complete(it) },
            onFailure = { future.completeExceptionally(it) }
         )
      }
      return future
   }

   /**
    * Executes a unary (single-response) TaxiQL query and returns the outcome as a [Result].
    *
    * Prefer this over [execute] in coroutine code — it participates in structured concurrency,
    * supports cancellation, and surfaces server-side failures without throwing.
    */
   suspend fun <T> executeForResult(query: UnaryTaxiQlQuery<T>): Result<T> {
      val response = client.post("$baseUrl/api/taxiql") {
         contentType(ContentType.Application.Json)
         authHeaderProvider().forEach { (key, value) -> header(key, value) }
         setBody(objectMapper.writeValueAsString(QueryMessage(taxiQl = query.taxiQl, arguments = query.arguments)))
      }
      return responseOrError(response.status.value, response.bodyAsText(), query.responseType, objectMapper)
   }

   /**
    * Executes a streaming TaxiQL query by POSTing to `{baseUrl}/api/taxiql` with an
    * `Accept: text/event-stream` header.
    *
    * The response is read as a Server-Sent Events stream. Each `data:` line is
    * expected to contain a JSON payload that is deserialized to [T].
    *
    * The returned [Publisher] completes when the SSE stream closes, or signals
    * an error if the connection fails.
    */
   override fun <T> stream(query: StreamableTaxiQlQuery<T>): Publisher<T> {
      val publisher = SubmissionPublisher<T>()

      val parser = SseParser(objectMapper, query.streamType)
      CoroutineScope(Dispatchers.IO).launch {
         try {
            client.preparePost("$baseUrl/api/taxiql") {
               contentType(ContentType.Application.Json)
               accept(ContentType.parse("text/event-stream"))
               authHeaderProvider().forEach { (key, value) -> header(key, value) }
               setBody(objectMapper.writeValueAsString(QueryMessage(taxiQl = query.taxiQl, arguments = query.arguments)))
            }.execute { response ->
               val channel = response.bodyAsChannel()
               while (!channel.isClosedForRead) {
                  val line = channel.readUTF8Line() ?: break
                  val result = parser.parseLine(line) ?: continue
                  if (result.isFailure) {
                     publisher.closeExceptionally(result.exceptionOrNull()!!)
                     return@execute
                  }
                  publisher.submit(result.getOrThrow())
               }
            }
            publisher.close()
         } catch (e: Exception) {
            publisher.closeExceptionally(e)
         }
      }

      return FlowAdapters.toPublisher(publisher)
   }

   /**
    * Executes a streaming TaxiQL query and returns a Kotlin [Flow] of deserialized results.
    *
    * Prefer this over [stream] in Kotlin code — it participates in structured concurrency,
    * supports cancellation, and composes naturally with other Flow operators.
    */
   fun <T> flow(query: StreamableTaxiQlQuery<T>): Flow<T> = flow {
      val parser = SseParser(objectMapper, query.streamType)
      client.preparePost("$baseUrl/api/taxiql") {
         contentType(ContentType.Application.Json)
         accept(ContentType.parse("text/event-stream"))
         authHeaderProvider().forEach { (key, value) -> header(key, value) }
         setBody(objectMapper.writeValueAsString(QueryMessage(taxiQl = query.taxiQl, arguments = query.arguments)))
      }.execute { response ->
         val channel = response.bodyAsChannel()
         while (!channel.isClosedForRead) {
            val line = channel.readUTF8Line() ?: break
            val result = parser.parseLine(line) ?: continue
            emit(result.getOrThrow()) // throws QueryFailureException for error events
         }
      }
   }

   override fun close() {
      if (ownsClient) client.close()
   }
}
