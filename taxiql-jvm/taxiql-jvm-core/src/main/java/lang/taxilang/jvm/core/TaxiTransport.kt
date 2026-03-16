package lang.taxilang.jvm.core

import org.reactivestreams.Publisher

interface TaxiTransport {
   fun <T> stream(query: StreamableTaxiQlQuery<T>): Publisher<T>
   fun <T> execute(query: UnaryTaxiQlQuery<T>): T
}
