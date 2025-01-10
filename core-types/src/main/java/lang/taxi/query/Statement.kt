package lang.taxi.query

import lang.taxi.types.Arrays
import lang.taxi.types.Compiled
import lang.taxi.types.Type

/**
 * A statement is a part of a query - a find, or a mutation
 */
interface Statement : Compiled, HasReturnType {

}

interface HasReturnType {
   val returnType: Type

   /**
    * If the return type is a collection, returns
    * the member type.  Otherwise the actual return type is returned.
    */
   val unwrappedReturnType: Type
      get() {
         return Arrays.unwrapPossibleArrayType(returnType)
      }
}

interface VariableScope {
   val variables: List<Variable>
}

fun List<Statement>.variablesInScope(): List<Variable> {
   return this.filterIsInstance<VariableScope>()
      .flatMap { it.variables }
}
