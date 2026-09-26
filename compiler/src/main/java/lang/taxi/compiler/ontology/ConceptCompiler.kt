package lang.taxi.compiler.ontology

import arrow.core.Either
import arrow.core.flatMap
import arrow.core.left
import arrow.core.right
import lang.taxi.CompilationError
import lang.taxi.ErrorCodes
import lang.taxi.Errors
import lang.taxi.Namespace
import lang.taxi.TaxiParser.ConceptDeclarationContext
import lang.taxi.TaxiParser.ConceptMemberContext
import lang.taxi.compiler.SymbolKind
import lang.taxi.compiler.TokenProcessor
import lang.taxi.ontology.Relationship
import lang.taxi.toCompilationUnit
import lang.taxi.types.Arrays
import lang.taxi.types.Concept
import lang.taxi.types.ConceptDefinition
import lang.taxi.types.ConceptMember
import lang.taxi.types.ConceptRestriction
import lang.taxi.types.SumType

/**
 * Compiles a `concept` declaration.
 *
 * Errors in individual members are reported, and the member is left out, so that the concept itself
 * is still defined and other declarations referring to it don't report errors of their own.
 */
class ConceptCompiler(private val tokenProcessor: TokenProcessor) {

   fun compileConcept(
      namespace: Namespace,
      conceptName: String,
      ctx: ConceptDeclarationContext
   ): Either<List<CompilationError>, Concept> {
      val parents = parseParentConcepts(namespace, ctx)
      tokenProcessor.checkForCircularTypeInheritance(conceptName, ctx, parents)?.let { circularInheritanceError ->
         return listOf(circularInheritanceError).left()
      }

      val errors = mutableListOf<CompilationError>()
      val (restrictionContexts, memberContexts) = ctx.conceptBody().conceptMember()
         .partition { member -> member.identifier() != null }
      val members = compileMembers(conceptName, memberContexts, errors)
      val restrictions = restrictionContexts.mapNotNull { restrictionContext ->
         compileRestriction(conceptName, parents, restrictionContext)
            .fold({ errors.addAll(it); null }, { it })
      }

      val definition = ConceptDefinition(
         members = members,
         restrictions = restrictions,
         inheritsFrom = parents,
         annotations = tokenProcessor.collateAnnotations(ctx.annotation()),
         typeDoc = tokenProcessor.parseTypeDoc(ctx.typeDoc()),
         compilationUnit = ctx.toCompilationUnit()
      )
      tokenProcessor.errors.addAll(errors)
      return tokenProcessor.typeSystem.register(Concept(conceptName, definition)).right()
   }

   /**
    * Parses the concepts listed after `inherits`.  A concept may only inherit from other concepts.
    */
   private fun parseParentConcepts(namespace: Namespace, ctx: ConceptDeclarationContext): List<Concept> {
      val inheritedTypes = ctx.listOfInheritedTypes()?.typeReference() ?: return emptyList()
      return inheritedTypes.mapNotNull { typeReference ->
         tokenProcessor.parseInheritedType(namespace, typeReference) { inheritedType ->
            if (inheritedType is Concept) {
               inheritedType.right()
            } else {
               listOf(
                  Errors.withCode(
                     ErrorCodes.CONCEPT_INHERITS_NON_CONCEPT,
                     "Concept ${ctx.identifier().text} cannot inherit from ${inheritedType.toQualifiedName().shortDisplayName}, as it is not a concept. Concepts can only inherit from other concepts",
                     typeReference.toCompilationUnit()
                  )
               ).left()
            }
         } as Concept?
      }.distinct()
   }

   private fun compileMembers(
      conceptName: String,
      memberContexts: List<ConceptMemberContext>,
      errors: MutableList<CompilationError>
   ): List<ConceptMember> {
      // A member type may only appear once, whatever its cardinality
      val memberTypeNames = mutableSetOf<String>()
      return memberContexts.mapNotNull { memberContext ->
         val member = compileMember(conceptName, memberContext).fold({ errors.addAll(it); null }, { it })
            ?: return@mapNotNull null
         val memberType = Arrays.unwrapPossibleArrayType(member.type)
         if (!memberTypeNames.add(memberType.qualifiedName)) {
            errors.add(
               Errors.withCode(
                  ErrorCodes.CONCEPT_DUPLICATE_MEMBER,
                  "Concept $conceptName declares ${memberType.toQualifiedName().shortDisplayName} more than once. A type can only be a member of a concept once",
                  memberContext.toCompilationUnit()
               )
            )
            null
         } else {
            member
         }
      }
   }

   private fun compileMember(
      conceptName: String,
      memberContext: ConceptMemberContext
   ): Either<List<CompilationError>, ConceptMember> {
      val typeReference = memberContext.nullableTypeReference()
      if (typeReference.typeReference() == null) {
         return invalidMemberType(conceptName, typeReference.text, memberContext)
      }
      return tokenProcessor.parseTypeOrUnionType(typeReference).mapLeft { errors ->
         relationshipWithoutTarget(conceptName, memberContext) ?: errors
      }.flatMap { memberType ->
         if (memberType is SumType || !isScalarEnumOrConcept(memberType)) {
            invalidMemberType(conceptName, memberType.toQualifiedName().shortDisplayName, memberContext)
         } else {
            ConceptMember(
               type = memberType,
               nullable = typeReference.Nullable() != null,
               typeDoc = tokenProcessor.parseTypeDoc(memberContext.typeDoc()),
               annotations = tokenProcessor.collateAnnotations(memberContext.annotation())
            ).right()
         }
      }
   }

   /**
    * Returns an error if the member is a bare relationship name (eg: `hasIssuer`) rather than a type.
    * A relationship can only appear in a concept as a restriction, with a target: `hasIssuer -> BondIssuer`.
    */
   private fun relationshipWithoutTarget(conceptName: String, memberContext: ConceptMemberContext): List<CompilationError>? {
      val typeReference = memberContext.nullableTypeReference().typeReference() ?: return null
      val relationship = tokenProcessor.resolveImportableToken(typeReference.qualifiedName(), typeReference, SymbolKind.RELATIONSHIP)
         .getOrNull() as? Relationship ?: return null
      return listOf(
         Errors.withCode(
            ErrorCodes.CONCEPT_RELATIONSHIP_MEMBER_NEEDS_TARGET,
            "Concept $conceptName lists ${relationship.toQualifiedName().shortDisplayName} as a member, but it is a relationship. A concept can restrict a relationship's target (eg: ${typeReference.text} -> SomeConcept), but can't require a model to hold it",
            memberContext.toCompilationUnit()
         )
      )
   }

   private fun invalidMemberType(
      conceptName: String,
      typeName: String,
      memberContext: ConceptMemberContext
   ): Either<List<CompilationError>, Nothing> {
      return listOf(
         Errors.withCode(
            ErrorCodes.CONCEPT_MEMBER_INVALID_TYPE,
            "Concept $conceptName has a member of type $typeName, which isn't permitted. Concept members must be scalar types, enums or other concepts. Models, unions and intersections can't be used",
            memberContext.toCompilationUnit()
         )
      ).left()
   }

   /**
    * Compiles a member that narrows a relationship, such as `hasIssuer -> BondIssuer`.
    * The relationship must start from this concept, or one of the concepts it inherits from.
    */
   private fun compileRestriction(
      conceptName: String,
      parents: List<Concept>,
      restrictionContext: ConceptMemberContext
   ): Either<List<CompilationError>, ConceptRestriction> {
      val relationshipName = restrictionContext.identifier().text
      fun notApplicable(reason: String) = listOf(
         Errors.withCode(
            ErrorCodes.CONCEPT_RESTRICTION_NOT_APPLICABLE,
            "Concept $conceptName cannot restrict $relationshipName, as $reason",
            restrictionContext.toCompilationUnit()
         )
      ).left()

      val relationship = tokenProcessor.resolveImportableToken(relationshipName, restrictionContext, SymbolKind.RELATIONSHIP)
         .getOrNull() as? Relationship
         ?: return notApplicable("$relationshipName is not a valid relationship")

      val source = relationship.source ?: return notApplicable("its source concept could not be resolved")
      val conceptAndAncestors = listOf(conceptName) +
         (parents + parents.flatMap { it.allInheritedTypes }).map { it.qualifiedName }
      if (source.qualifiedName !in conceptAndAncestors) {
         return notApplicable(
            "${relationship.qualifiedName} starts from ${source.toQualifiedName().shortDisplayName}, which is neither $conceptName nor a concept it inherits from"
         )
      }

      val targetReference = restrictionContext.nullableTypeReference()
      return tokenProcessor.parseTypeOrUnionType(targetReference).map { targetType ->
         ConceptRestriction(
            relationship = relationship,
            targetType = targetType,
            nullable = targetReference.Nullable() != null,
            typeDoc = tokenProcessor.parseTypeDoc(restrictionContext.typeDoc()),
            annotations = tokenProcessor.collateAnnotations(restrictionContext.annotation())
         )
      }
   }
}
