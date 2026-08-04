package lang.taxi.compiler.collections

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import lang.taxi.CompilationError
import lang.taxi.types.CollectionOptions
import lang.taxi.types.OrderByTerm
import lang.taxi.types.SortDirection

/**
 * Compiles `orderBy`, accepting either a single ordering term or a bracketed list:
 *   orderBy: DateOfBirth desc
 *   orderBy: [DateOfBirth desc, PersonName asc]
 *
 * Direction defaults to ascending when omitted, and must be `asc` or `desc`.
 */
class OrderByOptionStrategy : CollectionOptionStrategy {
   override val optionName = "orderBy"
   override val description =
      "Orders the collection by one or more expressions. Direction defaults to 'asc' if omitted; " +
         "'desc' is also supported. Use a bracketed list for multi-field ordering."
   override val valueDescription = "orderBy term or list: Type [asc|desc], or [Type asc, Type desc]"

   override fun compile(option: CollectionOptionCompilation): Either<List<CompilationError>, CollectionOptionsMutation> {
      val errors = mutableListOf<CompilationError>()
      val terms = mutableListOf<OrderByTerm>()

      option.terms.forEach { rawTerm ->
         val direction = resolveDirection(rawTerm, option).fold(
            { directionErrors -> errors += directionErrors; null },
            { it }
         )
         option.compileExpression(rawTerm).fold(
            { expressionErrors -> errors += expressionErrors },
            { expression ->
               if (direction != null) {
                  terms += OrderByTerm(expression, direction)
               }
            }
         )
      }

      if (errors.isNotEmpty()) {
         return errors.left()
      }
      val mutation: CollectionOptionsMutation = { options -> options.copy(orderBy = terms) }
      return mutation.right()
   }

   private fun resolveDirection(
      rawTerm: RawOrderTerm,
      option: CollectionOptionCompilation
   ): Either<List<CompilationError>, SortDirection> {
      val token = rawTerm.directionToken ?: return SortDirection.ASCENDING.right()
      val direction = SortDirection.parse(token)
         ?: return option.error(
            "Unknown sort direction '$token'. Use 'asc' or 'desc'.",
            rawTerm.directionContext!!
         ).left()
      return direction.right()
   }
}
