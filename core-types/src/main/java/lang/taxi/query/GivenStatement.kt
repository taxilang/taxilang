package lang.taxi.query

import lang.taxi.types.CompilationUnit
import lang.taxi.types.PrimitiveType
import lang.taxi.types.Type

/**
 * A given block in a query.
 * given { a:Foo = 'Something' }
 *
 * May contain multiple variable declarations.
 * The return type is the type of the last variable declaration.
 */
data class GivenStatement(
   override val variables: List<Variable>,
   override val compilationUnits: List<CompilationUnit>
) : Statement, VariableScope {
   override val returnType: Type = variables.lastOrNull()?.type ?: PrimitiveType.VOID
}
