package lang.taxi.query

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import lang.taxi.CompilationError
import lang.taxi.TaxiParser
import lang.taxi.TaxiParser.ParameterConstraintContext
import lang.taxi.compiler.ExpressionCompiler
import lang.taxi.compiler.QualifierAssignmentCompiler
import lang.taxi.compiler.QualifierConstraintChecks
import lang.taxi.compiler.collections.CollectionOptionsCompiler
import lang.taxi.compiler.expressionGroups
import lang.taxi.compiler.qualifierAssignments
import lang.taxi.services.operations.constraints.Constraint
import lang.taxi.services.operations.constraints.ExpressionConstraint
import lang.taxi.types.CollectionOptions
import lang.taxi.types.Type


class ConstraintBuilder(
   private val expressionCompiler: ExpressionCompiler
) {

   private val collectionOptionsCompiler = CollectionOptionsCompiler(expressionCompiler)
   private val qualifierAssignmentCompiler = QualifierAssignmentCompiler(expressionCompiler)

   fun build(
      parameterConstraint: ParameterConstraintContext?,
      type: Type
   ): Either<List<CompilationError>, List<Constraint>> {
      if (parameterConstraint == null) {
         return emptyList<Constraint>().right()
      }
      return build(parameterConstraint.parameterConstraintEntryList(), type)
   }

   /**
    * Compiles the entries of a constraint block against the [type] it's
    * attached to: at most one predicate expression (an [ExpressionConstraint])
    * plus any number of qualifier assignments ([lang.taxi.services.operations.constraints.QualifierAssignment]).
    */
   fun build(
      entryList: TaxiParser.ParameterConstraintEntryListContext?,
      type: Type
   ): Either<List<CompilationError>, List<Constraint>> {
      if (entryList == null) {
         return emptyList<Constraint>().right()
      }
      val errors = mutableListOf<CompilationError>()
      val constraints = mutableListOf<Constraint>()

      val predicates = entryList.expressionGroups()
      when {
         predicates.size > 1 -> errors.add(
            CompilationError(
               predicates[1].start,
               "A constraint block may contain at most one predicate expression. Combine expressions using && or ||"
            )
         )

         predicates.size == 1 -> buildExpressionConstraint(predicates.single(), type)
            .map { constraints.addAll(it) }
            .mapLeft { errors.addAll(it) }
      }

      qualifierAssignmentCompiler.compile(entryList.qualifierAssignments(), type)
         .map { constraints.addAll(it) }
         .mapLeft { errors.addAll(it) }

      // A predicate may not test a qualifier assigned in the same block (the test
      // would have no effect). Checked centrally here so every
      // ConstraintBuilder-compiled block (fields, query find-blocks, map values,
      // operation params) gets it.
      errors.addAll(QualifierConstraintChecks.predicateReferencesAssignedQualifier(constraints))

      return if (errors.isNotEmpty()) errors.left() else constraints.toList().right()
   }

   /**
    * Compiles the named collection options (limit, orderBy, etc.) declared in the
    * constraint, validating them against the (collection) [type] they apply to.
    */
   fun buildCollectionOptions(
      parameterConstraint: ParameterConstraintContext?,
      type: Type
   ): Either<List<CompilationError>, CollectionOptions> {
      return collectionOptionsCompiler.compile(parameterConstraint, type)
   }

   private fun buildExpressionConstraint(
      expressionGroup: TaxiParser.ExpressionGroupContext,
      type: Type
   ): Either<List<CompilationError>, List<Constraint>> {
      return expressionCompiler.compile(expressionGroup).map { expression ->
         listOf(ExpressionConstraint(expression))
      }
   }

}

fun TaxiParser.QualifiedNameContext.asDotJoinedPath(): String {
   return this.identifier().joinToString(".") { it.text }
}

