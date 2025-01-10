package lang.taxi.query

import lang.taxi.accessors.ProjectionFunctionScope
import lang.taxi.types.ArrayType
import lang.taxi.types.CompilationUnit
import lang.taxi.types.ObjectType
import lang.taxi.types.Type

data class QueryStatement(
   val directive: QueryMode,
   val discoveryType: DiscoveryType,
   val projectedType: Type?,
   val projectionScopeVars: List<ProjectionFunctionScope>,
   val serviceRestrictions: ServiceRestrictions = ServiceRestrictions.EMPTY,
   override val compilationUnits: List<CompilationUnit>,

) : Statement {
   override val returnType: Type
      get() {
         return when {
            projectedObjectType != null -> projectedObjectType!!
            else -> discoveryType.expression.returnType
         }
      }


   val projectedObjectType: ObjectType?
      get() {
         return when (projectedType) {
            null -> null
            is ArrayType -> projectedType.type as ObjectType
            is ObjectType -> projectedType
            else -> {
               error("Cannot cast ${projectedType::class.simpleName} to ObjectType")
            }
         }
      }
}
