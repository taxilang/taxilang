package lang.taxi.query

import lang.taxi.accessors.ProjectionFunctionScope
import lang.taxi.mutations.Mutation
import lang.taxi.services.OperationScope
import lang.taxi.types.Annotatable
import lang.taxi.types.Annotation
import lang.taxi.types.ArrayType
import lang.taxi.types.Arrays
import lang.taxi.types.CompilationUnit
import lang.taxi.types.Compiled
import lang.taxi.types.Documented
import lang.taxi.types.ImportableToken
import lang.taxi.types.ObjectType
import lang.taxi.types.PrimitiveType
import lang.taxi.types.QualifiedName
import lang.taxi.types.Type


data class TaxiQlQuery(
   val name: QualifiedName,
   val statements: List<Statement>,
   val parameters: List<Parameter>,
   override val typeDoc: String?,
   override val annotations: List<Annotation>,
   override val compilationUnits: List<CompilationUnit>
) : Documented, Annotatable, Compiled, ImportableToken, HasReturnType {

   override val qualifiedName: String = name.parameterizedName

//   val typesToFind: List<DiscoveryType> = listOfNotNull(discoveryType)

   val source: TaxiQLQueryString = compilationUnits.joinToString("\n") { it.source.content }
   override val returnType: Type = statements.lastOrNull()?.returnType ?: PrimitiveType.VOID

   private val finalQueryStatement: QueryStatement? = statements
      .filterIsInstance<QueryStatement>()
      .lastOrNull()

   /**
    * Returns the final projected object type, if present.
    * Uses the last query statement.
    *
    * Convenience accessor for backwards compatibility,
    *
    * Consider accessing statements directly.
    */
   @Deprecated("Use statements")
   val projectedObjectType: ObjectType?
      get() {
         return finalQueryStatement?.projectedObjectType
      }

   /**
    * Convenience accessor provided for backwards
    * compatability.
    *
    * Honours previous behaviour, which is not neccessarily expected behaviour
    * in a multi-statement query.
    *
    * If the query contains a queryStatement, then returns the query mode of that query.
    * Otherwise, if there's a mutation, we use that.
    */
   @Deprecated("Use statements")
   val queryMode: QueryMode
      get() {
         val finalQueryDirective = finalQueryStatement?.directive
         if (finalQueryDirective != null) {
            return finalQueryDirective
         }
         val finalStatement = statements.lastOrNull()
            ?: return QueryMode.FIND_ALL// Default, as per legacy impl.
         return when (finalStatement) {
            is QueryStatement -> finalStatement.directive
            is Mutation -> QueryMode.MUTATE
            else -> QueryMode.FIND_ALL // Legacy impl.
         }
      }

   @Deprecated(
      "Only single discovery types are supported. Use discoveryType instead.",
      replaceWith = ReplaceWith("discoveryType")
   )
      /**
       * Convenience for backwards compatibility
       */
   val typesToFind: List<DiscoveryType>
      get() {
         return finalQueryStatement
            ?.discoveryType?.let { listOf(it) }
            ?: emptyList()
      }

   /**
    * Convenience for backwards compatibility.
    * Uses the final query statement.
    * Callers should migrate to using statements
    */
   @Deprecated("Use statements")
   val discoveryType: DiscoveryType?
      get() = finalQueryStatement?.discoveryType

   val facts: List<Variable>
      get() = statements.variablesInScope()


   /**
    * Convenience for backwards compatibility.
    * Returns the scoped variables from the final query statement.
    * Callers should migrate to using statements.
    */
   @Deprecated("Use statements")
   val projectionScopeVars: List<ProjectionFunctionScope>
      get() {
         return finalQueryStatement?.projectionScopeVars
            ?: emptyList()
      }

   /**
    * Convenience for backwards compatibility.
    * Returns the service restrictions from the final query statement.
    * Callers should migrate to using statements.
    */
   @Deprecated("Use statements")
   val serviceRestrictions: ServiceRestrictions
      get() {
         return finalQueryStatement?.serviceRestrictions ?: ServiceRestrictions.EMPTY
      }

   /**
    * Convenience for backwards compatibility.
    * Returns the final mutation
    * Callers should migrate to using statements.
    */
   @Deprecated("Use statements")
   val mutation:Mutation?
      get() = statements
         .filterIsInstance<Mutation>().lastOrNull()

   /**
    * Convenience for backwards compatibility.
    * Returns the projected type from the final query statement
    * Callers should migrate to using statements.
    */
   @Deprecated("Use statements")
   val projectedType:Type?
      get() = finalQueryStatement?.projectedType

}
