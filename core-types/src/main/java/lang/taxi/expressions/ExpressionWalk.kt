package lang.taxi.expressions

import lang.taxi.accessors.CollectionProjectionExpressionAccessor
import lang.taxi.types.ArgumentSelector
import lang.taxi.types.ElseMatchExpression
import lang.taxi.types.MemberTypeReferenceExpression
import lang.taxi.types.WhenExpression

/**
 * Every expression in the tree rooted at this expression, including this
 * expression itself, in depth-first order.
 *
 * Use this to search an expression for something that may be nested anywhere
 * inside it. For example, `left(Language, 2) == 'en'` nests a TypeExpression
 * (`Language`) inside a function call inside an operator; `allExpressions()`
 * returns all of the OperatorExpression, the FunctionExpression, the
 * TypeExpression and the two LiteralExpressions, so a caller can find the
 * `Language` reference wherever it sits.
 */
fun Expression.allExpressions(): List<Expression> {
   val collected = mutableListOf<Expression>()
   collectInto(this, collected)
   return collected
}

private fun collectInto(expression: Expression, into: MutableList<Expression>) {
   into.add(expression)
   childExpressionsOf(expression).forEach { collectInto(it, into) }
}

/**
 * The direct child expressions of [expression] - the ones nested one level
 * inside it. Every known Expression subtype is handled explicitly; leaves (a
 * literal, a bare type reference, etc.) have none. Accessor-typed children that
 * are not themselves expressions (eg field-reference selectors) are skipped.
 */
private fun childExpressionsOf(expression: Expression): List<Expression> = when (expression) {
   is OperatorExpression -> listOf(expression.lhs, expression.rhs)
   is NegatedExpression -> listOf(expression.expression)
   is CastExpression -> listOf(expression.expression)
   is MemberAccessExpression -> listOf(expression.lhs)
   is ExpressionGroup -> expression.expressions
   is LambdaExpression -> listOf(expression.expression)
   is FunctionExpression -> expression.inputs.filterIsInstance<Expression>()
   is OperationInvocationExpression -> expression.inputs.filterIsInstance<Expression>()
   is ExtensionFunctionExpression -> listOf(expression.receiverValue, expression.functionExpression)
   is LiteralArray -> expression.members
   is ObjectLiteralExpression -> expression.expressionMap.values.toList()
   is ProjectingExpression -> listOf(expression.expression)
   is MemberTypeReferenceExpression -> listOfNotNull(expression.sourceExpression)
   is WhenExpression -> listOf(expression.selectorExpression) +
      expression.cases.flatMap { case ->
         listOf(case.matchExpression) + case.assignments.mapNotNull { it.assignment as? Expression }
      }

   // Leaves - no child expressions.
   is LiteralExpression -> emptyList()
   is TypeExpression -> emptyList()
   is FieldReferenceExpression -> emptyList()
   is ServiceExpression -> emptyList()
   is ArgumentSelector -> emptyList()
   is ElseMatchExpression -> emptyList()
   is CollectionProjectionExpressionAccessor -> emptyList()
   else -> emptyList()
}
