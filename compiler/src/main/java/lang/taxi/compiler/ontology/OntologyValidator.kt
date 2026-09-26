package lang.taxi.compiler.ontology

import lang.taxi.CompilationError
import lang.taxi.ErrorCodes
import lang.taxi.Errors
import lang.taxi.TaxiParser.ConceptDeclarationContext
import lang.taxi.TaxiParser.TypeDeclarationContext
import lang.taxi.ontology.Cardinality
import lang.taxi.ontology.EffectiveMember
import lang.taxi.ontology.MemberConflict
import lang.taxi.ontology.RejectionReason
import lang.taxi.ontology.Satisfaction
import lang.taxi.ontology.SatisfactionFailure
import lang.taxi.toCompilationUnit
import lang.taxi.types.ArrayType
import lang.taxi.types.Arrays
import lang.taxi.types.CompilationUnit
import lang.taxi.types.Concept
import lang.taxi.types.ConceptMemberBinding
import lang.taxi.types.FieldReference
import lang.taxi.types.ObjectType
import lang.taxi.types.Type
import org.antlr.v4.runtime.ParserRuleContext

/**
 * Checks concepts and the models that satisfy them, once the whole schema has compiled:
 *
 * - the members a concept inherits from its parents merge without conflicts
 * - field bindings (`satisfies Person::EmailAddress`) refer to a member of a concept the model satisfies
 * - each model satisfies every concept it declares in `satisfies`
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
            type is ObjectType && context is TypeDeclarationContext -> checkBindings(type) + checkSatisfaction(type, context)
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
         }
      }
   }

   /**
    * Checks the bindings on the model's own fields (including fields of its inline types) refer to
    * a member of a concept the model satisfies.
    * Bindings on inherited fields are checked on the model that declares them.
    */
   private fun checkBindings(model: ObjectType): List<CompilationError> {
      val declaredConcepts = model.declaredSatisfies.filterIsInstance<Concept>()
      return conceptBindingsDeclaredBy(model).mapNotNull { binding ->
         val bindingText = "${name(binding.concept)}::${name(binding.memberType)}"
         val location = binding.compilationUnit
         when {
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
   }

   private fun conceptBindingsDeclaredBy(type: ObjectType): List<ConceptMemberBinding> {
      return type.fields.flatMap { field ->
         val inlineType = (Arrays.unwrapPossibleArrayType(field.type) as? ObjectType)?.takeIf { it.anonymous }
         field.memberBindings.filterIsInstance<ConceptMemberBinding>() +
            (inlineType?.let { conceptBindingsDeclaredBy(it) } ?: emptyList())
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
}
