package lang.taxi.ontology

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import lang.taxi.types.ArrayType
import lang.taxi.types.Arrays
import lang.taxi.types.Concept
import lang.taxi.types.ConceptMemberBinding
import lang.taxi.types.FieldReference
import lang.taxi.types.MemberBinding
import lang.taxi.types.ObjectType
import lang.taxi.types.Type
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

   companion object {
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
 * A concept's own members plus the members it inherits, merged by type.
 * [conflicts] lists the problems found while merging.
 */
data class EffectiveMembers(
   val concept: Concept,
   val members: List<EffectiveMember>,
   val conflicts: List<MemberConflict>
) {
   fun member(type: Type): EffectiveMember? {
      val memberType = Arrays.unwrapPossibleArrayType(type)
      return members.firstOrNull { it.type.qualifiedName == memberType.qualifiedName }
   }
}

/**
 * A problem found when merging the members a concept inherits from its parents.
 */
sealed class MemberConflict {
   abstract val memberType: Type

   /**
    * Two or more parents declare the member with different cardinalities, and the concept doesn't restate it.
    */
   data class CardinalityConflict(
      override val memberType: Type,
      val inherited: List<Pair<Concept, Cardinality>>
   ) : MemberConflict()

   /**
    * The concept restates a member it inherits, with a wider cardinality than its parent.
    */
   data class Widened(
      override val memberType: Type,
      val declared: Cardinality,
      val parent: Concept,
      val parentCardinality: Cardinality
   ) : MemberConflict()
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
 * Why a field path couldn't be used for a concept member.
 */
enum class RejectionReason {
   /** The field is optional, and the member is required (`T`) */
   Optional,

   /** The path goes through a collection, and the member is a single value (`T` or `T?`) */
   ThroughCollection,

   /** The field's type isn't assignable to the member type, or (for a concept member) isn't a model that satisfies it */
   WrongType
}

data class RejectedCandidate(val path: FieldReference, val reason: RejectionReason)

/**
 * A reason a model doesn't satisfy a concept.
 */
sealed class SatisfactionFailure {
   /**
    * The model doesn't declare that it satisfies the concept, or one of its sub-concepts.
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
      val binding: ConceptMemberBinding,
      val reason: RejectionReason
   ) : SatisfactionFailure()

   /**
    * More than one field is bound to the member with `satisfies`.
    */
   data class DuplicateBinding(
      val member: EffectiveMember,
      val paths: List<FieldReference>
   ) : SatisfactionFailure()
}

/**
 * Decides whether models satisfy concepts, and which fields provide each member of the concept.
 *
 * This is the only place these decisions are made.  The compiler reports the failures it returns,
 * and anything using a compiled schema asks it the same questions.
 *
 * Satisfaction is worked out from the types when it's asked for, and remembered.  Nothing is stored on the types.
 * A model satisfies a concept when:
 *  - it declares `satisfies` for the concept, or for a concept that inherits from it, and
 *  - every member of the concept can be provided by the model's fields.
 *
 * Satisfaction is not inheritance: a model that satisfies a concept doesn't inherit from it,
 * and isn't assignable to it.
 *
 * [typeProvider] supplies the schema's types.  It's only used to find the models that satisfy a concept.
 */
class Satisfaction(private val typeProvider: () -> Iterable<Type>) {
   constructor(types: Iterable<Type>) : this({ types })

   private val effectiveMembersByConcept = ConcurrentHashMap<String, EffectiveMembers>()
   private val satisfactionByModelAndConcept =
      ConcurrentHashMap<Pair<String, String>, Either<List<SatisfactionFailure>, ConceptSatisfaction>>()
   private val satisfiersByConcept = ConcurrentHashMap<String, List<ObjectType>>()

   private val modelsDeclaringSatisfies: List<ObjectType> by lazy {
      typeProvider().filterIsInstance<ObjectType>().filter { it.declaredSatisfies.isNotEmpty() }
   }

   /**
    * The concept's own members plus the members inherited from its parents, merged by type.
    *
    * - Parents that declare the same member with the same cardinality contribute a single member.
    * - Parents that declare it with different cardinalities are a conflict, unless the concept restates the member.
    * - A concept may restate an inherited member to narrow it (`T[]` to `T?` to `T`), but not to widen it.
    */
   fun effectiveMembers(concept: Concept): EffectiveMembers = effectiveMembers(concept, emptySet())

   private fun effectiveMembers(concept: Concept, conceptsBeingResolved: Set<String>): EffectiveMembers {
      return effectiveMembersByConcept.getOrPut(concept.qualifiedName) {
         // A schema that compiled can't have a loop in its concept inheritance, but don't loop forever on one that didn't
         val resolving = conceptsBeingResolved + concept.qualifiedName
         val inheritedByType = concept.inheritsFrom
            .filterNot { it.qualifiedName in resolving }
            .flatMap { parent -> effectiveMembers(parent, resolving).members.map { member -> parent to member } }
            .groupBy { (_, member) -> member.type.qualifiedName }

         val conflicts = mutableListOf<MemberConflict>()
         val declared = concept.members.map { member ->
            EffectiveMember(Arrays.unwrapPossibleArrayType(member.type), Cardinality.of(member.type, member.nullable))
         }
         declared.forEach { member ->
            inheritedByType[member.type.qualifiedName].orEmpty()
               .filter { (_, parentMember) -> member.cardinality.isWiderThan(parentMember.cardinality) }
               .forEach { (parent, parentMember) ->
                  conflicts.add(MemberConflict.Widened(member.type, member.cardinality, parent, parentMember.cardinality))
               }
         }
         val declaredTypeNames = declared.map { it.type.qualifiedName }.toSet()
         val inherited = inheritedByType
            .filterKeys { typeName -> typeName !in declaredTypeNames }
            .values
            .map { contributions ->
               val (_, firstMember) = contributions.first()
               if (contributions.map { (_, member) -> member.cardinality }.distinct().size > 1) {
                  conflicts.add(
                     MemberConflict.CardinalityConflict(
                        firstMember.type,
                        contributions.map { (parent, member) -> parent to member.cardinality })
                  )
               }
               // When the parents conflict, the concept is already in error, so use the first parent's cardinality
               firstMember
            }
         EffectiveMembers(concept, inherited + declared, conflicts)
      }
   }

   /**
    * True if [type] is a model that satisfies [concept].  See [satisfactionOf].
    */
   fun satisfies(type: Type, concept: Concept): Boolean = satisfactionOf(type, concept).isRight()

   /**
    * Returns which fields of [type] provide each member of [concept], or the reasons it doesn't satisfy the concept.
    *
    * The type must be a model that declares `satisfies` for the concept, or for a concept that inherits from it.
    * For each member of the concept, the candidates are the field paths in the model (including inherited fields,
    * and fields of nested models and inline types) whose type is assignable to the member type.
    * For a member that is a concept, the candidates are fields whose type is a model that satisfies that concept.
    *
    * - `T`: exactly one candidate that is neither optional nor inside a collection.
    * - `T?`: zero or one candidate that isn't inside a collection.
    * - `T[]`: at least one candidate, and all candidates are gathered.
    *
    * A field bound to the member with `satisfies Concept::Member` is the only candidate for that member.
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

      val result = checkSatisfaction(model, concept, evaluation)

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

   private fun checkSatisfaction(
      model: ObjectType,
      concept: Concept,
      evaluation: Evaluation
   ): Either<List<SatisfactionFailure>, ConceptSatisfaction> {
      if (!declaresSatisfies(model, concept)) {
         return listOf(SatisfactionFailure.NotDeclared).left()
      }
      val failures = mutableListOf<SatisfactionFailure>()
      val bindings = mutableMapOf<EffectiveMember, List<FieldReference>>()
      effectiveMembers(concept).members.forEach { member ->
         bindMember(model, concept, member, evaluation)
            .fold({ failures.add(it) }, { paths -> bindings[member] = paths })
      }
      return if (failures.isEmpty()) {
         ConceptSatisfaction(model, concept, bindings).right()
      } else {
         failures.left()
      }
   }

   private fun declaresSatisfies(model: ObjectType, concept: Concept): Boolean {
      return model.declaredSatisfies.filterIsInstance<Concept>()
         .any { declaredConcept -> declaredConcept.inheritsFrom(concept) }
   }

   private fun bindMember(
      model: ObjectType,
      concept: Concept,
      member: EffectiveMember,
      evaluation: Evaluation
   ): Either<SatisfactionFailure, List<FieldReference>> {
      // A gathered member takes every candidate, so bindings don't apply to it
      if (member.cardinality != Cardinality.Many) {
         val boundPaths = boundPaths(model, concept, member)
         if (boundPaths.size > 1) {
            return SatisfactionFailure.DuplicateBinding(member, boundPaths).left()
         }
         if (boundPaths.size == 1) {
            val boundPath = boundPaths.single()
            val reason = rejectionReason(boundPath, member, evaluation)
            return if (reason == null) {
               listOf(boundPath).right()
            } else {
               val binding = boundPath.terminalField.memberBindings
                  .filterIsInstance<ConceptMemberBinding>()
                  .first { bindsMember(it, concept, member) }
               SatisfactionFailure.BindingMismatch(member, boundPath, binding, reason).left()
            }
         }
      }

      val (candidates, rejected) = model.fieldPaths { _, fieldType -> providesMember(fieldType, member, evaluation) }
         .map { path -> path to cardinalityRejection(path, member) }
         .partition { (_, reason) -> reason == null }
      val candidatePaths = candidates.map { (path, _) -> path }
      return when {
         candidatePaths.size > 1 && member.cardinality != Cardinality.Many -> {
            SatisfactionFailure.MemberAmbiguous(member, candidatePaths).left()
         }

         candidatePaths.isNotEmpty() -> candidatePaths.right()
         member.cardinality == Cardinality.ZeroOrOne -> emptyList<FieldReference>().right()
         else -> SatisfactionFailure.MemberNotSatisfied(
            member,
            rejected = rejected.map { (path, reason) -> RejectedCandidate(path, reason!!) },
            available = model.fieldPaths { _, fieldType -> fieldType !is ArrayType && !isInlineType(fieldType) }
         ).left()
      }
   }

   /**
    * The paths to fields bound to [member] with `satisfies`.
    * Only fields declared by the model itself (or its parents, or its inline types) count.  A binding inside
    * a nested named model belongs to that model.
    */
   private fun boundPaths(model: ObjectType, concept: Concept, member: EffectiveMember): List<FieldReference> {
      return model.fieldPaths { field, _ -> field.memberBindings.any { bindsMember(it, concept, member) } }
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

   private fun rejectionReason(path: FieldReference, member: EffectiveMember, evaluation: Evaluation): RejectionReason? {
      val fieldType = path.terminalField.type
      val typeMatches = providesMember(fieldType, member, evaluation) ||
         (fieldType is ArrayType && providesMember(fieldType.memberType, member, evaluation))
      return if (!typeMatches) RejectionReason.WrongType else cardinalityRejection(path, member)
   }

   private fun cardinalityRejection(path: FieldReference, member: EffectiveMember): RejectionReason? {
      return when (member.cardinality) {
         Cardinality.One -> when {
            path.crossesCollection -> RejectionReason.ThroughCollection
            path.terminalOptional -> RejectionReason.Optional
            else -> null
         }

         Cardinality.ZeroOrOne -> if (path.crossesCollection) RejectionReason.ThroughCollection else null
         Cardinality.Many -> null
      }
   }
}
