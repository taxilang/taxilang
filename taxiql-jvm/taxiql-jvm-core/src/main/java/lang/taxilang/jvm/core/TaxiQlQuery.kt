package lang.taxilang.jvm.core

import com.fasterxml.jackson.core.type.TypeReference

interface TaxiQlQuery {
   val taxiQl: String
   val arguments: Map<String,Any?>
}


/**
 * A query that returns a single result (or a complete list in one response).
 * TaxiQL streaming queries should not implement this interface alone.
 *
 * [T] is the full response type, e.g. [Flight] for a single object or
 * [List]<[Flight]> for a collection. Using [TypeReference] preserves generic
 * type information at runtime so that Jackson can deserialize `List<Flight>`
 * correctly without requiring unchecked casts.
 */
interface UnaryTaxiQlQuery<T> : TaxiQlQuery {
   val responseType: TypeReference<T>
}

/**
 * A query that can be streamed element-by-element.
 *
 * [T] is the element type (never a collection type), e.g. [Flight].
 */
interface StreamableTaxiQlQuery<T> : TaxiQlQuery {
   val streamType: TypeReference<T>
}

