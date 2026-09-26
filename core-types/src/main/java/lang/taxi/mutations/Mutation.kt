package lang.taxi.mutations

import lang.taxi.accessors.ProjectionFunctionScope
import lang.taxi.ontology.Intent
import lang.taxi.services.Operation
import lang.taxi.services.Service
import lang.taxi.types.CompilationUnit
import lang.taxi.types.Compiled
import lang.taxi.types.Type

/**
 * A `call` statement: the operation to invoke, and what to project its result to.
 *
 * [intent] is set when the query called an intent (`call Purchase`) rather than an operation.
 * The compiler has chosen the one operation that satisfies it, so the call runs as if that operation
 * had been named.  The intent is kept so that its contract can be applied to the response.
 */
data class Mutation(
   val service: Service,
   val operation: Operation,
   val projectedType: Pair<Type, List<ProjectionFunctionScope>>?,
   override val compilationUnits: List<CompilationUnit>,
   val intent: Intent? = null
) : Compiled
