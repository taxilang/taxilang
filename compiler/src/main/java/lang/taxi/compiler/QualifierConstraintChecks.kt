package lang.taxi.compiler

import lang.taxi.CompilationError
import lang.taxi.expressions.TypeExpression
import lang.taxi.expressions.allExpressions
import lang.taxi.services.operations.constraints.Constraint
import lang.taxi.services.operations.constraints.ExpressionConstraint
import lang.taxi.services.operations.constraints.QualifierAssignment

/**
 * Compile-time legality checks for qualifier constraint blocks, shared across
 * every position a block can appear: model fields, query find-blocks and
 * projections, operation return contracts and parameters.
 */
object QualifierConstraintChecks {

   /**
    * A qualifier that is assigned (`=`) in a block may not also be tested (`==`) in
    * that same block. The test is always true or always false, so it has no effect.
    * eg:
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
         predicate.expression.allExpressions()
            .filterIsInstance<TypeExpression>()
            .map { it.type }
            .distinctBy { it.qualifiedName }
            .forEach { referencedType ->
               val assignment = assignedByName[referencedType.qualifiedName] ?: return@forEach
               val name = referencedType.toQualifiedName().typeName
               errors.add(
                  CompilationError(
                     assignment.compilationUnits.first(),
                     "Qualifier $name is assigned ($name = ...) and also tested ($name == ...) in the same block. " +
                        "The test is always true or always false, so it has no effect. Remove one of the two."
                  )
               )
            }
      }
      return errors
   }
}
