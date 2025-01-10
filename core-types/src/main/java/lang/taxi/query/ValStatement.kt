package lang.taxi.query

import lang.taxi.types.CompilationUnit
import lang.taxi.types.Type

/**
 * Experimental.
 * A statement declaring a single variable
 *
 * val foo:Foo = 'Hello'
 *
 * Exists as an alternative (and possible future successor) to given blocks
 */
data class ValStatement(
   val variable: Variable,
   override val compilationUnits: List<CompilationUnit>
) : Statement, VariableScope {
   override val returnType: Type = variable.type

   override val variables: List<Variable> = listOf(variable)
}
