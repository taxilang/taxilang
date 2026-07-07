package lang.taxi.compiler

import lang.taxi.CompilationError
import lang.taxi.expressions.CastExpression
import lang.taxi.expressions.Expression
import lang.taxi.expressions.ExpressionGroup
import lang.taxi.expressions.MemberAccessExpression
import lang.taxi.expressions.NegatedExpression
import lang.taxi.expressions.OperatorExpression
import lang.taxi.expressions.TypeExpression
import lang.taxi.services.operations.constraints.Constraint
import lang.taxi.services.operations.constraints.ExpressionConstraint
import lang.taxi.services.operations.constraints.QualifierAssignment
import lang.taxi.types.Type

/**
 * Compile-time legality checks for qualifier constraint blocks, shared across
 * every position a block can appear: model fields, query find-blocks and
 * projections, operation return contracts and parameters.
 * (design-notes/taxi-qualified-values.md §4.1)
 */
object QualifierConstraintChecks {

   /**
    * §4.1: a predicate (`==`) may not reference a qualifier assigned (`=`) in the
    * same block. Testing a fact the same block just bound is vacuously true or
    * contradictory - the same error class as `x = 5; assert x == 6`. eg:
    *
    * ```
    * name : ProductName(Language = 'en', Language == 'en')   // error
    * ```
    */
   fun predicateReferencesAssignedQualifier(constraints: List<Constraint>): List<CompilationError> {
      val assignments = constraints.filterIsInstance<QualifierAssignment>()
      if (assignments.isEmpty()) return emptyList()
      val assignedByName = assignments.associateBy { it.qualifierType.qualifiedName }
      val errors = mutableListOf<CompilationError>()
      constraints.filterIsInstance<ExpressionConstraint>().forEach { predicate ->
         collectTypeExpressionReferences(predicate.expression)
            .distinctBy { it.qualifiedName }
            .forEach { referencedType ->
               val assignment = assignedByName[referencedType.qualifiedName] ?: return@forEach
               val name = referencedType.toQualifiedName().typeName
               errors.add(
                  CompilationError(
                     assignment.compilationUnits.first(),
                     "Constraint references qualifier $name, which is assigned (=) in the same block. " +
                        "An assignment binds a fact; testing it in the same block is vacuous - " +
                        "remove the '$name ==' predicate, or the '$name =' assignment (design §4.1)"
                  )
               )
            }
      }
      return errors
   }

   /**
    * Every type referenced by *name* (a bare `TypeExpression`) anywhere in a
    * compiled predicate expression. Used to detect qualifier references in a
    * predicate (eg the `Language` in `Language == 'en'`).
    */
   fun collectTypeExpressionReferences(expression: Expression): List<Type> = when (expression) {
      is TypeExpression -> listOf(expression.type)
      is OperatorExpression -> collectTypeExpressionReferences(expression.lhs) + collectTypeExpressionReferences(expression.rhs)
      is NegatedExpression -> collectTypeExpressionReferences(expression.expression)
      is CastExpression -> collectTypeExpressionReferences(expression.expression)
      is MemberAccessExpression -> collectTypeExpressionReferences(expression.lhs)
      is ExpressionGroup -> expression.expressions.flatMap { collectTypeExpressionReferences(it) }
      else -> emptyList()
   }
}
