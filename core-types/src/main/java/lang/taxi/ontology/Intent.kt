package lang.taxi.ontology

import lang.taxi.ImmutableEquality
import lang.taxi.services.OperationContract
import lang.taxi.services.OperationScope
import lang.taxi.services.Parameter
import lang.taxi.types.Annotatable
import lang.taxi.types.Annotation
import lang.taxi.types.CompilationUnit
import lang.taxi.types.Compiled
import lang.taxi.types.DefinableToken
import lang.taxi.types.Documented
import lang.taxi.types.ImportableToken
import lang.taxi.types.Named
import lang.taxi.types.TokenDefinition
import lang.taxi.types.Type

class IntentDefinition(
   /**
    * The scope (read or write) the intent was declared with, or null if none was declared.
    */
   val scope: OperationScope?,
   val parameters: List<Parameter>,
   /**
    * The type the intent returns, or null if it doesn't return anything.
    */
   val returnType: Type?,
   val contract: OperationContract?,
   override val annotations: List<Annotation> = emptyList(),
   override val typeDoc: String? = null,
   override val compilationUnit: CompilationUnit
) : TokenDefinition, Documented, Annotatable {
   private val equality = ImmutableEquality(
      this,
      IntentDefinition::scope,
      IntentDefinition::parameters,
      IntentDefinition::returnType,
      IntentDefinition::contract,
      IntentDefinition::annotations,
      IntentDefinition::typeDoc
   )

   override fun equals(other: Any?) = equality.isEqualTo(other)
   override fun hashCode(): Int = equality.hash()
}

/**
 * An intent names an action, independent of the operations that perform it.
 * It looks like an operation signature without a service.
 * eg: `write intent Purchase(request: ProductRequest): PurchaseConfirmation`
 *
 * Intents are not types.
 */
data class Intent(
   override val qualifiedName: String,
   override var definition: IntentDefinition?
) : Named, Compiled, ImportableToken, DefinableToken<IntentDefinition>, Documented, Annotatable {
   companion object {
      fun undefined(name: String): Intent {
         return Intent(name, definition = null)
      }
   }

   override val compilationUnits: List<CompilationUnit>
      get() = listOfNotNull(definition?.compilationUnit)

   val scope: OperationScope?
      get() = definition?.scope

   val parameters: List<Parameter>
      get() = definition?.parameters ?: emptyList()

   val returnType: Type?
      get() = definition?.returnType

   val contract: OperationContract?
      get() = definition?.contract

   override val annotations: List<Annotation>
      get() = definition?.annotations ?: emptyList()

   override val typeDoc: String?
      get() = definition?.typeDoc
}
