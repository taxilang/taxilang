package lang.taxilang.jvm.transport.webclient

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import lang.taxilang.jvm.core.QueryFailure
import lang.taxilang.jvm.core.QueryFailureException
import lang.taxilang.jvm.core.QueryMessage
import lang.taxilang.jvm.core.StreamableTaxiQlQuery
import lang.taxilang.jvm.core.TaxiTransport
import lang.taxilang.jvm.core.UnaryTaxiQlQuery
import org.springframework.core.ParameterizedTypeReference
import org.springframework.http.MediaType
import org.springframework.http.codec.ServerSentEvent
import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.reactive.function.client.bodyToMono
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import java.util.concurrent.CompletableFuture

/**
 * A [TaxiTransport] implementation backed by Spring's [WebClient].
 *
 * The supplied [webClient] is expected to have the base URL already configured
 * (via [WebClient.Builder.baseUrl]). Auth headers and other defaults can be set
 * on the builder, or supplied per-request via [authHeaderProvider].
 *
 * @param webClient Pre-configured WebClient with base URL set.
 * @param authHeaderProvider Called before each request to supply auth headers
 *        (e.g. `{ mapOf("Authorization" to "Bearer $token") }`). Defaults to no headers.
 * @param objectMapper Jackson mapper used to deserialize SSE stream payloads. Defaults to a
 *        Kotlin-aware mapper.
 */
class WebClientTaxiTransport(
   private val webClient: WebClient,
   private val authHeaderProvider: () -> Map<String, String> = { emptyMap() },
   private val objectMapper: ObjectMapper = jacksonObjectMapper(),
) : TaxiTransport {

   /**
    * Executes a unary TaxiQL query asynchronously, returning a [CompletableFuture].
    *
    * The future completes exceptionally with a [QueryFailureException] if the server
    * returns a non-2xx response. Prefer [mono] in reactive code to compose directly
    * in a reactive pipeline without materialising a future.
    */
   override fun <T> execute(query: UnaryTaxiQlQuery<T>): CompletableFuture<T> {
      return mono(query).toFuture()
   }

   /**
    * Executes a unary TaxiQL query and returns the result as a [Mono].
    *
    * Non-2xx responses are mapped to [QueryFailureException] and surfaced as [Mono.error].
    */
   fun <T> mono(query: UnaryTaxiQlQuery<T>): Mono<T> {
      return webClient.post()
         .uri("/api/taxiql")
         .contentType(MediaType.APPLICATION_JSON)
         .headers { h -> authHeaderProvider().forEach { (k, v) -> h.set(k, v) } }
         .bodyValue(QueryMessage(taxiQl = query.taxiQl, arguments = query.arguments))
         .retrieve()
         .onStatus({ !it.is2xxSuccessful }) { response ->
            response.bodyToMono(QueryFailure::class.java)
               .map { QueryFailureException(it) }
         }
         .bodyToMono(ParameterizedTypeReference.forType(query.responseType.type))
   }

   /**
    * Executes a streaming TaxiQL query and returns results as a [Flux].
    *
    * POSTs to `{baseUrl}/api/taxiql` with `Accept: text/event-stream`. The SSE stream is
    * decoded as [ServerSentEvent] items so the event type is available. Events with
    * `event:error` are mapped to [QueryFailureException] and surfaced as [Flux.error].
    */
   override fun <T> stream(query: StreamableTaxiQlQuery<T>): Flux<T> {
      val sseType = object : ParameterizedTypeReference<ServerSentEvent<String>>() {}
      return webClient.post()
         .uri("/api/taxiql")
         .contentType(MediaType.APPLICATION_JSON)
         .accept(MediaType.TEXT_EVENT_STREAM)
         .headers { h -> authHeaderProvider().forEach { (k, v) -> h.set(k, v) } }
         .bodyValue(QueryMessage(taxiQl = query.taxiQl, arguments = query.arguments))
         .retrieve()
         .bodyToFlux(sseType)
         .flatMap { event ->
            val data = event.data() ?: return@flatMap Flux.empty<T>()
            if (event.event() == "error") {
               val failure = objectMapper.readValue(data, QueryFailure::class.java)
               Flux.error(QueryFailureException(failure))
            } else {
               @Suppress("UNCHECKED_CAST")
               Flux.just(objectMapper.readValue(data, query.streamType) as T)
            }
         }
   }
}
