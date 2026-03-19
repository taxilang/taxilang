package lang.taxilang.jvm.transport.httpclient

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.core.type.TypeReference
import lang.taxilang.jvm.core.QueryMessage
import lang.taxilang.jvm.core.StreamableTaxiQlQuery
import lang.taxilang.jvm.core.TaxiTransport
import lang.taxilang.jvm.core.UnaryTaxiQlQuery
import lang.taxilang.jvm.core.responseOrError
import org.reactivestreams.FlowAdapters
import org.reactivestreams.Publisher
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.concurrent.CompletableFuture
import java.util.concurrent.SubmissionPublisher

/**
 * A [TaxiTransport] implementation backed by Java's native [HttpClient] (Java 11+).
 *
 * @param baseUrl Base URL of the TaxiQL server (e.g. `https://my-server.example.com`)
 * @param authHeaderProvider Called before each request to supply auth headers
 *        (e.g. `{ mapOf("Authorization" to "Bearer $token") }`). Defaults to no headers.
 * @param objectMapper Jackson mapper used for JSON deserialization. Defaults to a
 *        Kotlin-aware mapper.
 * @param httpClient Optional pre-configured [HttpClient]. Defaults to [HttpClient.newHttpClient].
 */
class JavaHttpClientTaxiTransport(
   private val baseUrl: String,
   private val authHeaderProvider: () -> Map<String, String> = { emptyMap() },
   private val objectMapper: ObjectMapper = jacksonObjectMapper(),
   private val httpClient: HttpClient = HttpClient.newHttpClient(),
) : TaxiTransport {

   /**
    * Executes a unary (single-response) TaxiQL query asynchronously.
    *
    * The returned [CompletableFuture] completes with the deserialized response, or
    * completes exceptionally with a [lang.taxilang.jvm.core.QueryFailureException] if
    * the server returns a non-200 response.
    */
   override fun <T> execute(query: UnaryTaxiQlQuery<T>): CompletableFuture<T> {
      val request = buildRequest(query, sseAccept = false)
      return httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString())
         .thenCompose { response ->
            val result = responseOrError(response.statusCode(), response.body(), query.responseType, objectMapper)
            result.fold(
               onSuccess = { CompletableFuture.completedFuture(it) },
               onFailure = { CompletableFuture.failedFuture(it) }
            )
         }
   }

   /**
    * Executes a streaming TaxiQL query by POSTing to `{baseUrl}/api/taxiql` with an
    * `Accept: text/event-stream` header.
    *
    * The response is read as a Server-Sent Events stream using [HttpResponse.BodyHandlers.ofLines].
    * Each `data:` line is expected to contain a JSON payload deserialized to [T].
    *
    * The returned [JvmFlow.Publisher] completes when the SSE stream closes, or signals
    * an error if the connection fails.
    */
   override fun <T> stream(query: StreamableTaxiQlQuery<T>): Publisher<T> {
      val publisher = SubmissionPublisher<T>()
      val request = buildRequest(query, sseAccept = true)

      httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofLines())
         .whenComplete { response, networkError ->
            if (networkError != null) {
               publisher.closeExceptionally(networkError)
               return@whenComplete
            }
            try {
               response.body().use { lines ->
                  lines.forEach { line ->
                     parseSseLine(line, query.streamType)?.let { publisher.submit(it) }
                  }
               }
               publisher.close()
            } catch (e: Exception) {
               publisher.closeExceptionally(e)
            }
         }

      return FlowAdapters.toPublisher(publisher)
   }

   private fun buildRequest(query: lang.taxilang.jvm.core.TaxiQlQuery, sseAccept: Boolean): HttpRequest {
      val body = objectMapper.writeValueAsString(QueryMessage(taxiQl = query.taxiQl, arguments = query.arguments))
      val builder = HttpRequest.newBuilder()
         .uri(URI.create("$baseUrl/api/taxiql"))
         .header("Content-Type", "application/json")
         .header("Accept", if (sseAccept) "text/event-stream" else "application/json")
         .POST(HttpRequest.BodyPublishers.ofString(body))

      authHeaderProvider().forEach { (key, value) -> builder.header(key, value) }

      return builder.build()
   }

   private fun <T> parseSseLine(line: String, type: TypeReference<T>): T? {
      if (!line.startsWith("data:")) return null
      val data = line.removePrefix("data:").trim()
      if (data.isEmpty()) return null
      return objectMapper.readValue(data, type)
   }
}
