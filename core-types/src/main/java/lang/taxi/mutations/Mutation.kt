package lang.taxi.mutations

import lang.taxi.query.Statement
import lang.taxi.services.Operation
import lang.taxi.services.Service
import lang.taxi.types.CompilationUnit
import lang.taxi.types.Compiled
import lang.taxi.types.Type

data class Mutation(
   val service: Service,
   val operation: Operation,
   override val compilationUnits: List<CompilationUnit>
) : Compiled, Statement {
   override val returnType: Type = operation.returnType
}
