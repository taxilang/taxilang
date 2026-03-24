package lang.taxilang.jvm.core

import com.fasterxml.jackson.core.type.TypeReference
import com.fasterxml.jackson.databind.ObjectMapper

/**
 * Stateful SSE line parser that detects `event:error` events and surfaces them as
 * [Result.failure] rather than silently attempting to deserialize the error payload into [T].
 *
 * Create one instance per stream. Feed each line from the response body through [parseLine].
 * The parser tracks the pending event-type across lines so that a `data:` line arriving
 * after an `event:error` line is correctly identified as an error even though the two
 * arrive as separate strings.
 *
 * Usage:
 * ```
 * val parser = SseParser(objectMapper, query.streamType)
 * for (line in lines) {
 *     val result = parser.parseLine(line) ?: continue
 *     result.fold(
 *         onSuccess = { publisher.submit(it) },
 *         onFailure = { publisher.closeExceptionally(it); return }
 *     )
 * }
 * ```
 */
class SseParser<T>(
   private val objectMapper: ObjectMapper,
   private val type: TypeReference<T>,
) {
   private var pendingEventType: String? = null

   /**
    * Process a single line from an SSE stream.
    *
    * @return [Result.success] for a normal data event,
    *         [Result.failure] wrapping a [QueryFailureException] for an `event:error` pair,
    *         or `null` if the line carries no dispatchable payload (event-type header,
    *         comment, empty line, etc.).
    */
   fun parseLine(line: String): Result<T>? {
      return when {
         line.startsWith("event:") -> {
            pendingEventType = line.removePrefix("event:").trim()
            null
         }
         line.startsWith("data:") -> {
            val data = line.removePrefix("data:").trim()
            if (data.isEmpty()) null
            else {
               val eventType = pendingEventType.also { pendingEventType = null }
               if (eventType == "error") {
                  val failure = objectMapper.readValue(data, QueryFailure::class.java)
                  Result.failure(QueryFailureException(failure))
               } else {
                  Result.success(objectMapper.readValue(data, type))
               }
            }
         }
         else -> null
      }
   }
}
