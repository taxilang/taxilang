package lang.taxi.types

import arrow.core.Either
import lang.taxi.ImmutableEquality
import lang.taxi.ontology.Relationship

/**
 * A member of a concept.  Members are types, not named fields.
 *
 * Cardinality is described the same way as for fields and parameters:
 * `T[]` is held as an [ArrayType], and `T?` sets [nullable].
 */
data class ConceptMember(
   val type: Type,
   val nullable: Boolean = false,
   override val typeDoc: String? = null,
   override val annotations: List<Annotation> = emptyList()
) : Annotatable, Documented

/**
 * A member of a concept that narrows a relationship's target.  eg: `hasIssuer -> BondIssuer`
 * Narrowing a relationship also makes the concept take part in it.
 *
 * The target type and its cardinality are described the same way as a [ConceptMember].
 */
data class ConceptRestriction(
   val relationship: Relationship,
   val targetType: Type,
   val nullable: Boolean = false,
   override val typeDoc: String? = null,
   override val annotations: List<Annotation> = emptyList()
) : Annotatable, Documented {
   val relationshipName: QualifiedName
      get() = relationship.toQualifiedName()
}

/**
 * A relationship a concept lists in its body without narrowing it.  eg: `isIssuedBy`
 * It says the concept takes part in the relationship, with the relationship's own target.
 * It isn't a member: a model that satisfies the concept doesn't need to hold the relationship.
 */
data class ConceptParticipation(
   val relationship: Relationship,
   override val typeDoc: String? = null,
   override val annotations: List<Annotation> = emptyList()
) : Annotatable, Documented {
   val relationshipName: QualifiedName
      get() = relationship.toQualifiedName()
}

/**
 * A field's declared `satisfies` binding.
 * Bindings are compared by the names they refer to, not their source location.
 */
sealed class MemberBinding : TokenDefinition {
   protected abstract val signature: List<String>

   override fun equals(other: Any?): Boolean {
      return other is MemberBinding && other::class == this::class && other.signature == this.signature
   }

   override fun hashCode(): Int = signature.hashCode()
}

/**
 * Binds a field to a member of a concept, choosing it over any other field that could provide the member.
 * eg: `primary: EmailAddress satisfies Person::EmailAddress`
 *
 * [memberType] is the member's type as written after `::`.
 */
class ConceptMemberBinding(
   val concept: Concept,
   val memberType: Type,
   override val compilationUnit: CompilationUnit
) : MemberBinding() {
   override val signature = listOf(concept.qualifiedName, memberType.toQualifiedName().parameterizedName)
   override fun toString(): String = "${concept.qualifiedName}::${memberType.toQualifiedName().parameterizedName}"
}

/**
 * Binds a field to the target end of a relationship the model satisfies.
 * eg: `employer: Employer? satisfies worksFor`
 */
class RelationshipBinding(
   val relationship: Relationship,
   override val compilationUnit: CompilationUnit
) : MemberBinding() {
   override val signature = listOf(relationship.qualifiedName)
   override fun toString(): String = relationship.qualifiedName
}

data class ConceptDefinition(
   val members: List<ConceptMember> = emptyList(),
   val restrictions: List<ConceptRestriction> = emptyList(),
   val inheritsFrom: List<Concept> = emptyList(),
   val participations: List<ConceptParticipation> = emptyList(),
   override val annotations: List<Annotation> = emptyList(),
   override val typeDoc: String? = null,
   override val compilationUnit: CompilationUnit
) : TypeDefinition, Annotatable, Documented {
   // Concepts can refer to each other (as members, parents or restriction targets),
   // so compare by name, rather than by the referenced concepts themselves.
   private val memberSignatures = members.map { Triple(it.type.toQualifiedName().parameterizedName, it.nullable, it.typeDoc) }
   private val restrictionSignatures = restrictions.map {
      listOf(it.relationshipName.parameterizedName, it.targetType.toQualifiedName().parameterizedName, it.nullable)
   }
   private val inheritedConceptNames = inheritsFrom.map { it.qualifiedName }
   private val participationSignatures = participations.map { it.relationshipName.parameterizedName to it.typeDoc }

   private val equality = ImmutableEquality(
      this,
      ConceptDefinition::memberSignatures,
      ConceptDefinition::restrictionSignatures,
      ConceptDefinition::inheritedConceptNames,
      ConceptDefinition::participationSignatures,
      ConceptDefinition::annotations,
      ConceptDefinition::typeDoc
   )

   override fun equals(other: Any?) = equality.isEqualTo(other)
   override fun hashCode(): Int = equality.hash()
}

/**
 * A concept names a set of things that belong together, without saying how they're structured.
 *
 * Concepts are types, so they can be referenced anywhere a type can.  However, they're never
 * a supertype of a model: models satisfy concepts, they don't inherit from them.
 * A concept's [inheritsFrom] only ever holds other concepts.
 */
data class Concept(
   override val qualifiedName: String,
   override var definition: ConceptDefinition?
) : UserType<ConceptDefinition, Nothing>, Annotatable, Documented {
   companion object {
      fun undefined(name: String): Concept {
         return Concept(name, definition = null)
      }
   }

   private val wrapper = LazyLoadingWrapper(this)

   override val extensions: List<Nothing> = emptyList()
   override fun addExtension(extension: Nothing): Either<ErrorMessage, Nothing> {
      error("Concepts cannot be extended")
   }

   val members: List<ConceptMember>
      get() = definition?.members ?: emptyList()

   val restrictions: List<ConceptRestriction>
      get() = definition?.restrictions ?: emptyList()

   /**
    * The relationships this concept lists in its body without narrowing them.  eg: `isIssuedBy`
    */
   val participations: List<ConceptParticipation>
      get() = definition?.participations ?: emptyList()

   override val annotations: List<Annotation>
      get() = definition?.annotations ?: emptyList()

   override val typeDoc: String?
      get() = definition?.typeDoc

   /**
    * The parent concepts.  A concept with no parents inherits from nothing - not even Any -
    * so concepts never appear when walking the inheritance of other types.
    */
   override val inheritsFrom: List<Concept>
      get() = definition?.inheritsFrom ?: emptyList()

   override val allInheritedTypes: Set<Type>
      get() = if (isDefined) wrapper.allInheritedTypes else emptySet()

   override val isScalar: Boolean = false
   override val basePrimitive: PrimitiveType? = null

   @Deprecated("Everything now inherits from Any (previously that wasn't true). Consider using isScalar if that's really want you want to know")
   override val inheritsFromPrimitive: Boolean = false
   override val format: List<String>? = null
   override val offset: Int? = null
   override val formatAndZoneOffset: FormatsAndZoneOffset? = null

   override val definitionHash: String?
      get() = if (isDefined) wrapper.definitionHash else null

   /**
    * The types this concept refers to directly: its parents, member types and restriction targets.
    */
   override val referencedTypes: List<Type>
      get() {
         val definition = this.definition ?: return emptyList()
         val memberTypes = definition.members.map { Arrays.unwrapPossibleArrayType(it.type) }
         val restrictionTypes = definition.restrictions.map { Arrays.unwrapPossibleArrayType(it.targetType) }
         return (definition.inheritsFrom + memberTypes + restrictionTypes)
            .filterIsInstance<UserType<*, *>>()
            .filter { it.qualifiedName != this.qualifiedName }
            .distinct()
      }

   override val typeKind: TypeKind = TypeKind.Concept
}
