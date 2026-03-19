package lang.taxilang.jvm.core

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.core.type.TypeReference
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.annotation.JsonDeserialize
import org.reactivestreams.Publisher
import java.util.concurrent.CompletableFuture

interface TaxiTransport {
   fun <T> stream(query: StreamableTaxiQlQuery<T>): Publisher<T>
   fun <T> execute(query: UnaryTaxiQlQuery<T>): CompletableFuture<T>
}

/**
 * Payload for sending query-with-arguments.
 * Default for SDK consumers
 */
data class QueryMessage(
   val clientQueryId: String? = null,
   val taxiQl: String,
   val arguments: Map<String, Any?> = emptyMap()
)

// {
//  "timestamp": "2026-03-19T12:10:46.138+00:00",
//  "path": "/api/taxiql",
//  "status": 400,
//  "error": "Bad Request",
//  "requestId": "23eb2bb8-6",
//  "message": "No data sources were found that can return Flight[]"
//}
/**
 * Models a failure from the Orbital server.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
data class QueryFailure(
   val message: String
)

class QueryFailureException(val failure: QueryFailure) : RuntimeException(failure.message)

fun <T> responseOrError(
   responseCode: Int,
   payload: String,
   responseType:TypeReference<T>,
   objectMapper: ObjectMapper
): Result<T> {
   return when {
      responseCode == 200 -> Result.success(objectMapper.readValue(payload, responseType))
      else -> {
         val failure = objectMapper.readValue(payload, QueryFailure::class.java)
         Result.failure(QueryFailureException(failure))
      }
   }
}
