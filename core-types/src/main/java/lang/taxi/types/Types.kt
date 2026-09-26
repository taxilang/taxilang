package lang.taxi.types

import arrow.core.Either
import com.google.common.hash.Hasher
import com.google.common.hash.Hashing
import org.slf4j.Logger
import org.slf4j.LoggerFactory


class LazyLoadingWrapper(private val type: Type) {
   companion object {
      val log: Logger = LoggerFactory.getLogger(LazyLoadingWrapper::class.java)
   }

   private val types by lazy { type.allInheritedTypes + type }

   val allInheritedTypes: Set<Type>
      by lazy { type.getInheritanceGraph() }

   @Deprecated("Everything inherits from Any, so this isn't useful anymore. Have modified for backwards compatibility")
   val inheritsFromPrimitive: Boolean
      by lazy { basePrimitive != null && basePrimitive != PrimitiveType.ANY }

   val baseEnum: EnumType? by lazy {
      if (type !is EnumType) {
         null
      }

      // Look at the full inheritence graph.
      // The base enum is the enum that inherits from a Primtive type (normally string)
      val baseEnums = type.allInheritedTypes.filterIsInstance<EnumType>()
         .filter { it.inheritsFrom.any { baseEnumInheritsFrom -> PrimitiveType.isPrimitiveType(baseEnumInheritsFrom) } }

      when (baseEnums.size) {
         0 -> type as EnumType
         1 -> baseEnums.first()
         else -> error("Inheriting from multiple enums isn't supported, and technically shouldn't be possible: ${type.qualifiedName}\"")
      }

   }


   @Deprecated("Use isAssignable to determine assignability")
   val basePrimitive: PrimitiveType?
      by lazy {
         PrimitiveType.mostSpecificPrimitive(types)
//         val primitives = types.filter { it is PrimitiveType || it is EnumType }
//            .filter { it.inheritsFrom.isEmpty() }
//         when {
//            primitives.isEmpty() -> null
//            primitives.size == 1 -> {
//               val baseType = primitives.first()
//               if (baseType is PrimitiveType) {
//                  baseType
//               } else {
//                  // We can revisit this later if neccessary.
//                  require(baseType is EnumType) { "Expected baseType to be EnumType" }
//                  PrimitiveType.STRING
//               }
//            }
//            else -> error("Type ${type.qualifiedName} inherits from multiple primitives: ${primitives.joinToString { type.qualifiedName }}")
//         }
      }

   val definitionHash: String by lazy {
      val hasher = Hashing.sha256().newHasher()
      //println("============= ${this.type.qualifiedName} hash debug ==============")// comments kept on purpose, useful when debugging issues
      computeTypeHash(hasher, type)
      hasher.hash().toString().substring(0, 6)
   }

   /**
    * [typesBeingHashed] holds the types further up the current chain of references.
    * Types can refer back to themselves (eg: a model with a field of its own type, or two concepts that are
    * members of each other), so a type already being hashed is skipped, rather than recursing forever.
    * Only types on the current chain are skipped, so a type referenced twice without a cycle is hashed twice, as before.
    */
   private fun computeTypeHash(hasher: Hasher, type: Type, typesBeingHashed: MutableSet<String> = mutableSetOf()) {
      if (!typesBeingHashed.add(type.qualifiedName)) {
         return
      }
      detectHashCollision(type.compilationUnits)

      // include sources
      type.compilationUnits
         .sortedBy { it.source.content.hashCode() }
         .forEach {
            hasher.putUnencodedChars(it.source.content)
            //println("CompilationUnit:(hc:${it.source.content.hashCode()}) ${it.source.normalizedSourceName} #${it.source.hashCode()} -> ${type.qualifiedName}: ${it.source.content}")
         }

      when (type) {
         is UserType<*, *> -> {
            // changing referenced type changes hash
            type.referencedTypes
               .sortedBy { it.qualifiedName }
               .forEach {
                  //println("Reference: ${type.qualifiedName} ---> ${it.qualifiedName}")
                  computeTypeHash(hasher, it, typesBeingHashed)
               }

            detectHashCollision(type.extensions.map { it.compilationUnit })

            // changing extensions changes hash
            type.extensions
               .sortedBy { it.compilationUnit.source.content.hashCode() }
               .forEach {
                  hasher.putUnencodedChars(it.compilationUnit.source.content)
                  //println("Extension:(hc:${it.compilationUnit.source.content.hashCode()}) ${it.compilationUnit.source.normalizedSourceName} #${it.compilationUnit.source.hashCode()}: ${it.compilationUnit.source.content}")
               }
         }
      }
      typesBeingHashed.remove(type.qualifiedName)
   }

   private fun detectHashCollision(compilationUnits: List<CompilationUnit>) {
      if (!TaxiCoreDebugOptions.checkForTypeHashClashes) {
         return
      }
      val sourcesWithHashCollision = compilationUnits
         .groupBy { it.source.hashCode() }
         .filter { it.value.size > 1 }
         .flatMap { it.value }
         .map { it.source.normalizedSourceName }

      if (sourcesWithHashCollision.isNotEmpty()) {
         log.warn(
            ("There's a hash clash in the underlying sources $sourcesWithHashCollision " +
               "This will generate indeterminate behaviour that can re-trigger recompilation of sources, lost nights, and torn hair. " +
               "You shouldn't ignore this!")
         )
      }
   }

}

interface ImportableToken : Named, Compiled

/**
 * Models and Types will diverge eventually.
 * For now, they're analogous from the compiler's perspective.  But
 * adding an alias to improve documentation of code
 */
typealias Model = Type

// This should become deprecated when Types and Models are differnt things
enum class TypeKind {
   Type,
   Model,

   /**
    * A concept.  Concepts are only ever declared with the `concept` keyword,
    * so they're never returned from [fromSymbol].
    */
   Concept;

   companion object {
      fun fromSymbol(symbol: String): TypeKind {
         return when (symbol) {
            "model" -> Model
            "type" -> Type
            else -> error("Expected either model or type, got $symbol")
         }
      }
   }
}

interface Type : Formattable, Named, Compiled, ImportableToken, Documented, Annotatable {
   val inheritsFrom: List<Type>

   val allInheritedTypes: Set<Type>

   @Deprecated("Everything now inherits from Any (previously that wasn't true). Consider using isScalar if that's really want you want to know")
   val inheritsFromPrimitive: Boolean

   val basePrimitive: PrimitiveType?

   val definitionHash: String?

   val isScalar: Boolean
      get() = false

   val anonymous: Boolean
      get() = false

   val typeKind: TypeKind?

   fun getInheritanceGraph(typesToExclude: Set<Type> = emptySet()): Set<Type> {
      val allExcludedTypes: Set<Type> = typesToExclude + setOf(this)
      val aliasType = if (this is TypeAlias) {
         this.aliasType!!
      } else {
         null
      }
      return (this.inheritsFrom + aliasType)
         .filterNotNull()
         .flatMap { type ->
            // Include aliases if this is a TypeAlias
            if (type is TypeAlias) {
               listOf(type, type.aliasType!!)
            } else {
               listOf(type)
            }
         }
         .flatMap { inheritedType ->
            if (!typesToExclude.contains(inheritedType))
               setOf(inheritedType) + inheritedType.getInheritanceGraph(allExcludedTypes)
            else emptySet<Type>()
         }.toSet()
   }

   fun isAssignableTo(
      assignmentTargetType: Type,
      considerTypeParameters: Boolean = true,
      typeChecker: TypeChecker = TypeChecker.DEFAULT,
      permitStructurallyCompatible: Boolean = true,
   ): Boolean {
      return typeChecker.isAssignableTo(this, assignmentTargetType, considerTypeParameters, permitStructurallyCompatible)
   }

   fun isAssignableOrErrors(
      assignmentTargetType: Type,
      considerTypeParameters: Boolean = true,
      typeChecker: TypeChecker = TypeChecker.DEFAULT,
      permitStructurallyCompatible: Boolean = true,
   ):Either<String,Boolean> {
      return typeChecker.isAssignableOrErrors(this, assignmentTargetType, considerTypeParameters, permitStructurallyCompatible)
   }

   fun resolveAliases(): Type {
      return TypeAlias.underlyingType(this)
   }

   fun resolvesSameAs(
      other: Type,
      considerTypeParameters: Boolean = true,
      typeChecker: TypeChecker = TypeChecker.DEFAULT
   ): Boolean {
      return typeChecker.resolvesSameAs(this, other, considerTypeParameters)
   }

   fun typeParameters(): List<Type> {
      return when (this) {
         is GenericType -> this.parameters
         else -> emptyList()
      }
   }

   fun inheritsFrom(other: Type, considerTypeParameters: Boolean = true): Boolean {
      if (this.resolvesSameAs(other)) {
         return true
      }
      val unaliasedOther = other.resolveAliases()
      this.inheritsFrom
      return (this.allInheritedTypes + this).any { inheritedType ->
         val unaliasedInheritedType = inheritedType.resolveAliases()
         unaliasedInheritedType.resolvesSameAs(unaliasedOther, considerTypeParameters)
      }
   }
}

interface TokenDefinition {
   val compilationUnit: CompilationUnit
}

interface TypeDefinition : TokenDefinition {

}

interface Documented {
   val typeDoc: String?

   companion object {
      fun typeDoc(sources: List<Documented?>): String? {
         return sources.filterNotNull().typeDoc()
      }
   }

}


/**
 * A type that can be declared by users explicity.
 * eg:  Object type, Enum type.
 * ArrayType is excluded (as arrays are primitive, and the inner
 * type will be a UserType)
 */
interface UserType<TDef : TypeDefinition, TExt : TypeDefinition> : Type, DefinableToken<TDef> {

   val extensions: List<TExt>

   fun addExtension(extension: TExt): Either<ErrorMessage, TExt>


   override val compilationUnits: List<CompilationUnit>
      get() = (this.extensions.map { it.compilationUnit } + this.definition?.compilationUnit).filterNotNull()

   /**
    * A list of all the other types this UserType makes reference to.
    * Used when importing this type, to ensure the full catalogue of types is imported
    */
   val referencedTypes: List<Type>
}

interface DefinableToken<TDef : TokenDefinition> : ImportableToken {
   var definition: TDef?

   val isDefined: Boolean
      get() {
         return this.definition != null
      }

   val isUnderConstruction: Boolean
      get() {
         if (this.definition == null) return true
         val definition = this.definition
         return definition is ObjectTypeDefinition && definition.definitionUnderConstruction
      }
}


fun List<Documented>.typeDoc(): String? {
   return this.mapNotNull { it.typeDoc }.joinToString("\n")
}


