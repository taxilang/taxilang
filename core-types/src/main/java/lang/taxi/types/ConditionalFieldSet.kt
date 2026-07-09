package lang.taxi.types

import lang.taxi.ImmutableEquality
import lang.taxi.accessors.Accessor
import lang.taxi.accessors.Argument
import lang.taxi.accessors.LiteralAccessor
import lang.taxi.expressions.Expression

/**
 * A set of fields with additional conditional mapping logic
 * applied
 */
data class ConditionalFieldSet(val fields: List<Field>, val expression: FieldSetExpression)

@Deprecated("Use expressions instead")
interface FieldSetExpression : TaxiStatementGenerator

@Deprecated("Use expressions instead")
data class CalculatedModelAttributeFieldSetExpression(
   val operand1: MemberTypeReferenceExpression,
   val operand2: MemberTypeReferenceExpression,
   val operator: FormulaOperator
) : FieldSetExpression {
   override fun asTaxi(): String = "(${operand1.asTaxi()} ${operator.symbol} ${operand2.asTaxi()})"
}

@Deprecated("Use expressions instead")
data class CalculatedFieldSetExpression(
   val operand1: FieldReferenceSelector,
   val operand2: FieldReferenceSelector,
   val operator: FormulaOperator
) : FieldSetExpression {
   override fun asTaxi(): String = "(${operand1.asTaxi()} ${operator.symbol} ${operand2.asTaxi()})"
}

data class WhenExpression(
   val selectorExpression: Expression,
   val cases: List<WhenCaseBlock>,
   override val returnType: Type,
   override val compilationUnits: List<CompilationUnit>
) : Expression() {
   // The selector plus, from every case, the match expression and any assignment
   // whose value is itself an expression (some assignments assign non-expression
   // accessors, which are skipped here). A qualifier reference can be nested in
   // any of these, so all of them must be reachable from a tree walk.
   override fun children(): List<Expression> = listOf(selectorExpression) +
      cases.flatMap { case ->
         listOf(case.matchExpression) + case.assignments.mapNotNull { it.assignment as? Expression }
      }
}


interface WhenSelectorExpression : TaxiStatementGenerator {
   val declaredType: Type
}

data class AccessorExpressionSelector(
   val accessor: Accessor,
   override val declaredType: Type
) : WhenSelectorExpression {
   override fun asTaxi(): String {
      TODO("Not yet implemented")
   }
}

/**
 * Expresses a type reference selector in the form of either:
 *
 * TypeA::TypeB
 * or
 * variableA::TypeB
 *
 * See also MemberAccessExpression, which models variableA.memberB
 * Suspect these two types can / should be merged
 */
data class MemberTypeReferenceExpression(
   val memberSource: QualifiedName,
   val targetType: Type,
   override val returnType: Type = targetType,
   /**
    * If the source has been resolved using a scoped argument,
    * this value is provided.
    */
   val argumentSelector: ArgumentSelector? = null,
   // If the source is a complex expression, use this.
   // TODO : Suspect that argumentSelector and sourceExpression
   // can be / should be collapsed
   val sourceExpression: Expression? = null,
   val compilationUnit: CompilationUnit,
) : TaxiStatementGenerator, Accessor, Expression() {
   override fun asTaxi(): String {
      return compilationUnit.source.content
   }

   override val compilationUnits: List<CompilationUnit>
      get() {
         return listOf(compilationUnit)
      }

   override fun children(): List<Expression> = listOfNotNull(sourceExpression)
}

@Deprecated("replaced by TypeExpression")
data class TypeReferenceSelector(val type: Type) : Accessor {
   init {
      error("Where is this still used?")
   }

   override val returnType: Type = type
}

// TODO : Can FieldReferenceSelector, ReferenceAssignment and ReferenceCaseMatchExpression all be merged?
// TODO : This will be replaced by ScopedReferenceSelector, which works for scopes not named "this" as well
data class FieldReferenceSelector(val fieldName: String, override val returnType: Type) : WhenSelectorExpression,
   Accessor {
   override val declaredType: Type = returnType

   companion object {
      fun fromField(field: Field): FieldReferenceSelector {
         return FieldReferenceSelector(field.name, field.type)
      }
   }

   override fun asTaxi(): String = "this.$fieldName"
}

// Probably deprecated, prefer MemberAccessExpression
data class ArgumentSelector(
   val scope: Argument,
   val selectors: List<FieldReferenceSelector>,
   override val compilationUnits: List<CompilationUnit>
): Accessor, WhenSelectorExpression, Expression() {
   override val declaredType: Type = selectors.lastOrNull()?.declaredType ?: scope.type
   override val returnType: Type = declaredType
   val path = selectors.joinToString(".") { it.fieldName }
   val scopeWithPath = listOf(scope.name, path).filter { it.isNotEmpty() }.joinToString(".")
   // Use scopeWithPath so a bare scope reference (no field selectors) renders as
   // `key`, not `key.` - the trailing dot is invalid taxi and breaks round-tripping
   // (eg a map key-name reference: `ProductName(Language = key)`).
   override fun asTaxi(): String = scopeWithPath

   private val equality = ImmutableEquality(this,
      ArgumentSelector::scope,
      ArgumentSelector::selectors)

   override fun hashCode(): Int =equality.hash()
   override fun equals(other: Any?): Boolean = equality.isEqualTo(other)
}

data class WhenCaseBlock(
   val matchExpression: Expression,
   val assignments: List<AssignmentExpression>
) : TaxiStatementGenerator {
   override fun asTaxi(): String {
      val assignmentStatement = if (assignments.size > 1) {
         """{
   ${assignments.joinToString("\n") { it.asTaxi() }}
         }""".trimMargin()
      } else assignments.first().asTaxi()
      return "${matchExpression.asTaxi()} -> $assignmentStatement"
   }

   fun getAssignmentFor(fieldName: String): FieldAssignmentExpression {
      return assignments
         .filterIsInstance<FieldAssignmentExpression>()
         .firstOrNull { it.fieldName == fieldName } ?: error("No assignment exists for field $fieldName")
   }

   /**
    * Expects that a single InlineAssignmentExpression is present,
    * and will error if not.
    */
   fun getSingleAssignment(): InlineAssignmentExpression {
      require(assignments.size == 1) { "Cannot call getSingleAssignment() when there are multiple assignments present.  You should call getAssignmentFor(..) instead" }
      require(assignments[0] is InlineAssignmentExpression) { "Expected single assignment to be an InlineAssignmentExpression, but found ${assignments[0]::class.simpleName}" }
      return assignments[0] as InlineAssignmentExpression
   }
}

sealed class AssignmentExpression : TaxiStatementGenerator {
   abstract val assignment: Accessor

   val returnType: Type
      get() {
         return assignment.returnType
      }
}

/**
 * An assignment for a specific field.
 * Used when mapping a when { } block for mulitple fields, to indicate which field is going to
 * be assigned
 */
data class FieldAssignmentExpression(val fieldName: String, override val assignment: Expression) :
   AssignmentExpression() {
   override fun asTaxi(): String = "$fieldName ${assignment.asTaxi()}"
}

/**
 * An assignment where the field is implied
 * Used when mapping a when block for a single field, and the field name is handled higher
 * in the AST.
 */
data class InlineAssignmentExpression(override val assignment: Accessor) : AssignmentExpression() {
   override fun asTaxi(): String {
      return if (assignment is TaxiStatementGenerator) {
         assignment.asTaxi()
      } else {
         "/* Taxi generation for type ${assignment::class.simpleName} not implemented */"
      }
   }
}

object ElseMatchExpression : Expression() {
   override fun asTaxi(): String = "else"
   override val compilationUnits: List<CompilationUnit>
      get() = emptyList()
   override val returnType: Type = PrimitiveType.ANY
}
