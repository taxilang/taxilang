package lang.taxi.query

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import lang.taxi.CompilationError
import lang.taxi.TaxiParser
import lang.taxi.TaxiParser.ParameterConstraintContext
import lang.taxi.compiler.ExpressionCompiler
import lang.taxi.compiler.collections.CollectionOptionsCompiler
import lang.taxi.compiler.expressionGroups
import lang.taxi.services.operations.constraints.Constraint
import lang.taxi.services.operations.constraints.ExpressionConstraint
import lang.taxi.types.CollectionOptions
import lang.taxi.types.Type


class ConstraintBuilder(
   private val expressionCompiler: ExpressionCompiler
) {

   private val collectionOptionsCompiler = CollectionOptionsCompiler(expressionCompiler)

   fun build(
      parameterConstraint: ParameterConstraintContext?,
      type: Type
   ): Either<List<CompilationError>, List<Constraint>> {
      if (parameterConstraint == null) {
         return emptyList<Constraint>().right()
      }

      val predicates = parameterConstraint.expressionGroups()
      return when {
         predicates.isEmpty() -> emptyList<Constraint>().right()
         predicates.size == 1 -> buildExpressionConstraint(predicates.single(), type)
         else -> listOf(
            CompilationError(
               predicates[1].start,
               "A constraint block may contain at most one predicate expression. Combine expressions using && or ||"
            )
         ).left()
      }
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

