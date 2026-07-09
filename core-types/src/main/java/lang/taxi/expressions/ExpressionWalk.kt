package lang.taxi.expressions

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
 *
 * The walk descends through each expression's [Expression.children]. A subtype
 * that holds nested expressions but does not override `children()` is walked as
 * a leaf, so its contents will be invisible here - see [Expression.children].
 */
fun Expression.allExpressions(): List<Expression> {
   val collected = mutableListOf<Expression>()
   collectInto(this, collected)
   return collected
}

private fun collectInto(expression: Expression, into: MutableList<Expression>) {
   into.add(expression)
   expression.children().forEach { collectInto(it, into) }
}
