package lang.taxi.types

import lang.taxi.expressions.Expression

/**
 * Planner-level, database-like result-shaping requirements attached to a collection
 * expression (eg: `Person[](limit: 10, orderBy: DateOfBirth desc)`).
 *
 * These are deliberately distinct from a [lang.taxi.services.operations.constraints.Constraint]
 * (which is a predicate describing which values must match).  A constraint filters;
 * collection options shape the resulting collection.
 *
 * How these requirements are satisfied (pushed down to a provider, applied in the
 * query engine, or rejected) is a query-engine concern and is not decided here.
 */
data class CollectionOptions(
   /** Return no more than N items.  `Int` expression. */
   val limit: Expression? = null,
   /** Skip N items before returning results.  `Int` expression. */
   val offset: Expression? = null,
   /** Cursor-based pagination: return the page after this opaque cursor.  `String` expression. */
   val after: Expression? = null,
   /** Cursor-based pagination: return the page before this opaque cursor.  `String` expression. */
   val before: Expression? = null,
   /** Ordering terms, applied in declaration order. */
   val orderBy: List<OrderByTerm> = emptyList(),
   /** Expressions whose combined value must be unique within the collection. */
   val uniqueBy: List<Expression> = emptyList()
) {
   companion object {
      val EMPTY = CollectionOptions()
   }

   val isEmpty: Boolean
      get() = limit == null &&
         offset == null &&
         after == null &&
         before == null &&
         orderBy.isEmpty() &&
         uniqueBy.isEmpty()

   val isNotEmpty: Boolean
      get() = !isEmpty
}

/**
 * A single ordering term within [CollectionOptions.orderBy].
 */
data class OrderByTerm(
   val expression: Expression,
   val direction: SortDirection = SortDirection.ASCENDING
)

enum class SortDirection(val symbol: String) {
   ASCENDING("asc"),
   DESCENDING("desc");

   companion object {
      /**
       * Resolves a sort direction from its taxi keyword (`asc` / `desc`), case-insensitively.
       * Returns null if the token is not a recognised direction.
       */
      fun parse(token: String): SortDirection? =
         values().firstOrNull { it.symbol.equals(token, ignoreCase = true) }
   }
}
