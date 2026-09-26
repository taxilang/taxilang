package lang.taxi.compiler.ontology

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import lang.taxi.CompilationError
import lang.taxi.Errors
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
 *
 * [usage] describes where the type was used, and is included in the error - eg: "a model field type"
 */
internal fun requireNotConcept(
   type: Type,
   context: ParserRuleContext,
   usage: String
): Either<List<CompilationError>, Type> {
   val concept = Arrays.unwrapPossibleArrayType(type) as? Concept ?: return type.right()
   return listOf(Errors.conceptNotConstructible(concept.qualifiedName, usage, context.toCompilationUnit())).left()
}

/**
 * Concept members, relationship ends and intent inputs and outputs describe data
 * without saying how it's structured, so only scalar types, enums and concepts are permitted.
 * Arrays of these are also permitted.
 */
internal fun isScalarEnumOrConcept(type: Type): Boolean {
   val memberType = Arrays.unwrapPossibleArrayType(type).resolveAliases()
   return memberType is Concept || memberType is EnumType || memberType.isScalar
}
