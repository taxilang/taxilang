package lang.taxi.query

import lang.taxi.services.Operation
import lang.taxi.services.Service

/**
 * A reference to a service or operation that
 * has been restricted (either included or excluded from a query)
 */
data class ServiceReference(
   val service: Service,
   val operation: Operation?
)

data class ServiceRestrictions(
   val inclusions: List<ServiceReference>,
   val exclusions: List<ServiceReference>
) {
   companion object {
      val EMPTY = ServiceRestrictions(emptyList(), emptyList())
   }
}
