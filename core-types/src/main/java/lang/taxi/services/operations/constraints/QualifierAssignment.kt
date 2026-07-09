package lang.taxi.services.operations.constraints

import lang.taxi.ImmutableEquality
import lang.taxi.expressions.Expression
import lang.taxi.types.CompilationUnit
import lang.taxi.types.Type

/**
 * Binds the value of a qualifier on a qualified value - eg:
 *
 * ```
 * type ProductName inherits String qualified by Language
 * model Product {
 *    name : ProductName(Language = 'en')
 * }
 * ```
 *
 * This is an assignment (binding a fact), not a constraint (testing one) -
 * see design-notes/taxi-qualified-values.md §4.1. It rides the Constraint
 * plumbing so it can appear anywhere a constraint block does: fields,
 * inheritance clauses, operation contracts and query projections.
 *
 * The RHS is a full expression of the qualifier's type, evaluated
 * forward-only, per instance: ProductName(Language = lowerCase(langCode))
 */
data class QualifierAssignment(
   val qualifierType: Type,
   val expression: Expression,
   override val compilationUnits: List<CompilationUnit>
) : Constraint {

   // Follow the house pattern (see ObjectTypeDefinition): equality on type
   // references risks deep recursion, so compare names and expression source.
   private val qualifierTypeName = qualifierType.qualifiedName
   private val expressionSource = expression.asTaxi()
   private val equality = ImmutableEquality(
      this,
      QualifierAssignment::qualifierTypeName,
      QualifierAssignment::expressionSource
   )

   override fun equals(other: Any?) = equality.isEqualTo(other)
   override fun hashCode(): Int = equality.hash()

   // Emit the original source text (eg `Language = 'en'`), following the house
   // pattern (see ExpressionConstraint). The compilation unit for an assignment
   // captures exactly the `Qualifier = <expression>` fragment, so this
   // round-trips faithfully without reconstructing it from parts.
   override fun asTaxi(): String = compilationUnits.first().source.content

   override fun satisfiesRequestedConstraint(requested: Constraint): ConstraintComparison {
      // An assignment vouches for a fact. It satisfies a request for the same
      // assignment; comparison against predicate constraints is the query
      // engine's concern (it evaluates the bound fact against the predicate).
      return if (requested is QualifierAssignment && requested == this) {
         ConstraintComparison.DEFAULT_SATISFIED
      } else {
         ConstraintComparison.NOT_SATISFIED
      }
   }
}
