package lang.taxi.compiler.collections

import arrow.core.Either
import arrow.core.flatMap
import arrow.core.left
import arrow.core.right
import lang.taxi.CompilationError
import lang.taxi.expressions.Expression
import lang.taxi.expressions.LiteralExpression
import lang.taxi.types.CollectionOptions
import lang.taxi.types.PrimitiveType

/**
 * Base for options that accept a single scalar expression of a known type
 * (`limit`, `offset`, `after`, `before`).
 *
 * Enforces the rules common to all of them:
 *  - the value is a single expression, not a list;
 *  - no sort direction is permitted;
 *  - the expression's type is assignable to the expected type.
 *
 * Subclasses add any option-specific validation (eg non-negativity).
 */
abstract class ScalarValueOptionStrategy : CollectionOptionStrategy {
   protected abstract val expectedType: PrimitiveType

   /** Applies the compiled expression to the accumulating options. */
   protected abstract fun set(options: CollectionOptions, value: Expression): CollectionOptions

   /** Option-specific validation, run after the type check passes. */
   protected open fun validateValue(value: Expression, option: CollectionOptionCompilation): List<CompilationError> =
      emptyList()

   final override fun compile(option: CollectionOptionCompilation): Either<List<CompilationError>, CollectionOptionsMutation> {
      if (option.isList) {
         return option.error("Collection option '$optionName' expects a single value, but a list was provided.").left()
      }
      val term = option.terms.single()
      if (term.directionContext != null) {
         return option.error(
            "Collection option '$optionName' does not support a sort direction.",
            term.directionContext!!
         ).left()
      }
      return option.compileExpression(term).flatMap { expression ->
         val errors = typeErrors(expression, option) + validateValue(expression, option)
         if (errors.isNotEmpty()) {
            errors.left()
         } else {
            val mutation: CollectionOptionsMutation = { options -> set(options, expression) }
            mutation.right()
         }
      }
   }

   private fun typeErrors(expression: Expression, option: CollectionOptionCompilation): List<CompilationError> {
      return if (!expression.returnType.isAssignableTo(expectedType)) {
         option.error(
            "Collection option '$optionName' expects ${expectedType.declaration}, " +
               "but found ${expression.returnType.toQualifiedName().shortDisplayName}."
         )
      } else {
         emptyList()
      }
   }
}

/**
 * Base for the non-negative integer options (`limit`, `offset`).
 * Rejects statically-known negative values; dynamic values are validated at runtime.
 */
abstract class NonNegativeIntOptionStrategy : ScalarValueOptionStrategy() {
   final override val expectedType: PrimitiveType = PrimitiveType.INTEGER

   final override fun validateValue(value: Expression, option: CollectionOptionCompilation): List<CompilationError> {
      val constant = staticIntValue(value) ?: return emptyList()
      return if (constant < 0) {
         option.error("Collection option '$optionName' must not be negative, but was $constant.")
      } else {
         emptyList()
      }
   }

   /** Extracts a compile-time constant integer, if the expression is a literal one. */
   private fun staticIntValue(expression: Expression): Long? {
      val literal = expression as? LiteralExpression ?: return null
      return (literal.value as? Number)?.toLong()
   }
}

class LimitOptionStrategy : NonNegativeIntOptionStrategy() {
   override val optionName = "limit"
   override val description =
      "Restricts the collection to at most N items. Fewer values may be returned if fewer are available; " +
         "it does not mean exactly N. Must be non-negative."
   override val valueDescription = "Int expression"
   override fun set(options: CollectionOptions, value: Expression) = options.copy(limit = value)
}

class OffsetOptionStrategy : NonNegativeIntOptionStrategy() {
   override val optionName = "offset"
   override val description =
      "Skips N items from the collection before returning results. Must be non-negative, and is unstable " +
         "without an accompanying orderBy."
   override val valueDescription = "Int expression"
   override fun set(options: CollectionOptions, value: Expression) = options.copy(offset = value)
}

class AfterOptionStrategy : ScalarValueOptionStrategy() {
   override val optionName = "after"
   override val expectedType = PrimitiveType.STRING
   override val description =
      "Cursor-based pagination: requests the page of results after the given opaque cursor. " +
         "Mutually exclusive with 'before', and may not be combined with 'offset'."
   override val valueDescription = "String (cursor) expression"
   override fun set(options: CollectionOptions, value: Expression) = options.copy(after = value)
}

class BeforeOptionStrategy : ScalarValueOptionStrategy() {
   override val optionName = "before"
   override val expectedType = PrimitiveType.STRING
   override val description =
      "Cursor-based pagination: requests the page of results before the given opaque cursor. " +
         "Mutually exclusive with 'after', and may not be combined with 'offset'."
   override val valueDescription = "String (cursor) expression"
   override fun set(options: CollectionOptions, value: Expression) = options.copy(before = value)
}
