package lang.taxi.compiler.ontology

import lang.taxi.CompilationError
import lang.taxi.ErrorCodes
import lang.taxi.Errors
import lang.taxi.TaxiParser.ConceptDeclarationContext
import lang.taxi.TaxiParser.TypeDeclarationContext
import lang.taxi.ontology.Cardinality
import lang.taxi.ontology.EffectiveMember
import lang.taxi.ontology.EffectiveSignature
import lang.taxi.ontology.MemberConflict
import lang.taxi.ontology.RejectionReason
import lang.taxi.ontology.Relationship
import lang.taxi.ontology.RelationshipTarget
import lang.taxi.ontology.Satisfaction
import lang.taxi.ontology.SatisfactionFailure
import lang.taxi.toCompilationUnit
import lang.taxi.types.ArrayType
import lang.taxi.types.Arrays
import lang.taxi.types.CompilationUnit
import lang.taxi.types.Concept
import lang.taxi.types.ConceptMemberBinding
import lang.taxi.types.FieldReference
import lang.taxi.types.MemberBinding
import lang.taxi.types.ObjectType
import lang.taxi.types.RelationshipBinding
import lang.taxi.types.Type
import org.antlr.v4.runtime.ParserRuleContext

/**
 * Checks concepts and the models that satisfy them, once the whole schema has compiled:
 *
 * - the members and relationship restrictions a concept inherits from its parents merge without conflicts
 * - field bindings (`satisfies Person::EmailAddress`, `satisfies worksFor`) refer to a member of a concept,
 *   or a relationship, the model declares
 * - each model satisfies every concept, and realises every relationship, it declares in `satisfies`
 *
 * Every decision is made by [Satisfaction].  This class only turns its answers into compilation errors.
 */
internal class OntologyValidator(private val satisfaction: Satisfaction) {

   /**
    * Checks the concepts and models declared in the sources being compiled.
    * [declarations] pairs each declared type with the declaration it was compiled from, which is where errors are reported.
    */
   fun validate(declarations: List<Pair<Type, ParserRuleContext>>): List<CompilationError> {
      return declarations.flatMap { (type, context) ->
         when {
            type is Concept && context is ConceptDeclarationContext -> checkInheritedMembers(type, context)
            type is ObjectType && context is TypeDeclarationContext ->
               checkBindings(type) + checkSatisfaction(type, context) + checkRealisation(type, context)
            else -> emptyList()
         }
      }
         // A binding can be checked once for each concept the model satisfies, so the same error can come up twice
         .distinct()
   }

   private fun checkInheritedMembers(concept: Concept, context: ConceptDeclarationContext): List<CompilationError> {
      val location = context.identifier().toCompilationUnit()
      return satisfaction.effectiveMembers(concept).conflicts.map { conflict ->
         when (conflict) {
            is MemberConflict.CardinalityConflict -> {
               val inherited = conflict.inherited.joinToString(", ") { (parent, cardinality) ->
                  "${name(parent)} declares ${cardinality.describe(conflict.memberType)}"
               }
               Errors.withCode(
                  ErrorCodes.CONCEPT_MEMBER_CARDINALITY_CONFLICT,
                  "Concept ${name(concept)} inherits ${name(conflict.memberType)} with different cardinalities ($inherited). Restate ${name(conflict.memberType)} in ${name(concept)} to choose one",
                  location
               )
            }

            is MemberConflict.Widened -> Errors.withCode(
               ErrorCodes.CONCEPT_MEMBER_WIDENED,
               "Concept ${name(concept)} declares ${conflict.declared.describe(conflict.memberType)}, which widens ${
                  conflict.parentCardinality.describe(conflict.memberType)
               } inherited from ${name(conflict.parent)}. An inherited member can be narrowed (T[] to T? to T), but not widened",
               location
            )

            is MemberConflict.RestrictionConflict -> {
               val inherited = conflict.inherited.joinToString(", ") { describeRestriction(it) }
               Errors.withCode(
                  ErrorCodes.CONCEPT_RESTRICTION_CONFLICT,
                  "Concept ${name(concept)} inherits different restrictions of ${name(conflict.relationship)} ($inherited). Restate the restriction in ${name(concept)} to choose one",
                  location
               )
            }

            is MemberConflict.RestrictionWidensTarget -> Errors.withCode(
               ErrorCodes.CONCEPT_RESTRICTION_WIDENS_TARGET,
               "Concept ${name(concept)} restricts ${name(conflict.restriction.relationship)} to ${name(conflict.restriction.target.type)}, which is not ${
                  describeCurrent(conflict.current)
               }, or a concept that inherits from it. A restriction can only narrow the target to a sub-concept",
               location
            )

            is MemberConflict.RestrictionWidensCardinality -> Errors.withCode(
               ErrorCodes.CONCEPT_RESTRICTION_WIDENS_CARDINALITY,
               "Concept ${name(concept)} restricts ${name(conflict.restriction.relationship)} to ${conflict.restriction}, which widens ${
                  describeCurrent(conflict.current)
               }. A restriction can narrow the cardinality (T[] to T? to T), but not widen it",
               location
            )
         }
      }
   }

   /**
    * eg: `Bond restricts it to BondIssuer`
    */
   private fun describeRestriction(restriction: RelationshipTarget): String {
      return "${restriction.declaredBy?.let { name(it) } ?: "the declaration"} restricts it to $restriction"
   }

   /**
    * eg: `Issuer? (as hasIssuer declares it)`, or `BondIssuer (as Bond restricts it)`
    */
   private fun describeCurrent(current: RelationshipTarget): String {
      val declaredBy = current.declaredBy
      return if (declaredBy == null) {
         "$current (as ${name(current.relationship)} declares it)"
      } else {
         "$current (as ${name(declaredBy)} restricts it)"
      }
   }

   /**
    * Checks the bindings on the model's own fields (including fields of its inline types) refer to
    * a member of a concept the model satisfies.
    * Bindings on inherited fields are checked on the model that declares them.
    */
   private fun checkBindings(model: ObjectType): List<CompilationError> {
      val bindings = bindingsDeclaredBy(model)
      return bindings.filterIsInstance<ConceptMemberBinding>().mapNotNull { checkConceptBinding(model, it) } +
         bindings.filterIsInstance<RelationshipBinding>().mapNotNull { checkRelationshipBinding(model, it) }
   }

   private fun checkRelationshipBinding(model: ObjectType, binding: RelationshipBinding): CompilationError? {
      val relationship = binding.relationship
      if (model.declaredSatisfies.any { it is Relationship && it.qualifiedName == relationship.qualifiedName }) {
         return null
      }
      return Errors.withCode(
         ErrorCodes.RELATIONSHIP_BINDING_WITHOUT_SATISFIES,
         "${name(model)} binds a field to ${name(relationship)}, but doesn't declare that it satisfies ${name(relationship)}. Add ${
            name(relationship)
         } to the model's satisfies list",
         binding.compilationUnit
      )
   }

   private fun checkConceptBinding(model: ObjectType, binding: ConceptMemberBinding): CompilationError? {
      val declaredConcepts = satisfaction.declaredConcepts(model)
      val bindingText = "${name(binding.concept)}::${name(binding.memberType)}"
      val location = binding.compilationUnit
      return when {
         model.declaredSatisfies.isEmpty() -> Errors.withCode(
            ErrorCodes.MEMBER_BINDING_WITHOUT_SATISFIES,
            "${name(model)} binds a field to $bindingText, but doesn't declare satisfies. Field bindings are only allowed in models that declare the concepts they satisfy",
            location
         )

         declaredConcepts.none { it.inheritsFrom(binding.concept) } -> Errors.withCode(
            ErrorCodes.MEMBER_BINDING_UNDECLARED_CONCEPT,
            "${name(model)} binds a field to $bindingText, but doesn't declare that it satisfies ${name(binding.concept)}, or a concept that inherits from it",
            location
         )

         else -> {
            val member = satisfaction.effectiveMembers(binding.concept).member(binding.memberType)
            when {
               member == null -> Errors.withCode(
                  ErrorCodes.MEMBER_BINDING_INVALID_TARGET,
                  "${name(model)} binds a field to $bindingText, but ${name(binding.memberType)} is not a member of ${name(binding.concept)}",
                  location
               )

               member.cardinality == Cardinality.Many -> Errors.withCode(
                  ErrorCodes.MEMBER_BINDING_ON_GATHER,
                  "$bindingText can't be bound, as ${name(binding.concept)} declares it as $member, which gathers every field that provides it",
                  location
               )

               else -> null
            }
         }
      }
   }

   private fun bindingsDeclaredBy(type: ObjectType): List<MemberBinding> {
      return type.fields.flatMap { field ->
         val inlineType = (Arrays.unwrapPossibleArrayType(field.type) as? ObjectType)?.takeIf { it.anonymous }
         field.memberBindings + (inlineType?.let { bindingsDeclaredBy(it) } ?: emptyList())
      }
   }

   private fun checkSatisfaction(model: ObjectType, context: TypeDeclarationContext): List<CompilationError> {
      val location = context.satisfiesClause()?.toCompilationUnit() ?: context.toCompilationUnit()
      return model.declaredSatisfies.filterIsInstance<Concept>().flatMap { concept ->
         satisfaction.satisfactionOf(model, concept).fold(
            { failures -> failures.mapNotNull { failure -> toError(model, concept, failure, location) } },
            { emptyList() }
         )
      }
   }

   private fun checkRealisation(model: ObjectType, context: TypeDeclarationContext): List<CompilationError> {
      val location = context.satisfiesClause()?.toCompilationUnit() ?: context.toCompilationUnit()
      return model.declaredSatisfies.filterIsInstance<Relationship>().flatMap { relationship ->
         satisfaction.realisationOf(model, relationship).fold(
            { failures -> failures.mapNotNull { failure -> toRealisationError(model, relationship, failure, location) } },
            { emptyList() }
         )
      }
   }

   private fun toRealisationError(
      model: ObjectType,
      relationship: Relationship,
      failure: SatisfactionFailure,
      satisfiesLocation: CompilationUnit
   ): CompilationError? {
      val notRealised = "${name(model)} does not realise ${name(relationship)}"
      return when (failure) {
         is SatisfactionFailure.SourceNotSatisfied -> {
            val reasons = failure.failures
               .mapNotNull { toError(model, failure.source, it, satisfiesLocation)?.detailMessage }
               .joinToString(" ")
            Errors.withCode(
               ErrorCodes.RELATIONSHIP_SOURCE_NOT_SATISFIED,
               "$notRealised, as it doesn't satisfy ${name(failure.source)}, the relationship's source. $reasons",
               satisfiesLocation
            )
         }

         is SatisfactionFailure.TargetAmbiguous -> {
            val candidates = failure.paths.map { describeField(it) } +
               listOfNotNull(if (failure.flat) "the model's own fields" else null)
            Errors.withCode(
               ErrorCodes.RELATIONSHIP_TARGET_AMBIGUOUS,
               "$notRealised: ${describeTargetEnd(failure.signature)}, which is ambiguous, as it could be any of ${
                  candidates.joinToString(", ")
               }. Resolve with 'satisfies ${name(relationship)}' on the intended field, or introduce a more specific type",
               satisfiesLocation
            )
         }

         is SatisfactionFailure.TargetNotSatisfied -> toTargetError(notRealised, failure.signature, failure.failure, satisfiesLocation)
         else -> null
      }
   }

   private fun toTargetError(
      notRealised: String,
      signature: EffectiveSignature,
      failure: SatisfactionFailure,
      satisfiesLocation: CompilationUnit
   ): CompilationError? {
      val targetEnd = describeTargetEnd(signature)
      return when (failure) {
         is SatisfactionFailure.MemberNotSatisfied -> {
            val rejected = failure.rejected.joinToString("") { candidate ->
               " ${describeField(candidate.path)} can't be used, as ${describeReason(candidate.reason, failure.member)}."
            }
            val flat = if (signature.cardinality == Cardinality.Many && failure.rejected.isEmpty()) {
               " A model can't hold a collection target in its own fields."
            } else {
               ""
            }
            // A field of the right type, but the wrong cardinality, is a cardinality mismatch - unless a restriction set the cardinality
            val code = if (failure.rejected.isNotEmpty() && signature.cardinalityRestrictedBy == null) {
               ErrorCodes.RELATIONSHIP_TARGET_CARDINALITY_MISMATCH
            } else {
               ErrorCodes.RELATIONSHIP_TARGET_NOT_SATISFIED
            }
            Errors.withCode(
               code,
               "$notRealised: $targetEnd, and no field holds it.$rejected$flat",
               satisfiesLocation
            )
         }

         is SatisfactionFailure.BindingMismatch -> Errors.withCode(
            ErrorCodes.RELATIONSHIP_BINDING_TARGET_MISMATCH,
            "${describeField(failure.path)} is bound to ${name(signature.relationship)}, but can't hold its target end, as ${
               describeReason(failure.reason, failure.member)
            }. ${targetEnd.replaceFirstChar { it.uppercase() }}",
            failure.binding.compilationUnit
         )

         is SatisfactionFailure.DuplicateBinding -> Errors.withCode(
            ErrorCodes.RELATIONSHIP_BINDING_DUPLICATE,
            "${name(signature.relationship)} is bound by more than one field (${
               failure.paths.joinToString(", ") { it.dottedPath }
            }). Bind it on one field only",
            failure.paths.last().terminalField.memberBindings.filterIsInstance<RelationshipBinding>()
               .firstOrNull { it.relationship.qualifiedName == signature.relationship.qualifiedName }
               ?.compilationUnit ?: satisfiesLocation
         )

         else -> null
      }
   }

   /**
    * eg: `its target is BondIssuer (exactly one), as restricted by sec.Bond`
    */
   private fun describeTargetEnd(signature: EffectiveSignature): String {
      val restrictedBy = signature.restrictedBy
      val restriction = if (restrictedBy.isEmpty()) {
         ""
      } else {
         ", as restricted by ${restrictedBy.joinToString(" and ") { it.qualifiedName }}"
      }
      return "its target is $signature (${signature.cardinality.description})$restriction"
   }

   private fun toError(
      model: ObjectType,
      concept: Concept,
      failure: SatisfactionFailure,
      satisfiesLocation: CompilationUnit
   ): CompilationError? {
      val notSatisfied = "${name(model)} does not satisfy ${name(concept)}"
      return when (failure) {
         // Only concepts the model declares are checked, so this can't happen
         SatisfactionFailure.NotDeclared -> null
         // Only returned when checking relationships
         is SatisfactionFailure.SourceNotSatisfied,
         is SatisfactionFailure.TargetNotSatisfied,
         is SatisfactionFailure.TargetAmbiguous -> null

         is SatisfactionFailure.MemberNotSatisfied -> {
            val rejected = failure.rejected.joinToString("") { candidate ->
               " ${describeField(candidate.path)} can't be used, as ${describeReason(candidate.reason, failure.member)}."
            }
            val available = failure.available.joinToString(", ") { describeField(it) }.ifEmpty { "none" }
            Errors.withCode(
               ErrorCodes.CONCEPT_NOT_SATISFIED,
               "$notSatisfied: no field provides ${describeMember(failure.member)}.$rejected Available fields: $available",
               satisfiesLocation
            )
         }

         is SatisfactionFailure.MemberAmbiguous -> Errors.withCode(
            ErrorCodes.CONCEPT_MEMBER_AMBIGUOUS,
            "$notSatisfied: ${describeMember(failure.member)} is ambiguous, as it could come from any of ${
               failure.candidates.joinToString(", ") { describeField(it) }
            }. Resolve with 'satisfies ${name(concept)}::${name(failure.member.type)}' on the intended field, or introduce a more specific type",
            satisfiesLocation
         )

         is SatisfactionFailure.BindingMismatch -> Errors.withCode(
            ErrorCodes.MEMBER_BINDING_TYPE_MISMATCH,
            "${describeField(failure.path)} is bound to ${name(concept)}::${name(failure.member.type)}, but can't provide it, as ${
               describeReason(failure.reason, failure.member)
            }",
            failure.binding.compilationUnit
         )

         is SatisfactionFailure.DuplicateBinding -> Errors.withCode(
            ErrorCodes.MEMBER_BINDING_DUPLICATE,
            "${name(concept)}::${name(failure.member.type)} is bound by more than one field (${
               failure.paths.joinToString(", ") { it.dottedPath }
            }). Bind it on one field only",
            bindingLocation(failure.paths.last(), failure.member) ?: satisfiesLocation
         )
      }
   }

   private fun bindingLocation(path: FieldReference, member: EffectiveMember): CompilationUnit? {
      return path.terminalField.memberBindings
         .filterIsInstance<ConceptMemberBinding>()
         .firstOrNull { Arrays.unwrapPossibleArrayType(it.memberType).qualifiedName == member.type.qualifiedName }
         ?.compilationUnit
   }

   private fun describeMember(member: EffectiveMember): String {
      val requirement = if (member.type is Concept) {
         ", from a field whose type is a model that satisfies ${name(member.type)}"
      } else {
         ""
      }
      return "${name(member.type)} (${member.cardinality.description}$requirement)"
   }

   private fun describeReason(reason: RejectionReason, member: EffectiveMember): String {
      return when (reason) {
         RejectionReason.Optional -> "it is optional, and ${name(member.type)} is required"
         RejectionReason.ThroughCollection -> "it is inside a collection, and ${name(member.type)} is a single value"
         RejectionReason.NotACollection -> "it isn't inside a collection, and $member is a collection"
         RejectionReason.WrongType -> if (member.type is Concept) {
            "its type is not a model that satisfies ${name(member.type)}"
         } else {
            "its type is not assignable to ${name(member.type)}"
         }
      }
   }

   /**
    * eg: `names.first: FirstName?`, or `phones: PhoneNumber[]`
    */
   private fun describeField(path: FieldReference): String {
      val field = path.terminalField
      val type = field.type
      val typeName = if (type is ArrayType) "${name(type.memberType)}[]" else name(type)
      val optional = if (field.nullable) "?" else ""
      return "${path.dottedPath}: $typeName$optional"
   }

   private fun name(type: Type): String = type.toQualifiedName().shortDisplayName
   private fun name(relationship: Relationship): String = relationship.toQualifiedName().shortDisplayName
}
