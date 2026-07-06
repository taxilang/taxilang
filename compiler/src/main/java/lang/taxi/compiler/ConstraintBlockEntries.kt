package lang.taxi.compiler

import lang.taxi.TaxiParser.ExpressionGroupContext
import lang.taxi.TaxiParser.OperationReturnTypeContext
import lang.taxi.TaxiParser.ParameterConstraintContext
import lang.taxi.TaxiParser.ParameterConstraintEntryListContext
import lang.taxi.TaxiParser.QualifierAssignmentContext

/**
 * Helpers for reading the entries of a constraint block - eg: Foo( ... ).
 *
 * A block may contain, comma-separated:
 *  - at most one predicate expression (Language == 'en') - compound predicates use && / ||
 *  - any number of qualifier assignments (Language = 'en') - at most one per qualifier type
 *  - trailing named collection options (limit: 10)
 *
 * The grammar is permissive - cardinality rules are validated where the
 * entries are compiled.
 */
// Note: the entry list grammar rule has two alternatives (expression-first and
// assignment-first), so entries surface through different accessors depending
// on which matched. These helpers flatten both shapes, in source order.
fun ParameterConstraintEntryListContext?.expressionGroups(): List<ExpressionGroupContext> {
   if (this == null) return emptyList()
   val direct = listOfNotNull(this.expressionGroup())
   val fromEntries = this.parameterConstraintEntry()?.mapNotNull { it.expressionGroup() } ?: emptyList()
   return (direct + fromEntries).sortedBy { it.start.startIndex }
}

fun ParameterConstraintEntryListContext?.qualifierAssignments(): List<QualifierAssignmentContext> {
   if (this == null) return emptyList()
   val direct = this.qualifierAssignment() ?: emptyList()
   val fromEntries = this.parameterConstraintEntry()?.mapNotNull { it.qualifierAssignment() } ?: emptyList()
   return (direct + fromEntries).sortedBy { it.start.startIndex }
}

fun ParameterConstraintContext?.expressionGroups(): List<ExpressionGroupContext> =
   this?.parameterConstraintEntryList().expressionGroups()

fun ParameterConstraintContext?.qualifierAssignments(): List<QualifierAssignmentContext> =
   this?.parameterConstraintEntryList().qualifierAssignments()

/**
 * The single predicate expression of this constraint block, if present.
 * Blocks containing multiple predicate entries are invalid - that rule is
 * enforced where constraints are compiled (see ConstraintBuilder).
 */
fun ParameterConstraintContext?.predicateExpression(): ExpressionGroupContext? =
   this.expressionGroups().firstOrNull()

fun OperationReturnTypeContext?.expressionGroups(): List<ExpressionGroupContext> =
   this?.parameterConstraintEntryList().expressionGroups()

fun OperationReturnTypeContext?.qualifierAssignments(): List<QualifierAssignmentContext> =
   this?.parameterConstraintEntryList().qualifierAssignments()
