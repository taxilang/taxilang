package lang.taxi.compiler.ontology

import arrow.core.Either
import arrow.core.flatMap
import arrow.core.getOrElse
import arrow.core.left
import arrow.core.right
import lang.taxi.CompilationError
import lang.taxi.ErrorCodes
import lang.taxi.Errors
import lang.taxi.TaxiParser.MemberBindingContext
import lang.taxi.TaxiParser.SatisfiesClauseContext
import lang.taxi.TaxiParser.ServiceOrMemberReferenceContext
import lang.taxi.TaxiParser.TypeReferenceContext
import lang.taxi.compiler.SymbolKind
import lang.taxi.compiler.TokenProcessor
import lang.taxi.ontology.Intent
import lang.taxi.ontology.Relationship
import lang.taxi.toCompilationUnit
import lang.taxi.types.Concept
import lang.taxi.types.ConceptMemberBinding
import lang.taxi.types.ImportableToken
import lang.taxi.types.MemberBinding
import lang.taxi.types.RelationshipBinding
import lang.taxi.types.TypeKind
import org.antlr.v4.runtime.ParserRuleContext

/**
 * Resolves the names in a model's `satisfies` list, and in `satisfies` bindings on fields,
 * to the concepts, concept members and relationships they refer to.
 * Also resolves the names in an operation's `satisfies` list to the intents they refer to.
 *
 * Only the names are checked here.  Whether the model actually satisfies its concepts is checked
 * once the whole schema has compiled - see [OntologyValidator].
 *
 * Errors are reported to the token processor, and entries with errors are left out,
 * so the model or field itself still compiles.
 */
internal class SatisfiesCompiler(private val tokenProcessor: TokenProcessor) {

   /**
    * Resolves `satisfies Person, worksFor` on a model.
    * Each entry must be a concept or a relationship, and only models (not types) can declare `satisfies`.
    */
   fun compileModelSatisfies(
      typeName: String,
      typeKind: TypeKind,
      clause: SatisfiesClauseContext?
   ): List<ImportableToken> {
      if (clause == null) return emptyList()
      if (typeKind != TypeKind.Model) {
         tokenProcessor.errors.add(
            Errors.withCode(
               ErrorCodes.SATISFIES_ON_SCALAR,
               "$typeName is declared as a type, so it can't declare satisfies. Only models can satisfy concepts and relationships",
               clause.toCompilationUnit()
            )
         )
         return emptyList()
      }
      return clause.listOfInheritedTypes().typeReference().mapNotNull { reference ->
         resolveConceptOrRelationship(typeName, reference).getOrElse { errors ->
            tokenProcessor.errors.addAll(errors)
            null
         }
      }
   }

   /**
    * Resolves `satisfies Purchase` on an operation.  Each entry must be an intent.
    */
   fun compileOperationSatisfies(operationName: String, clause: SatisfiesClauseContext?): List<Intent> {
      if (clause == null) return emptyList()
      return clause.listOfInheritedTypes().typeReference().mapNotNull { reference ->
         resolveIntent(operationName, reference).getOrElse { errors ->
            tokenProcessor.errors.addAll(errors)
            null
         }
      }
   }

   private fun resolveIntent(operationName: String, reference: TypeReferenceContext): Either<List<CompilationError>, Intent> {
      val resolved = tokenProcessor.resolveImportableToken(reference.qualifiedName(), reference, SymbolKind.INTENT)
      val intent = resolved.getOrNull() as? Intent
      if (intent != null && reference.arrayMarker() == null) {
         return intent.right()
      }
      // Say it isn't an intent if it names something else, otherwise report that the name isn't defined
      val namesSomethingElse = resolveRelationship(reference) != null || tokenProcessor.typeOrError(reference).isRight()
      return if (namesSomethingElse || intent != null) {
         error(
            ErrorCodes.SATISFIES_NON_INTENT,
            "$operationName can't satisfy ${reference.text}, as it is not an intent. Operations can only satisfy intents",
            reference
         )
      } else {
         resolved.map { it as Intent }
      }
   }

   private fun resolveConceptOrRelationship(
      typeName: String,
      reference: TypeReferenceContext
   ): Either<List<CompilationError>, ImportableToken> {
      resolveRelationship(reference)?.let { return it.right() }
      return tokenProcessor.typeOrError(reference).flatMap { type ->
         if (type is Concept) {
            type.right()
         } else {
            error(
               ErrorCodes.SATISFIES_INVALID_TARGET,
               "$typeName can't satisfy ${reference.text}, as it is not a concept or a relationship",
               reference
            )
         }
      }
   }

   /**
    * Resolves the bindings after `satisfies` on a field.
    * Each is either `Concept::Member`, or the name of a relationship.
    */
   fun compileMemberBindings(binding: MemberBindingContext?): List<MemberBinding> {
      if (binding == null) return emptyList()
      return binding.serviceOrMemberReferenceList().serviceOrMemberReference().mapNotNull { reference ->
         compileMemberBinding(reference).getOrElse { errors ->
            tokenProcessor.errors.addAll(errors)
            null
         }
      }
   }

   private fun compileMemberBinding(reference: ServiceOrMemberReferenceContext): Either<List<CompilationError>, MemberBinding> {
      val target = reference.typeReference()
      val memberReference = reference.memberReference()
         ?: return resolveRelationship(target)?.let { relationship ->
            RelationshipBinding(relationship, reference.toCompilationUnit()).right()
         } ?: error(
            ErrorCodes.MEMBER_BINDING_INVALID_TARGET,
            "A field can only be bound to a concept member (eg: Person::EmailAddress) or a relationship, and ${target.text} is not a relationship",
            reference
         )

      if (memberReference.arrayMarker() != null || memberReference.typeReference().arrayMarker() != null) {
         return error(
            ErrorCodes.MEMBER_BINDING_ON_GATHER,
            "${reference.text} can't be bound, as a collection member gathers every field that provides it",
            reference
         )
      }
      return tokenProcessor.typeOrError(target).flatMap { conceptType ->
         if (conceptType !is Concept) {
            return@flatMap error(
               ErrorCodes.MEMBER_BINDING_INVALID_TARGET,
               "${reference.text} can't be bound, as ${target.text} is not a concept. A field can only be bound to a concept member (eg: Person::EmailAddress) or a relationship",
               reference
            )
         }
         tokenProcessor.typeOrError(memberReference.typeReference()).map { memberType ->
            ConceptMemberBinding(conceptType, memberType, reference.toCompilationUnit())
         }
      }
   }

   /**
    * Returns the relationship [reference] names, or null if it doesn't name a relationship.
    */
   private fun resolveRelationship(reference: TypeReferenceContext): Relationship? {
      if (reference.arrayMarker() != null || reference.typeArguments() != null) return null
      return tokenProcessor.resolveImportableToken(reference.qualifiedName(), reference, SymbolKind.RELATIONSHIP)
         .getOrNull() as? Relationship
   }

   private fun error(
      code: ErrorCodes,
      message: String,
      context: ParserRuleContext
   ): Either<List<CompilationError>, Nothing> {
      return listOf(Errors.withCode(code, message, context.toCompilationUnit())).left()
   }
}
