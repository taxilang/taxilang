package lang.taxi.services

import lang.taxi.ImmutableEquality
import lang.taxi.generics.TypeArgumentResolver
import lang.taxi.ontology.Intent
import lang.taxi.types.Annotatable
import lang.taxi.types.Annotation
import lang.taxi.types.CompilationUnit
import lang.taxi.types.Compiled
import lang.taxi.types.Documented
import lang.taxi.types.Type
import lang.taxi.types.TypeArgument

data class Operation(
   override val name: String,
   // this used to be a string, but not sure what the use
   // case is for this to be
   val scope: OperationScope = OperationScope.READ_ONLY,
   override val annotations: List<Annotation>,
   override val parameters: List<Parameter>,
   override val returnType: Type,
   override val compilationUnits: List<CompilationUnit>,
   val contract: OperationContract? = null,
   override val typeDoc: String? = null,
   /**
    * The intents this operation declares it satisfies, in the order they were written.
    * eg: `write operation doPurchase(...): PurchaseResponse satisfies Purchase` holds the Purchase intent.
    *
    * This is only what was declared.  Whether the operation actually satisfies an intent is decided by
    * [lang.taxi.ontology.Satisfaction.intentSatisfactionOf].
    */
   val satisfiedIntents: List<Intent> = emptyList(),
   /**
    * The type arguments of a generic operation, where the caller supplies the types.
    * eg: `operation <T> sendToLlm(prompt: Prompt): T` holds T.
    */
   val typeArguments: List<TypeArgument> = emptyList()
) : ServiceMember, Annotatable, Compiled, Documented {
   private val equality = ImmutableEquality(
      this,
      Operation::name,
      Operation::annotations,
      Operation::parameters,
      Operation::returnType,
      Operation::contract,
      Operation::satisfiedIntentNames,
      Operation::typeArguments
   )

   // Compare by name, as a model does with the concepts it satisfies, so comparing operations doesn't compare whole intents
   private val satisfiedIntentNames = satisfiedIntents.map { it.qualifiedName }

   override fun equals(other: Any?) = equality.isEqualTo(other)
   override fun hashCode(): Int = equality.hash()

   /**
    * This operation, with its type arguments replaced by the types a caller supplied.
    * eg: calling `sendToLlm<Stock[]>(...)` gives an operation that returns Stock[].
    *
    * The result keeps [typeArguments], so it is still known to be a call to a generic operation.
    */
   fun withTypeArguments(types: List<Type>): Operation {
      require(types.size == typeArguments.size) { "Operation $name takes ${typeArguments.size} type arguments, but ${types.size} were provided" }
      val resolved = typeArguments.zip(types).toMap()
      return copy(
         parameters = TypeArgumentResolver.replaceTypeArguments(parameters, resolved),
         returnType = TypeArgumentResolver.replaceType(returnType, resolved),
         contract = contract?.copy(returnType = TypeArgumentResolver.replaceType(contract.returnType, resolved))
      )
   }
}

enum class OperationScope(val token: String, val isDefault: Boolean = false) {
   READ_ONLY("read", isDefault = true),
   MUTATION("write");

   companion object {
      fun forToken(tokenValue: String?): OperationScope {
         if (tokenValue == null) return READ_ONLY
         return values().firstOrNull { it.token == tokenValue } ?: error("Unknown scope $tokenValue")
      }
   }
}
