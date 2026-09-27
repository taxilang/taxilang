package lang.taxi.compiler.ontology

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import lang.taxi.CompilationError
import lang.taxi.ErrorCodes
import lang.taxi.Errors
import lang.taxi.accessors.Argument
import lang.taxi.expressions.Expression
import lang.taxi.expressions.OperatorExpression
import lang.taxi.expressions.TypeExpression
import lang.taxi.ontology.Satisfaction
import lang.taxi.services.operations.constraints.Constraint
import lang.taxi.services.operations.constraints.ExpressionConstraint
import lang.taxi.toCompilationUnit
import lang.taxi.types.Arrays
import lang.taxi.types.Concept
import lang.taxi.types.EnumType
import lang.taxi.types.Type
import org.antlr.v4.runtime.ParserRuleContext

/**
 * Concepts can't be created, so they can't be used anywhere a value would need to be built -
 * eg., as a field type, a parameter type or a return type of an operation.
 *
 * Returns the type unchanged if it isn't a concept (or an array of a concept), otherwise an error.
 * Aliases are followed, so with `type alias P as Person`, using `P` or `P[]` is an error too.
 * Declaring the alias itself is fine.
 *
 * [usage] describes where the type was used, and is included in the error - eg: "a model field type"
 */
internal fun requireNotConcept(
   type: Type,
   context: ParserRuleContext,
   usage: String
): Either<List<CompilationError>, Type> {
   val concept = elementType(type) as? Concept ?: return type.right()
   return listOf(Errors.conceptNotConstructible(concept.qualifiedName, usage, context.toCompilationUnit())).left()
}

/**
 * Concept members, relationship ends and intent inputs and outputs describe data
 * without saying how it's structured, so only scalar types, enums and concepts are permitted.
 * Arrays of these are also permitted.
 */
internal fun isScalarEnumOrConcept(type: Type): Boolean {
   val memberType = elementType(type)
   return memberType is Concept || memberType is EnumType || memberType.isScalar
}

/**
 * The type with aliases followed and any array removed.
 * eg: `Person`, `Person[]`, `P` and `P[]` (where `type alias P as Person`) all give `Person`.
 * So does an alias to an array, like `type alias People as Person[]`.
 */
private fun elementType(type: Type): Type {
   return Arrays.unwrapPossibleArrayType(type.resolveAliases()).resolveAliases()
}

/**
 * Criteria on a concept - eg: `find { Person(FirstName == 'Jane') }` - can refer to the concept's members,
 * and to values in scope, such as facts from a given clause.
 * Returns an error for each other type the criteria refer to.
 */
internal fun checkCriteriaOnConcept(
   type: Type,
   constraints: List<Constraint>,
   scopes: List<Argument>,
   ontology: Satisfaction,
   context: ParserRuleContext
): List<CompilationError> {
   val concept = Arrays.unwrapPossibleArrayType(type) as? Concept ?: return emptyList()
   val members = ontology.effectiveMembers(concept).members
   fun referencedTypes(expression: Expression): List<Type> = when (expression) {
      is OperatorExpression -> referencedTypes(expression.lhs) + referencedTypes(expression.rhs)
      is TypeExpression -> listOf(expression.type)
      else -> emptyList()
   }
   return constraints
      .filterIsInstance<ExpressionConstraint>()
      .flatMap { referencedTypes(it.expression) }
      .filterNot { referenced -> members.any { member -> member.type.isAssignableTo(referenced) } }
      .filterNot { referenced -> scopes.any { scope -> scope.type.isAssignableTo(referenced) } }
      .distinctBy { it.qualifiedName }
      .map { referenced ->
         Errors.withCode(
            ErrorCodes.CONCEPT_MEMBER_NOT_FOUND,
            "${referenced.toQualifiedName().parameterizedName} is not a member of ${concept.qualifiedName}, so it can't be used in criteria on it. Available members are: ${members.joinToString()}",
            context.toCompilationUnit()
         )
      }
}
