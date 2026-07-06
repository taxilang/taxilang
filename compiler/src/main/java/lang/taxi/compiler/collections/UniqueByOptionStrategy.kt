package lang.taxi.compiler.collections

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import lang.taxi.CompilationError
import lang.taxi.expressions.Expression
import lang.taxi.types.CollectionOptions

/**
 * Compiles `uniqueBy`, accepting either a single expression or a bracketed list:
 *   uniqueBy: PersonId
 *   uniqueBy: [CountryCode, NationalInsuranceNumber]
 *
 * The collection contains at most one item per distinct combined key value.
 * Sort directions are not meaningful here and are rejected.
 */
class UniqueByOptionStrategy : CollectionOptionStrategy {
   override val optionName = "uniqueBy"

   override fun compile(option: CollectionOptionCompilation): Either<List<CompilationError>, CollectionOptionsMutation> {
      val errors = mutableListOf<CompilationError>()
      val expressions = mutableListOf<Expression>()

      option.terms.forEach { rawTerm ->
         if (rawTerm.directionContext != null) {
            errors += option.error(
               "Collection option '$optionName' does not support a sort direction.",
               rawTerm.directionContext!!
            )
         }
         option.compileExpression(rawTerm).fold(
            { expressionErrors -> errors += expressionErrors },
            { expression -> expressions += expression }
         )
      }

      if (errors.isNotEmpty()) {
         return errors.left()
      }
      val mutation: CollectionOptionsMutation = { options -> options.copy(uniqueBy = expressions) }
      return mutation.right()
   }
}
