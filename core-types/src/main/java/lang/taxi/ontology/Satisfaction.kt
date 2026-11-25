package lang.taxi.ontology

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import lang.taxi.services.Operation
import lang.taxi.services.OperationScope
import lang.taxi.services.Parameter
import lang.taxi.services.Service
import lang.taxi.types.ArrayType
import lang.taxi.types.Arrays
import lang.taxi.types.BuiltInTypes
import lang.taxi.types.Concept
import lang.taxi.types.ConceptMemberBinding
import lang.taxi.types.FieldReference
import lang.taxi.types.MemberBinding
import lang.taxi.types.Modifier
import lang.taxi.types.ObjectType
import lang.taxi.types.PrimitiveType
import lang.taxi.types.RelationshipBinding
import lang.taxi.types.Type
import lang.taxi.types.annotation
import java.util.concurrent.ConcurrentHashMap

/**
 * How many values a concept member holds: `T`, `T?` or `T[]`.
 * Ordered from narrowest to widest.
 */
enum class Cardinality(private val suffix: String, val description: String) {
   One("", "exactly one"),
   ZeroOrOne("?", "zero or one"),
   Many("[]", "one or more, gathered");

   fun isWiderThan(other: Cardinality): Boolean = this.ordinal > other.ordinal

   /**
    * Writes the type with this cardinality, as it would appear in a schema.  eg: `EmailAddress?`
    */
   fun describe(type: Type): String = type.toQualifiedName().shortDisplayName + suffix

   /**
    * Why a value with the [provided] cardinality can't be used where this cardinality is needed, or null if it can.
    *
    * - `T` needs a single value that is always present.
    * - `T?` needs a single value, which may be absent.
    * - `T[]` gathers values of any cardinality.  When [collectionOnly] is true, it needs a collection.
    */
   fun rejects(provided: Cardinality, collectionOnly: Boolean): RejectionReason? {
      return when (this) {
         One -> when (provided) {
            Many -> RejectionReason.ThroughCollection
            ZeroOrOne -> RejectionReason.Optional
            One -> null
         }

         ZeroOrOne -> if (provided == Many) RejectionReason.ThroughCollection else null
         Many -> if (collectionOnly && provided != Many) RejectionReason.NotACollection else null
      }
   }

   companion object {
      /**
       * The cardinality of the value at the end of a field path: many if the path goes through a collection,
       * otherwise zero or one if the last field is optional.
       */
      fun of(path: FieldReference): Cardinality = when {
         path.crossesCollection -> Many
         path.terminalOptional -> ZeroOrOne
         else -> One
      }

      /**
       * The cardinality of a declared type, where `T[]` is held as an [ArrayType]
       * and `T?` is held as a nullable flag.
       */
      fun of(type: Type, nullable: Boolean): Cardinality = when {
         type is ArrayType -> Many
         nullable -> ZeroOrOne
         else -> One
      }
   }
}

/**
 * A member of a concept, once the members it inherits from its parent concepts are merged in.
 * [type] is the member's type without any array wrapper - the array is described by [cardinality].
 */
data class EffectiveMember(val type: Type, val cardinality: Cardinality) {
   override fun toString(): String = cardinality.describe(type)
}

/**
 * The target end of a relationship: the target concept and its cardinality.
 * [declaredBy] is the concept whose restriction set it (eg: `hasIssuer -> BondIssuer` in Bond),
 * or null when it's the relationship's own declaration.
 */
data class RelationshipTarget(
   val relationship: Relationship,
   val target: EffectiveMember,
   val declaredBy: Concept?
) {
   override fun toString(): String = target.toString()
}

/**
 * A concept's own members plus the members it inherits, merged by type.
 * [restrictions] are the concept's own relationship restrictions plus those it inherits, merged by relationship.
 * Restrictions are not members: they play no part in whether a model satisfies the concept.
 * [listedRelationships] are the relationships the concept or its parents list in their bodies,
 * with or without narrowing them.  It doesn't include relationships the concept is the declared source of.
 * [conflicts] lists the problems found while merging.
 */
data class EffectiveMembers(
   val concept: Concept,
   val members: List<EffectiveMember>,
   val conflicts: List<MemberConflict>,
   val restrictions: List<RelationshipTarget> = emptyList(),
   val listedRelationships: List<Relationship> = emptyList()
) {
   fun member(type: Type): EffectiveMember? {
      val memberType = Arrays.unwrapPossibleArrayType(type)
      return members.firstOrNull { it.type.qualifiedName == memberType.qualifiedName }
   }
}

/**
 * A problem found when merging the members and restrictions a concept inherits from its parents.
 */
sealed class MemberConflict {
   /**
    * Two or more parents declare the member with different cardinalities, and the concept doesn't restate it.
    */
   data class CardinalityConflict(
      val memberType: Type,
      val inherited: List<Pair<Concept, Cardinality>>
   ) : MemberConflict()

   /**
    * The concept restates a member it inherits, with a wider cardinality than its parent.
    */
   data class Widened(
      val memberType: Type,
      val declared: Cardinality,
      val parent: Concept,
      val parentCardinality: Cardinality
   ) : MemberConflict()

   /**
    * Two or more parents restrict the same relationship differently, and the concept doesn't restate the restriction.
    */
   data class RestrictionConflict(
      val relationship: Relationship,
      val inherited: List<RelationshipTarget>
   ) : MemberConflict()

   /**
    * A restriction's target is not the relationship's current target, or a concept that inherits from it.
    * [current] is the target the concept inherits: a parent's restriction, or the relationship's declaration.
    */
   data class RestrictionWidensTarget(
      val restriction: RelationshipTarget,
      val current: RelationshipTarget
   ) : MemberConflict()

   /**
    * A restriction's cardinality is wider than the relationship's current cardinality.
    */
   data class RestrictionWidensCardinality(
      val restriction: RelationshipTarget,
      val current: RelationshipTarget
   ) : MemberConflict()
}

/**
 * A relationship as seen from a set of concepts: its declaration, narrowed by every restriction
 * of the relationship on those concepts (or the concepts they inherit from).
 *
 * [targets] are the concepts the target end must satisfy.  When restrictions narrow the target along one line
 * of inheritance, only the most specific is kept, so there's a single target.  There's more than one only when
 * restrictions from unrelated concepts narrow it to concepts that don't inherit from each other: the target end
 * must then satisfy all of them, and there's no single [target].  It's empty when neither the relationship nor
 * any restriction says what the relationship leads to (eg: `relationship isIssuedBy`).
 *
 * [cardinality] is the narrowest cardinality of the declaration and the restrictions, or null when none of them
 * gives one, because the relationship has no target and nothing narrows it.
 * [cardinalityRestrictedBy] is the concept whose restriction set it (null when it's the declared cardinality).
 */
data class EffectiveSignature(
   val relationship: Relationship,
   val targets: List<RelationshipTarget>,
   val cardinality: Cardinality?,
   val cardinalityRestrictedBy: Concept?
) {
   /**
    * The target concept, when there's a single one.  Null when there's no target, or several unrelated ones.
    */
   val target: Type?
      get() = targets.singleOrNull()?.target?.type

   /**
    * The concepts whose restrictions narrowed the target or its cardinality.  Empty when the declaration applies unchanged.
    */
   val restrictedBy: List<Concept>
      get() = (targets.mapNotNull { it.declaredBy } + listOfNotNull(cardinalityRestrictedBy)).distinctBy { it.qualifiedName }

   override fun toString(): String {
      if (targets.isEmpty()) return "no target"
      return targets.joinToString(" and ") { (cardinality ?: it.target.cardinality).describe(it.target.type) }
   }
}

/**
 * How a model satisfies a concept: the field paths chosen for each member of the concept.
 * A member that is `T` has one path, `T?` has zero or one, and `T[]` has every path that was gathered.
 */
data class ConceptSatisfaction(
   val model: ObjectType,
   val concept: Concept,
   val bindings: Map<EffectiveMember, List<FieldReference>>
)

/**
 * How a model realises a relationship.
 * [targetPath] is the field that holds the target end, or null when the model holds the target's members
 * directly, alongside the source's (a flat realisation - eg: a CSV row).
 * For a flat realisation, [flatTarget] says which of the model's fields provide the members of each target concept.
 * It's empty when the target end is held in a field.
 */
data class RelationshipRealisation(
   val model: ObjectType,
   val relationship: Relationship,
   val targetPath: FieldReference?,
   val flatTarget: List<ConceptSatisfaction> = emptyList()
)

/**
 * Why a field path couldn't be used for a concept member, or an intent's input couldn't be used for an operation's parameter.
 */
enum class RejectionReason {
   /** The field (or input) is optional, and the member (or parameter) is required (`T`) */
   Optional,

   /** The path goes through a collection (or the input is a collection), and the member (or parameter) is a single value (`T` or `T?`) */
   ThroughCollection,

   /** The path doesn't go through a collection (or the input isn't a collection), and the target of a relationship (or the parameter) is a collection (`T[]`) */
   NotACollection,

   /** The field's type isn't assignable to the member type, or (for a concept member) isn't a model that satisfies it */
   WrongType
}

data class RejectedCandidate(val path: FieldReference, val reason: RejectionReason)

/**
 * A reason a model doesn't satisfy a concept or realise a relationship, or an operation doesn't satisfy an intent.
 */
sealed class SatisfactionFailure {
   /**
    * The model doesn't declare that it satisfies the concept (or one of its sub-concepts), or the relationship.
    */
   object NotDeclared : SatisfactionFailure() {
      override fun toString(): String = "NotDeclared"
   }

   /**
    * No field provides the member.
    * [rejected] lists fields of the right type that couldn't be used, and [available] lists
    * the fields the model has, to help explain what was missing.
    */
   data class MemberNotSatisfied(
      val member: EffectiveMember,
      val rejected: List<RejectedCandidate>,
      val available: List<FieldReference>
   ) : SatisfactionFailure()

   /**
    * More than one field could provide a single-valued member.
    */
   data class MemberAmbiguous(
      val member: EffectiveMember,
      val candidates: List<FieldReference>
   ) : SatisfactionFailure()

   /**
    * A field is bound to the member with `satisfies`, but can't provide it.
    */
   data class BindingMismatch(
      val member: EffectiveMember,
      val path: FieldReference,
      val binding: MemberBinding,
      val reason: RejectionReason
   ) : SatisfactionFailure()

   /**
    * More than one field is bound to the member with `satisfies`.
    */
   data class DuplicateBinding(
      val member: EffectiveMember,
      val paths: List<FieldReference>
   ) : SatisfactionFailure()

   /**
    * The model realises the relationship, but doesn't satisfy any concept that takes part in it.
    * [concepts] are the concepts the model declares that take part, or, when it declares none,
    * every concept in the schema that takes part.  [failures] are why the model doesn't satisfy the concepts it declares.
    */
   data class SourceNotSatisfied(
      val relationship: Relationship,
      val concepts: List<Concept>,
      val failures: List<SatisfactionFailure>
   ) : SatisfactionFailure()

   /**
    * The model realises the relationship, and satisfies several unrelated concepts that take part in it,
    * each of which sees the relationship differently.  It isn't clear which of them the model realises it as,
    * so a field must be bound to the relationship with `satisfies`.
    * [signatures] is the relationship as seen from each of the [concepts].
    */
   data class SourceAmbiguous(
      val relationship: Relationship,
      val concepts: List<Concept>,
      val signatures: List<EffectiveSignature>
   ) : SatisfactionFailure()

   /**
    * The model doesn't hold the relationship's target end, as [signature] describes it.
    * [failure] is why the target end couldn't be found, treating it as a member of the model:
    * [MemberNotSatisfied], [BindingMismatch] or [DuplicateBinding].
    */
   data class TargetNotSatisfied(
      val signature: EffectiveSignature,
      val failure: SatisfactionFailure
   ) : SatisfactionFailure()

   /**
    * The relationship has no target, as the model sees it, so nothing says which of the model's fields holds the
    * target end.  The model must bind that field with `satisfies <relationship>`.
    */
   data class TargetNotBound(
      val signature: EffectiveSignature
   ) : SatisfactionFailure()

   /**
    * More than one part of the model could be the relationship's target end: several fields ([paths]),
    * or a field and the model's own fields ([flat]).
    */
   data class TargetAmbiguous(
      val signature: EffectiveSignature,
      val paths: List<FieldReference>,
      val flat: Boolean
   ) : SatisfactionFailure()

   /**
    * The intent's inputs don't provide exactly one value for an operation's parameter, or for a required
    * field of a `parameter` model.  [field] is the path to the field, or null for the parameter itself.
    * [candidates] are the inputs that could provide it (more than one means it's ambiguous), and
    * [rejected] are inputs of the right type with the wrong cardinality.
    */
   data class InputNotSatisfied(
      val parameter: Parameter,
      val field: FieldReference?,
      val required: EffectiveMember,
      val candidates: List<EffectiveMember>,
      val rejected: List<Pair<EffectiveMember, RejectionReason>>
   ) : SatisfactionFailure()

   /**
    * A parameter (or a required field of a `parameter` model) is a model that can't be built from the intent's inputs:
    * a parameter that isn't a `parameter` model, or a field whose type is `closed` and isn't a `parameter` model.
    * [field] is the path to the field, or null for the parameter itself.
    */
   data class InputNotConstructible(
      val parameter: Parameter,
      val field: FieldReference?,
      val model: ObjectType
   ) : SatisfactionFailure()

   /**
    * The operation's [returnType] doesn't provide the intent's [output].
    * [failures] explain why, when there's more to say than the types: which fields could provide the output,
    * or why the returned model doesn't satisfy the output concept.
    */
   data class OutputNotSatisfied(
      val output: EffectiveMember,
      val returnType: Type,
      val failures: List<SatisfactionFailure>
   ) : SatisfactionFailure()

   /**
    * The intent declares a scope, and the operation's scope doesn't match it.
    */
   data class ScopeMismatch(
      val required: OperationScope,
      val declared: OperationScope
   ) : SatisfactionFailure()
}

/**
 * Decides whether models satisfy concepts and realise relationships, and which fields provide each
 * member of a concept and each relationship's target end.
 *
 * This is the only place these decisions are made.  The compiler reports the failures it returns,
 * and anything using a compiled schema asks it the same questions.
 *
 * Satisfaction is worked out from the types when it's asked for, and remembered.  Nothing is stored on the types.
 * A model satisfies a concept when:
 *  - it declares `satisfies` for the concept, or for a concept that inherits from it, and
 *  - every member of the concept can be provided by the model's fields.
 *
 * Declaring `satisfies` for a relationship counts as declaring `satisfies` for the relationship's source concept,
 * when the relationship declares one.
 *
 * A concept takes part in a relationship when it's the relationship's declared source, when it lists the relationship
 * in its body (with or without narrowing it), or when it inherits from a concept that takes part.  See [takesPart].
 *
 * Satisfaction is not inheritance: a model that satisfies a concept doesn't inherit from it,
 * and isn't assignable to it.
 *
 * An operation satisfies an intent when it declares `satisfies` for the intent, and the intent's inputs can
 * provide the operation's parameters, and the operation's return provides the intent's output - see [intentSatisfactionOf].
 *
 * [types] are the schema's types.  They're only used to find the models that satisfy a concept
 * or realise a relationship.  [services] are the schema's services, and are only used to find
 * the operations that satisfy an intent.  [relationships] are the schema's relationships, and are only used to find
 * the relationships a concept takes part in because it is their declared source.
 */
class Satisfaction(
   private val types: Iterable<Type>,
   private val services: Iterable<Service> = emptyList(),
   private val relationships: Iterable<Relationship> = emptyList()
) {

   private val effectiveMembersByConcept = ConcurrentHashMap<String, EffectiveMembers>()
   private val satisfactionByModelAndConcept =
      ConcurrentHashMap<Pair<String, String>, Either<List<SatisfactionFailure>, ConceptSatisfaction>>()
   private val satisfiersByConcept = ConcurrentHashMap<String, List<ObjectType>>()
   private val signaturesByRelationshipAndConcepts = ConcurrentHashMap<Pair<String, Set<String>>, EffectiveSignature>()
   private val realisationByModelAndRelationship =
      ConcurrentHashMap<Pair<String, String>, Either<List<SatisfactionFailure>, RelationshipRealisation>>()
   private val realisersByRelationship = ConcurrentHashMap<String, List<RelationshipRealisation>>()
   private val realisersBySignature = ConcurrentHashMap<Triple<String, Set<String>, Cardinality?>, List<RelationshipRealisation>>()
   private val providersByIntent = ConcurrentHashMap<String, List<Pair<Service, Operation>>>()
   private val participantsByRelationship = ConcurrentHashMap<String, List<Concept>>()
   private val relationshipsByConcept = ConcurrentHashMap<String, List<Relationship>>()

   private val concepts: List<Concept> by lazy { types.filterIsInstance<Concept>() }

   private val modelsDeclaringSatisfies: List<ObjectType> by lazy {
      types.filterIsInstance<ObjectType>().filter { it.declaredSatisfies.isNotEmpty() }
   }

   private val operationsDeclaringSatisfies: List<Pair<Service, Operation>> by lazy {
      services.flatMap { service ->
         service.operations.filter { it.satisfiedIntents.isNotEmpty() }.map { service to it }
      }
   }

   /**
    * The concept's own members plus the members inherited from its parents, merged by type.
    *
    * - Parents that declare the same member with the same cardinality contribute a single member.
    * - Parents that declare it with different cardinalities are a conflict, unless the concept restates the member.
    * - A concept may restate an inherited member to narrow it (`T[]` to `T?` to `T`), but not to widen it.
    *
    * Relationship restrictions are merged the same way, by relationship.  A restriction may narrow the target
    * to a concept that inherits from the current target, and may narrow the cardinality, but can't widen either.
    * The current target is the one inherited from the parents' restrictions or, if they have none, the relationship's declaration.
    */
   fun effectiveMembers(concept: Concept): EffectiveMembers = effectiveMembers(concept, emptySet())

   private fun effectiveMembers(concept: Concept, conceptsBeingResolved: Set<String>): EffectiveMembers {
      return effectiveMembersByConcept.getOrPut(concept.qualifiedName) {
         // A schema that compiled can't have a loop in its concept inheritance, but don't loop forever on one that didn't
         val resolving = conceptsBeingResolved + concept.qualifiedName
         val parents = concept.inheritsFrom
            .filterNot { it.qualifiedName in resolving }
            .map { parent -> parent to effectiveMembers(parent, resolving) }
         val conflicts = mutableListOf<MemberConflict>()

         val declaredMembers = concept.members.map { member ->
            EffectiveMember(Arrays.unwrapPossibleArrayType(member.type), Cardinality.of(member.type, member.nullable))
         }
         val members = mergeWithInherited(
            declaredMembers,
            parents.flatMap { (parent, inherited) -> inherited.members.map { parent to it } },
            keyOf = { it.type.qualifiedName },
            signatureOf = { it.cardinality }
         )
         declaredMembers.forEach { member ->
            members.inheritedByKey[member.type.qualifiedName].orEmpty()
               .filter { (_, parentMember) -> member.cardinality.isWiderThan(parentMember.cardinality) }
               .forEach { (parent, parentMember) ->
                  conflicts.add(MemberConflict.Widened(member.type, member.cardinality, parent, parentMember.cardinality))
               }
         }
         members.conflicts.forEach { contributions ->
            conflicts.add(
               MemberConflict.CardinalityConflict(
                  contributions.first().second.type,
                  contributions.map { (parent, member) -> parent to member.cardinality })
            )
         }

         val declaredRestrictions = concept.restrictions.map { restriction ->
            RelationshipTarget(
               restriction.relationship,
               EffectiveMember(
                  Arrays.unwrapPossibleArrayType(restriction.targetType),
                  Cardinality.of(restriction.targetType, restriction.nullable)
               ),
               declaredBy = concept
            )
         }
         val restrictions = mergeWithInherited(
            declaredRestrictions,
            parents.flatMap { (parent, inherited) -> inherited.restrictions.map { parent to it } },
            keyOf = { it.relationship.qualifiedName },
            signatureOf = { it.target.type.qualifiedName to it.target.cardinality }
         )
         declaredRestrictions.forEach { restriction ->
            val inherited = restrictions.inheritedByKey[restriction.relationship.qualifiedName]?.map { (_, it) -> it }
            val current = inherited ?: listOfNotNull(restriction.relationship.declaredTarget?.let {
               RelationshipTarget(restriction.relationship, it, declaredBy = null)
            })
            current.forEach { currentTarget ->
               if (!restriction.target.type.inheritsFrom(currentTarget.target.type)) {
                  conflicts.add(MemberConflict.RestrictionWidensTarget(restriction, currentTarget))
               }
               if (restriction.target.cardinality.isWiderThan(currentTarget.target.cardinality)) {
                  conflicts.add(MemberConflict.RestrictionWidensCardinality(restriction, currentTarget))
               }
            }
         }
         restrictions.conflicts.forEach { contributions ->
            val relationship = contributions.first().second.relationship
            conflicts.add(MemberConflict.RestrictionConflict(relationship, contributions.map { (_, it) -> it }))
         }

         // Taking part in a relationship is inherited, and can't be removed by a sub-concept
         val listedRelationships = (concept.participations.map { it.relationship } +
            concept.restrictions.map { it.relationship } +
            parents.flatMap { (_, inherited) -> inherited.listedRelationships })
            .distinctBy { it.qualifiedName }

         EffectiveMembers(concept, members.values, conflicts, restrictions.values, listedRelationships)
      }
   }

   /**
    * The result of merging what a concept declares with what its parents contribute.
    * [inheritedByKey] is what each parent contributes, and [conflicts] are the keys where parents contribute
    * different values and the concept doesn't restate it.
    */
   private class Merged<T>(
      val values: List<T>,
      val inheritedByKey: Map<String, List<Pair<Concept, T>>>,
      val conflicts: List<List<Pair<Concept, T>>>
   )

   /**
    * Merges a concept's [declared] members (or restrictions) with those [inherited] from its parents, by [keyOf].
    * What the concept declares replaces what it inherits.  Inherited values with the same key are merged into one,
    * and are a conflict if their [signatureOf] differs.  When they conflict, the first parent's value is used.
    */
   private fun <T> mergeWithInherited(
      declared: List<T>,
      inherited: List<Pair<Concept, T>>,
      keyOf: (T) -> String,
      signatureOf: (T) -> Any
   ): Merged<T> {
      val inheritedByKey = inherited.groupBy { (_, value) -> keyOf(value) }
      val declaredKeys = declared.map(keyOf).toSet()
      val conflicts = mutableListOf<List<Pair<Concept, T>>>()
      val merged = inheritedByKey
         .filterKeys { key -> key !in declaredKeys }
         .values
         .map { contributions ->
            if (contributions.map { (_, value) -> signatureOf(value) }.distinct().size > 1) {
               conflicts.add(contributions)
            }
            contributions.first().second
         }
      return Merged(merged + declared, inheritedByKey, conflicts)
   }

   /**
    * The relationship as seen from [concepts]: its declaration, narrowed by every restriction of it on those
    * concepts or the concepts they inherit from.
    *
    * For a model, pass [declaredConcepts].  For a concept (eg: the scope of a query), pass the concept itself.
    */
   fun effectiveSignature(relationship: Relationship, concepts: Collection<Concept>): EffectiveSignature {
      val key = relationship.qualifiedName to concepts.map { it.qualifiedName }.toSet()
      return signaturesByRelationshipAndConcepts.getOrPut(key) {
         val restrictions = concepts
            .flatMap { concept -> effectiveMembers(concept).restrictions }
            .filter { it.relationship.qualifiedName == relationship.qualifiedName }
            .distinctBy { Triple(it.declaredBy?.qualifiedName, it.target.type.qualifiedName, it.target.cardinality) }
         val declared = listOfNotNull(relationship.declaredTarget?.let { RelationshipTarget(relationship, it, declaredBy = null) })
         // Restrictions come first, so that when a restriction repeats the declared target, the restriction is reported
         val all = restrictions + declared
         // Keep the most specific targets: leave out any target that another one inherits from
         val targets = all.filterIndexed { index, candidate ->
            all.withIndex().none { (otherIndex, other) ->
               otherIndex != index &&
                  other.target.type.inheritsFrom(candidate.target.type) &&
                  (!candidate.target.type.inheritsFrom(other.target.type) || otherIndex < index)
            }
         }
         val narrowest = all.minByOrNull { it.target.cardinality.ordinal }
         EffectiveSignature(
            relationship,
            targets,
            narrowest?.target?.cardinality,
            narrowest?.declaredBy
         )
      }
   }

   /**
    * True if [concept] takes part in [relationship]: it's the relationship's declared source, it lists the relationship
    * in its body (with or without narrowing it), or it inherits from a concept that does.
    */
   fun takesPart(concept: Concept, relationship: Relationship): Boolean {
      val source = relationship.source
      if (source != null && concept.inheritsFrom(source)) {
         return true
      }
      return effectiveMembers(concept).listedRelationships.any { it.qualifiedName == relationship.qualifiedName }
   }

   /**
    * The concepts in the schema that take part in [relationship].  See [takesPart].
    */
   fun participants(relationship: Relationship): List<Concept> {
      return participantsByRelationship.getOrPut(relationship.qualifiedName) {
         concepts.filter { concept -> takesPart(concept, relationship) }
      }
   }

   /**
    * The relationships [concept] takes part in.  See [takesPart].
    */
   fun relationshipsOf(concept: Concept): List<Relationship> {
      return relationshipsByConcept.getOrPut(concept.qualifiedName) {
         val asSource = relationships.filter { relationship -> takesPart(concept, relationship) }
         (effectiveMembers(concept).listedRelationships + asSource).distinctBy { it.qualifiedName }
      }
   }

   /**
    * The relationships that the concepts a model declares see differently, in ways that can't be combined:
    * one concept narrows the target to a concept that doesn't inherit from the target another narrows it to.
    * eg: a model that satisfies both `FinancialInstrument { isIssuedBy -> Issuer[] }` and
    * `License { isIssuedBy -> Licensor[] }`, where `Issuer` and `Licensor` are unrelated.
    *
    * When the narrowed targets are on one line of inheritance, the most specific is used, and the relationship
    * isn't returned here.
    */
   fun conflictingSignatures(model: ObjectType): List<EffectiveSignature> {
      val declared = declaredConcepts(model)
      return declared.flatMap { relationshipsOf(it) }
         .distinctBy { it.qualifiedName }
         .map { relationship -> effectiveSignature(relationship, declared) }
         .filter { it.targets.size > 1 }
   }

   /**
    * The concepts a model declares it satisfies: those in its `satisfies` list, plus the declared source concept of
    * each relationship in the list.
    */
   fun declaredConcepts(model: ObjectType): List<Concept> {
      return model.declaredSatisfies
         .mapNotNull { declared ->
            when (declared) {
               is Concept -> declared
               is Relationship -> declared.source
               else -> null
            }
         }
         .distinctBy { it.qualifiedName }
   }

   /**
    * True if [type] is a model that satisfies [concept].  See [satisfactionOf].
    */
   fun satisfies(type: Type, concept: Concept): Boolean = satisfactionOf(type, concept).isRight()

   /**
    * Returns which fields of [type] provide each member of [concept], or the reasons it doesn't satisfy the concept.
    *
    * The type must be a model that declares `satisfies` for the concept, or for a concept that inherits from it
    * (see [declaredConcepts]).
    * For each member of the concept, the candidates are the field paths in the model (including inherited fields,
    * and fields of nested models and inline types) whose type is assignable to the member type.
    * For a member that is a concept, the candidates are fields whose type is a model that satisfies that concept.
    *
    * - `T`: exactly one candidate that is neither optional nor inside a collection.
    * - `T?`: zero or one candidate that isn't inside a collection.
    * - `T[]`: at least one candidate, and all candidates are gathered.
    *
    * A field bound to the member with `satisfies Concept::Member` is the only candidate for that member.
    * Relationship restrictions on the concept play no part.
    */
   fun satisfactionOf(type: Type, concept: Concept): Either<List<SatisfactionFailure>, ConceptSatisfaction> {
      val model = type as? ObjectType ?: return listOf(SatisfactionFailure.NotDeclared).left()
      return satisfactionOf(model, concept, Evaluation())
   }

   /**
    * The models in the schema that satisfy [concept].
    */
   fun satisfiers(concept: Concept): List<ObjectType> {
      return satisfiersByConcept.getOrPut(concept.qualifiedName) {
         modelsDeclaringSatisfies.filter { model -> satisfies(model, concept) }
      }
   }

   /**
    * True if [type] is a model that realises [relationship].  See [realisationOf].
    */
   fun realises(type: Type, relationship: Relationship): Boolean = realisationOf(type, relationship).isRight()

   /**
    * Returns where [type] holds the target end of [relationship], or the reasons it doesn't realise it.
    *
    * The type must be a model that lists the relationship in `satisfies`.  The relationship's target and
    * cardinality are its [effectiveSignature] for the concepts the model declares.  The model must:
    *  - satisfy a concept that takes part in the relationship (see [takesPart]).  When it satisfies several unrelated
    *    concepts that take part, and they narrow the relationship differently, a field must be bound to the relationship, and
    *  - hold the target end in exactly one way, either:
    *     - nested: one field whose type is a model that satisfies the target, with the target's cardinality
    *       (`T` needs a field that is neither optional nor inside a collection, `T?` a field that isn't inside
    *       a collection, and `T[]` a field inside a collection), or
    *     - flat: the model's own fields provide the target concept's members, as they would if the model satisfied it.
    *       A flat model can't hold a `T[]` target.
    *
    * A field bound to the relationship with `satisfies` is the target end, and nothing else is considered.
    */
   fun realisationOf(type: Type, relationship: Relationship): Either<List<SatisfactionFailure>, RelationshipRealisation> {
      val model = type as? ObjectType ?: return listOf(SatisfactionFailure.NotDeclared).left()
      return realisationByModelAndRelationship.getOrPut(model.qualifiedName to relationship.qualifiedName) {
         checkRealisation(model, relationship)
      }
   }

   /**
    * The models in the schema that realise [relationship], and where each holds the target end.
    */
   fun realisers(relationship: Relationship): List<RelationshipRealisation> {
      return realisersByRelationship.getOrPut(relationship.qualifiedName) {
         modelsDeclaringSatisfies.mapNotNull { model -> realisationOf(model, relationship).getOrNull() }
      }
   }

   /**
    * The models that realise the relationship, keeping only those whose target end satisfies [signature]:
    * the relationship as seen from a query's scope (see [effectiveSignature]).
    *
    * eg: from a `Bond` scope, `hasIssuer` must lead to exactly one `BondIssuer`, so a model that realises `hasIssuer`
    * with a plain `Issuer` is left out.  From a `Security` scope, the same model is kept.
    *
    * Each realisation describes where the model holds the target end, as [signature] describes it.
    */
   fun realisers(signature: EffectiveSignature): List<RelationshipRealisation> {
      val key = Triple(
         signature.relationship.qualifiedName,
         signature.targets.map { it.target.type.qualifiedName }.toSet(),
         signature.cardinality
      )
      return realisersBySignature.getOrPut(key) {
         realisers(signature.relationship).mapNotNull { realisation ->
            findTargetEnd(realisation.model, signature).getOrNull()
         }
      }
   }

   /**
    * The values an intent's parameters make available to an operation, for each of the intent's parameters.
    *
    * A scalar or enum parameter provides itself.  A concept parameter provides the concept's [effectiveMembers],
    * and the members of any concept members, and so on.  A member of a `T?` or `T[]` concept parameter
    * is widened to that cardinality (eg: FirstName in a `Person[]` parameter is `FirstName[]`).
    * Parameter names play no part.
    */
   fun intentInputs(intent: Intent): List<Pair<Parameter, List<EffectiveMember>>> {
      return intent.parameters.map { parameter ->
         parameter to inputsProvidedBy(declaredAs(parameter.type, parameter.nullable), emptySet())
      }
   }

   private fun inputsProvidedBy(input: EffectiveMember, conceptsExpanded: Set<String>): List<EffectiveMember> {
      val concept = input.type as? Concept ?: return listOf(input)
      if (concept.qualifiedName in conceptsExpanded) return emptyList()
      return effectiveMembers(concept).members.flatMap { member ->
         inputsProvidedBy(
            EffectiveMember(member.type, maxOf(input.cardinality, member.cardinality)),
            conceptsExpanded + concept.qualifiedName
         )
      }
   }

   /**
    * True if [operation] satisfies [intent].  See [intentSatisfactionOf].
    */
   fun satisfiesIntent(operation: Operation, intent: Intent): Boolean = intentSatisfactionOf(operation, intent).isRight()

   /**
    * Checks that [operation] satisfies [intent], returning the reasons it doesn't.
    *
    * The operation must list the intent in `satisfies`, and:
    *  - Scope: if the intent is `write`, the operation must be `write`.  If it's `read`, the operation must be `read`
    *    (or declare no scope).
    *  - Inputs: every parameter of the operation must be provided by exactly one of the [intentInputs], with a
    *    compatible cardinality (`T` fills `T` or `T?`; `T?` fills only `T?`; `T[]` fills only `T[]`).
    *    A `parameter` model is built from its fields, so instead each of its required fields must be provided.
    *    Optional fields are skipped, and nested models are built from their fields too, unless they're `closed`
    *    (and not a `parameter` model), which can't be built.  Any other model parameter can't be built either.
    *  - Output: if the intent returns a scalar or enum `O`, the operation must return something assignable to `O`,
    *    or a model with exactly one field path that provides `O` (as for a concept member `O`).  An `O[]` output needs
    *    a collection of `O`, or a model whose fields provide `O`, gathered.  A concept output needs a model that
    *    satisfies it (or a collection of them, for `O[]`).  An intent that returns nothing leaves the return unconstrained.
    *
    * An operation annotated `@UncheckedContract` skips the input and output checks.  The scope is still checked.
    */
   fun intentSatisfactionOf(operation: Operation, intent: Intent): Either<List<SatisfactionFailure>, Unit> {
      if (operation.satisfiedIntents.none { it.qualifiedName == intent.qualifiedName }) {
         return listOf(SatisfactionFailure.NotDeclared).left()
      }
      val failures = mutableListOf<SatisfactionFailure>()
      val requiredScope = intent.scope
      if (requiredScope != null && requiredScope != operation.scope) {
         failures.add(SatisfactionFailure.ScopeMismatch(requiredScope, operation.scope))
      }
      if (!isUncheckedContract(operation)) {
         val inputs = intentInputs(intent).flatMap { (_, inputs) -> inputs }
         failures.addAll(operation.parameters.flatMap { parameter -> checkParameter(parameter, inputs) })
         intent.returnType?.let { output -> checkOutput(operation.returnType, output)?.let { failures.add(it) } }
      }
      return if (failures.isEmpty()) Unit.right() else failures.left()
   }

   private fun isUncheckedContract(operation: Operation): Boolean {
      return operation.annotation(BuiltInTypes.UncheckedContractAnnotation.name.fullyQualifiedName) != null
   }

   /**
    * The operations in the schema that satisfy [intent], with the service each belongs to.
    * Only operations that list the intent in `satisfies` are considered.
    */
   fun providers(intent: Intent): List<Pair<Service, Operation>> {
      return providersByIntent.getOrPut(intent.qualifiedName) {
         operationsDeclaringSatisfies.filter { (_, operation) -> satisfiesIntent(operation, intent) }
      }
   }

   private fun checkParameter(parameter: Parameter, inputs: List<EffectiveMember>): List<SatisfactionFailure> {
      val required = declaredAs(parameter.type, parameter.nullable)
      val model = modelOrNull(required.type)
      if (model == null || required.cardinality == Cardinality.Many) {
         return listOfNotNull(provideInput(parameter, null, required, inputs))
      }
      if (Modifier.PARAMETER_TYPE !in model.modifiers) {
         return listOf(SatisfactionFailure.InputNotConstructible(parameter, null, model))
      }
      // The required fields the parameter model is built from.  Nested models are built from their fields,
      // unless they're closed.  A collection is a single value, which must come from a collection input.
      return model.fieldPaths { field, fieldType -> field.nullable || !isBuiltFromFields(fieldType) }
         .filterNot { it.terminalOptional }
         .mapNotNull { path ->
            val fieldType = path.terminalField.type
            val closedModel = modelOrNull(fieldType)
            if (closedModel != null) {
               SatisfactionFailure.InputNotConstructible(parameter, path, closedModel)
            } else {
               provideInput(parameter, path, declaredAs(fieldType, nullable = false), inputs)
            }
         }
   }

   /**
    * Finds the one input that provides [required], or returns why there isn't exactly one.
    */
   private fun provideInput(
      parameter: Parameter,
      field: FieldReference?,
      required: EffectiveMember,
      inputs: List<EffectiveMember>
   ): SatisfactionFailure? {
      val (candidates, rejected) = inputs
         .filter { input -> input.type.isAssignableTo(required.type) }
         .map { input -> input to required.cardinality.rejects(input.cardinality, collectionOnly = true) }
         .partition { (_, reason) -> reason == null }
      if (candidates.size == 1) return null
      return SatisfactionFailure.InputNotSatisfied(
         parameter,
         field,
         required,
         candidates.map { (input, _) -> input },
         rejected.map { (input, reason) -> input to reason!! }
      )
   }

   private fun checkOutput(returnType: Type, declaredOutput: Type): SatisfactionFailure? {
      val output = declaredAs(declaredOutput, nullable = false)
      val outputType = output.type
      val returnsCollection = returnType.resolveAliases() is ArrayType
      val returned = Arrays.unwrapPossibleArrayType(returnType).resolveAliases()
      val returnedModel = modelOrNull(returned)
      val failures: List<SatisfactionFailure>? = when {
         outputType is Concept -> if (returnsCollection != (output.cardinality == Cardinality.Many)) {
            emptyList()
         } else {
            satisfactionOf(returned, outputType).fold({ it }, { null })
         }

         returnsCollection -> if (output.cardinality == Cardinality.Many && returned.isAssignableTo(outputType)) null else emptyList()
         output.cardinality != Cardinality.Many && returned.isAssignableTo(outputType) -> null
         returnedModel != null -> bindMember(
            returnedModel,
            output,
            bindsThis = { false },
            provides = { fieldType -> providesMember(fieldType, output, Evaluation()) }
         ).fold({ listOf(it) }, { null })

         else -> emptyList()
      }
      return failures?.let { SatisfactionFailure.OutputNotSatisfied(output, returnType, it) }
   }

   /**
    * A declared type as a type and a cardinality, where `T[]` is held as an [ArrayType] and `T?` as a nullable flag.
    */
   private fun declaredAs(type: Type, nullable: Boolean): EffectiveMember {
      return EffectiveMember(Arrays.unwrapPossibleArrayType(type), Cardinality.of(type, nullable))
   }

   /**
    * The type as a model with fields, or null if it's a scalar, an enum, a concept or a collection.
    */
   private fun modelOrNull(type: Type): ObjectType? {
      return (type.resolveAliases() as? ObjectType)?.takeUnless { it.isScalar }
   }

   /**
    * True if a value of [type] is built from its fields when it's part of a `parameter` model:
    * a model, unless it's `closed` and isn't itself a `parameter` model.
    */
   private fun isBuiltFromFields(type: Type): Boolean {
      val model = modelOrNull(type) ?: return false
      return Modifier.CLOSED !in model.modifiers || Modifier.PARAMETER_TYPE in model.modifiers
   }

   /**
    * Tracks the model and concept pairs being checked, as a concept member can lead back to a model
    * and concept that's already being checked - eg: a Person whose employer has a Person as its director.
    */
   private class Evaluation {
      val pairsBeingChecked = mutableListOf<Pair<String, String>>()

      /**
       * The earliest position in [pairsBeingChecked] that was assumed to be satisfied
       * while checking the current pair.
       */
      var earliestAssumption = Int.MAX_VALUE
   }

   private fun satisfactionOf(
      model: ObjectType,
      concept: Concept,
      evaluation: Evaluation
   ): Either<List<SatisfactionFailure>, ConceptSatisfaction> {
      val key = model.qualifiedName to concept.qualifiedName
      satisfactionByModelAndConcept[key]?.let { return it }

      val position = evaluation.pairsBeingChecked.size
      evaluation.pairsBeingChecked.add(key)
      val earliestAssumptionOutside = evaluation.earliestAssumption
      evaluation.earliestAssumption = Int.MAX_VALUE

      val result = if (declaresSatisfies(model, concept)) {
         projectOnto(model, concept, evaluation)
      } else {
         listOf(SatisfactionFailure.NotDeclared).left()
      }

      evaluation.pairsBeingChecked.removeAt(position)
      val earliestAssumptionHere = evaluation.earliestAssumption
      evaluation.earliestAssumption = minOf(earliestAssumptionOutside, earliestAssumptionHere)
      // A result that relied on an assumption about a pair further out might be wrong if that assumption was wrong,
      // so it isn't remembered.  It's worked out again when it's asked for directly.
      if (earliestAssumptionHere >= position) {
         satisfactionByModelAndConcept[key] = result
      }
      return result
   }

   /**
    * Finds the fields of [model] that provide each member of [concept], whether or not the model declares it.
    * Fields under any of the [excluded] paths aren't used.
    */
   private fun projectOnto(
      model: ObjectType,
      concept: Concept,
      evaluation: Evaluation,
      excluded: List<FieldReference> = emptyList()
   ): Either<List<SatisfactionFailure>, ConceptSatisfaction> {
      val failures = mutableListOf<SatisfactionFailure>()
      val bindings = mutableMapOf<EffectiveMember, List<FieldReference>>()
      effectiveMembers(concept).members.forEach { member ->
         bindMember(
            model,
            member,
            bindsThis = { binding -> bindsMember(binding, concept, member) },
            provides = { fieldType -> providesMember(fieldType, member, evaluation) },
            excluded = excluded
         ).fold({ failures.add(it) }, { paths -> bindings[member] = paths })
      }
      return if (failures.isEmpty()) {
         ConceptSatisfaction(model, concept, bindings).right()
      } else {
         failures.left()
      }
   }

   private fun declaresSatisfies(model: ObjectType, concept: Concept): Boolean {
      return declaredConcepts(model).any { declaredConcept -> declaredConcept.inheritsFrom(concept) }
   }

   private fun declaresRealisation(model: ObjectType, relationship: Relationship): Boolean {
      return model.declaredSatisfies.any { it is Relationship && it.qualifiedName == relationship.qualifiedName }
   }

   private fun checkRealisation(
      model: ObjectType,
      relationship: Relationship
   ): Either<List<SatisfactionFailure>, RelationshipRealisation> {
      if (!declaresRealisation(model, relationship)) {
         return listOf(SatisfactionFailure.NotDeclared).left()
      }
      val failures = mutableListOf<SatisfactionFailure>()
      val declared = declaredConcepts(model)
      // The model is the source end, as any of the concepts it declares that take part in the relationship
      val participating = declared.filter { takesPart(it, relationship) }
      val satisfied = participating.filter { concept -> satisfactionOf(model, concept).isRight() }
      if (satisfied.isEmpty()) {
         val reported = participating.ifEmpty { participants(relationship) }
         val sourceFailures = participating.flatMap { concept -> satisfactionOf(model, concept).fold({ it }, { emptyList() }) }
         failures.add(SatisfactionFailure.SourceNotSatisfied(relationship, reported, sourceFailures))
      }
      sourceAmbiguity(model, relationship, satisfied)?.let { failures.add(it) }
      val signature = effectiveSignature(relationship, declared)
      val realisation = findTargetEnd(model, signature).fold({ failures.add(it); null }, { it })
      return if (failures.isEmpty()) {
         realisation!!.right()
      } else {
         failures.left()
      }
   }

   /**
    * When the model satisfies several concepts that take part in the relationship, none of which inherits from
    * another, and they see the relationship differently, it isn't clear which of them the model realises it as.
    * That's resolved by binding the target field with `satisfies <relationship>`, in the same way as an
    * ambiguous concept member.  The bound field must then hold the target as all of them see it.
    */
   private fun sourceAmbiguity(
      model: ObjectType,
      relationship: Relationship,
      sources: List<Concept>
   ): SatisfactionFailure.SourceAmbiguous? {
      val mostSpecific = sources.filter { concept ->
         sources.none { other -> other.qualifiedName != concept.qualifiedName && other.inheritsFrom(concept) }
      }
      if (mostSpecific.size < 2) return null
      val signatures = mostSpecific.map { effectiveSignature(relationship, listOf(it)) }
      val seenTheSame = signatures
         .map { signature -> signature.targets.map { it.target.type.qualifiedName }.toSet() to signature.cardinality }
         .distinct().size == 1
      if (seenTheSame) return null
      val bound = boundPaths(model) { binding ->
         binding is RelationshipBinding && binding.relationship.qualifiedName == relationship.qualifiedName
      }
      if (bound.isNotEmpty()) return null
      return SatisfactionFailure.SourceAmbiguous(relationship, mostSpecific, signatures)
   }

   /**
    * Finds where [model] holds the relationship's target end, as [signature] describes it: in a field,
    * or flat, alongside the source's fields.
    */
   private fun findTargetEnd(model: ObjectType, signature: EffectiveSignature): Either<SatisfactionFailure, RelationshipRealisation> {
      val targets = signature.targets.map { it.target }
      val bindsThis = { binding: MemberBinding ->
         binding is RelationshipBinding && binding.relationship.qualifiedName == signature.relationship.qualifiedName
      }
      if (targets.isEmpty()) {
         return findTargetEndWithoutTarget(model, signature, bindsThis)
      }
      val evaluation = Evaluation()
      // The target end, treated as a member of the model.  A relationship with a target always has a cardinality.
      val targetEnd = EffectiveMember(targets.first().type, signature.cardinality ?: Cardinality.One)
      val provides = { fieldType: Type -> targets.all { target -> providesMember(fieldType, target, evaluation) } }
      val nested = bindMember(model, targetEnd, bindsThis, provides, relationshipEnd = true)

      fun heldIn(path: FieldReference) = RelationshipRealisation(model, signature.relationship, path)
      if (boundPaths(model, bindsThis).isNotEmpty()) {
         return nested.fold({ SatisfactionFailure.TargetNotSatisfied(signature, it).left() }, { heldIn(it.single()).right() })
      }

      // Fields that hold the target are the nested end, so they aren't part of a flat end
      val fieldsHoldingTarget = model.fieldPaths { _, fieldType -> provides(fieldType) }
      val flatTarget = if (targetEnd.cardinality == Cardinality.Many) null else targets.map { target ->
         val concept = target.type as? Concept ?: return@map null
         projectOnto(model, concept, evaluation, excluded = fieldsHoldingTarget).getOrNull()
      }.takeIf { projections -> projections.all { it != null } }?.filterNotNull()
      val isFlat = flatTarget != null
      return nested.fold(
         { failure ->
            when {
               failure is SatisfactionFailure.MemberAmbiguous ->
                  SatisfactionFailure.TargetAmbiguous(signature, failure.candidates, isFlat).left()

               flatTarget != null -> RelationshipRealisation(model, signature.relationship, null, flatTarget).right()
               else -> SatisfactionFailure.TargetNotSatisfied(signature, failure).left()
            }
         },
         { paths ->
            if (paths.size > 1 || isFlat) {
               SatisfactionFailure.TargetAmbiguous(signature, paths, isFlat).left()
            } else {
               heldIn(paths.single()).right()
            }
         }
      )
   }

   /**
    * Finds where [model] holds the target end of a relationship that has no target, as [signature] describes it.
    * Nothing says what the target end is, so the model must say which field holds it, by binding the field with
    * `satisfies <relationship>`.  The field's type must be a model.  When a restriction gave the relationship a
    * cardinality, the field must have it too.
    */
   private fun findTargetEndWithoutTarget(
      model: ObjectType,
      signature: EffectiveSignature,
      bindsThis: (MemberBinding) -> Boolean
   ): Either<SatisfactionFailure, RelationshipRealisation> {
      val boundPaths = boundPaths(model, bindsThis)
      // Stands in for the target end in failures: anything a model can hold
      val targetEnd = EffectiveMember(PrimitiveType.ANY, signature.cardinality ?: Cardinality.Many)
      if (boundPaths.isEmpty()) {
         return SatisfactionFailure.TargetNotBound(signature).left()
      }
      if (boundPaths.size > 1) {
         return SatisfactionFailure.TargetNotSatisfied(signature, SatisfactionFailure.DuplicateBinding(targetEnd, boundPaths)).left()
      }
      val path = boundPaths.single()
      val reason = when {
         modelOrNull(Arrays.unwrapPossibleArrayType(path.terminalField.type)) == null -> RejectionReason.WrongType
         signature.cardinality != null -> cardinalityRejection(path, targetEnd, relationshipEnd = true)
         else -> null
      }
      return if (reason == null) {
         RelationshipRealisation(model, signature.relationship, path).right()
      } else {
         val binding = path.terminalField.memberBindings.first(bindsThis)
         SatisfactionFailure.TargetNotSatisfied(signature, SatisfactionFailure.BindingMismatch(targetEnd, path, binding, reason)).left()
      }
   }

   /**
    * Finds the field paths in [model] that provide [member].
    *
    * A field bound to the member (a binding that [bindsThis] accepts) is the only candidate.  Otherwise,
    * the candidates are fields whose type [provides] accepts, with a cardinality that fits the member.
    * Fields under any of the [excluded] paths aren't used.
    *
    * [relationshipEnd] is true when the member is a relationship's target end, rather than a concept member.
    * A target end must be found (even when it's `T?`), a `T[]` end needs a field inside a collection,
    * and a `T[]` end can be bound.
    */
   private fun bindMember(
      model: ObjectType,
      member: EffectiveMember,
      bindsThis: (MemberBinding) -> Boolean,
      provides: (Type) -> Boolean,
      excluded: List<FieldReference> = emptyList(),
      relationshipEnd: Boolean = false
   ): Either<SatisfactionFailure, List<FieldReference>> {
      // A gathered concept member takes every candidate, so bindings don't apply to it
      if (relationshipEnd || member.cardinality != Cardinality.Many) {
         val boundPaths = boundPaths(model, bindsThis).filterNot { isUnder(it, excluded) }
         if (boundPaths.size > 1) {
            return SatisfactionFailure.DuplicateBinding(member, boundPaths).left()
         }
         if (boundPaths.size == 1) {
            val boundPath = boundPaths.single()
            val reason = rejectionReason(boundPath, member, provides, relationshipEnd)
            return if (reason == null) {
               listOf(boundPath).right()
            } else {
               val binding = boundPath.terminalField.memberBindings.first(bindsThis)
               SatisfactionFailure.BindingMismatch(member, boundPath, binding, reason).left()
            }
         }
      }

      val (candidates, rejected) = model.fieldPaths { _, fieldType -> provides(fieldType) }
         .filterNot { isUnder(it, excluded) }
         .map { path -> path to cardinalityRejection(path, member, relationshipEnd) }
         .partition { (_, reason) -> reason == null }
      val candidatePaths = candidates.map { (path, _) -> path }
      return when {
         candidatePaths.size > 1 && member.cardinality != Cardinality.Many -> {
            SatisfactionFailure.MemberAmbiguous(member, candidatePaths).left()
         }

         candidatePaths.isNotEmpty() -> candidatePaths.right()
         member.cardinality == Cardinality.ZeroOrOne && !relationshipEnd -> emptyList<FieldReference>().right()
         else -> SatisfactionFailure.MemberNotSatisfied(
            member,
            rejected = rejected.map { (path, reason) -> RejectedCandidate(path, reason!!) },
            available = model.fieldPaths { _, fieldType -> fieldType !is ArrayType && !isInlineType(fieldType) }
               .filterNot { isUnder(it, excluded) }
         ).left()
      }
   }

   /**
    * True if [path] is one of the [excluded] paths, or a field under one of them.
    */
   private fun isUnder(path: FieldReference, excluded: List<FieldReference>): Boolean {
      return excluded.any { excludedPath ->
         path.dottedPath == excludedPath.dottedPath || path.dottedPath.startsWith(excludedPath.dottedPath + ".")
      }
   }

   /**
    * The paths to fields with a binding that [bindsThis] accepts.
    * Only fields declared by the model itself (or its parents, or its inline types) count.  A binding inside
    * a nested named model belongs to that model.
    */
   private fun boundPaths(model: ObjectType, bindsThis: (MemberBinding) -> Boolean): List<FieldReference> {
      return model.fieldPaths { field, _ -> field.memberBindings.any(bindsThis) }
         .filter { path -> path.path.dropLast(1).all { field -> isInlineType(field.type) } }
   }

   /**
    * A binding such as `Person::EmailAddress` applies to the EmailAddress member of Person, of any concept
    * Person inherits from, and of any concept that inherits from Person.
    */
   private fun bindsMember(binding: MemberBinding, concept: Concept, member: EffectiveMember): Boolean {
      if (binding !is ConceptMemberBinding) return false
      val boundType = Arrays.unwrapPossibleArrayType(binding.memberType)
      return boundType.qualifiedName == member.type.qualifiedName &&
         (binding.concept.inheritsFrom(concept) || concept.inheritsFrom(binding.concept))
   }

   private fun isInlineType(type: Type): Boolean {
      return (Arrays.unwrapPossibleArrayType(type) as? ObjectType)?.anonymous == true
   }

   /**
    * True if a field of [fieldType] can provide [member]: it's assignable to the member type or,
    * for a member that is a concept, it's a model that satisfies that concept.
    */
   private fun providesMember(fieldType: Type, member: EffectiveMember, evaluation: Evaluation): Boolean {
      val memberType = member.type
      if (memberType !is Concept) {
         return fieldType.isAssignableTo(memberType)
      }
      val model = fieldType.resolveAliases() as? ObjectType ?: return false
      val key = model.qualifiedName to memberType.qualifiedName
      val position = evaluation.pairsBeingChecked.indexOf(key)
      if (position >= 0) {
         // We're already checking this model against this concept, further out.
         // Assume it's satisfied: if it isn't, that check fails for its own reasons.
         evaluation.earliestAssumption = minOf(evaluation.earliestAssumption, position)
         return true
      }
      return satisfactionOf(model, memberType, evaluation).isRight()
   }

   private fun rejectionReason(
      path: FieldReference,
      member: EffectiveMember,
      provides: (Type) -> Boolean,
      relationshipEnd: Boolean
   ): RejectionReason? {
      val fieldType = path.terminalField.type
      val typeMatches = provides(fieldType) || (fieldType is ArrayType && provides(fieldType.memberType))
      return if (!typeMatches) RejectionReason.WrongType else cardinalityRejection(path, member, relationshipEnd)
   }

   private fun cardinalityRejection(path: FieldReference, member: EffectiveMember, relationshipEnd: Boolean): RejectionReason? {
      return member.cardinality.rejects(Cardinality.of(path), collectionOnly = relationshipEnd)
   }
}
