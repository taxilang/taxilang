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
import lang.taxi.types.ConceptParticipation
import lang.taxi.types.ConceptRestriction
import lang.taxi.types.SumType
import lang.taxi.types.Type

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
      val (restrictionContexts, otherContexts) = ctx.conceptBody().conceptMember()
         .partition { member -> member.qualifiedName() != null }
      // A bare name is a relationship the concept takes part in, if there's a relationship with that name.
      // Otherwise it's a type.  A short name that's both is reported, and left out.
      val (ambiguousContexts, unambiguousContexts) = otherContexts.partition { isAmbiguousName(it) }
      ambiguousContexts.forEach { errors.add(ambiguousNameError(conceptName, it)) }
      val participations = unambiguousContexts.mapNotNull { compileParticipation(conceptName, it, errors) }
      val memberContexts = unambiguousContexts.filterNot { isRelationshipName(it) }
      val members = compileMembers(conceptName, memberContexts, errors)
      val restrictions = restrictionContexts.mapNotNull { restrictionContext ->
         compileRestriction(conceptName, restrictionContext)
            .fold({ errors.addAll(it); null }, { it })
      }
      checkRelationshipsListedOnce(conceptName, participations.map { it.relationship } + restrictions.map { it.relationship }, ctx, errors)

      val definition = ConceptDefinition(
         members = members,
         restrictions = restrictions,
         inheritsFrom = parents,
         participations = participations,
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
      return tokenProcessor.parseTypeOrUnionType(typeReference).flatMap { memberType ->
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

   private fun resolveRelationship(memberContext: ConceptMemberContext): Relationship? {
      val typeReference = memberContext.nullableTypeReference()?.typeReference() ?: return null
      if (typeReference.typeArguments() != null) return null
      return tokenProcessor.resolveImportableToken(typeReference.qualifiedName(), typeReference, SymbolKind.RELATIONSHIP)
         .getOrNull() as? Relationship
   }

   private fun isRelationshipName(memberContext: ConceptMemberContext): Boolean = resolveRelationship(memberContext) != null

   /**
    * True if the member is a short name that's both a relationship and a type, eg: a relationship `isIssuedBy`
    * imported from one namespace, and a type `isIssuedBy` from another.
    */
   private fun isAmbiguousName(memberContext: ConceptMemberContext): Boolean {
      val typeReference = memberContext.nullableTypeReference()?.typeReference() ?: return false
      if (typeReference.qualifiedName().text.contains(".") || !isRelationshipName(memberContext)) return false
      return tokenProcessor.resolveImportableToken(typeReference.qualifiedName(), typeReference, SymbolKind.TYPE)
         .getOrNull() is Type
   }

   private fun ambiguousNameError(conceptName: String, memberContext: ConceptMemberContext): CompilationError {
      val typeReference = memberContext.nullableTypeReference().typeReference()
      val name = typeReference.qualifiedName().text
      val relationship = resolveRelationship(memberContext)!!.qualifiedName
      val type = (tokenProcessor.resolveImportableToken(typeReference.qualifiedName(), typeReference, SymbolKind.TYPE)
         .getOrNull() as Type).qualifiedName
      return Errors.withCode(
         ErrorCodes.CONCEPT_MEMBER_NAME_AMBIGUOUS,
         "In concept $conceptName, $name is ambiguous: it could be relationship $relationship or type $type. Use the qualified name of the one you mean",
         memberContext.toCompilationUnit()
      )
   }

   /**
    * Compiles a bare relationship name in a concept body (eg: `isIssuedBy`), which says the concept takes part
    * in the relationship.  Relationship names are resolved before type names.
    * Returns null if the member isn't a relationship name, or isn't valid (and reports why).
    *
    * A relationship listed like this isn't a member: a model that satisfies the concept doesn't need to hold it.
    */
   private fun compileParticipation(
      conceptName: String,
      memberContext: ConceptMemberContext,
      errors: MutableList<CompilationError>
   ): ConceptParticipation? {
      val relationship = resolveRelationship(memberContext) ?: return null
      val typeReference = memberContext.nullableTypeReference()
      if (typeReference.Nullable() != null || typeReference.typeReference().arrayMarker() != null) {
         val name = relationship.toQualifiedName().shortDisplayName
         errors.add(
            Errors.withCode(
               ErrorCodes.CONCEPT_MEMBER_INVALID_TYPE,
               "Concept $conceptName lists relationship $name with a cardinality. To narrow a relationship's cardinality, give its target: $name -> SomeConcept?",
               memberContext.toCompilationUnit()
            )
         )
         return null
      }
      return ConceptParticipation(
         relationship = relationship,
         typeDoc = tokenProcessor.parseTypeDoc(memberContext.typeDoc()),
         annotations = tokenProcessor.collateAnnotations(memberContext.annotation())
      )
   }

   /**
    * A relationship can only be listed once in a concept body, either on its own or with a target.
    */
   private fun checkRelationshipsListedOnce(
      conceptName: String,
      relationships: List<Relationship>,
      ctx: ConceptDeclarationContext,
      errors: MutableList<CompilationError>
   ) {
      relationships.groupBy { it.qualifiedName }
         .filterValues { it.size > 1 }
         .keys
         .forEach { relationshipName ->
            errors.add(
               Errors.withCode(
                  ErrorCodes.CONCEPT_DUPLICATE_MEMBER,
                  "Concept $conceptName lists relationship ${relationships.first { it.qualifiedName == relationshipName }.toQualifiedName().shortDisplayName} more than once. List it once, either on its own or with a target",
                  ctx.identifier().toCompilationUnit()
               )
            )
         }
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
    * Compiles a member that narrows a relationship, such as `hasIssuer -> BondIssuer` or `fbc.hasIssuer -> BondIssuer`.
    * Narrowing a relationship makes the concept take part in it, so the relationship doesn't need to start
    * from this concept.
    */
   private fun compileRestriction(
      conceptName: String,
      restrictionContext: ConceptMemberContext
   ): Either<List<CompilationError>, ConceptRestriction> {
      val relationshipName = restrictionContext.qualifiedName().text
      val relationship = tokenProcessor.resolveImportableToken(restrictionContext.qualifiedName(), restrictionContext, SymbolKind.RELATIONSHIP)
         .getOrNull() as? Relationship
         ?: return listOf(
            Errors.withCode(
               ErrorCodes.CONCEPT_RESTRICTION_NOT_A_RELATIONSHIP,
               "Concept $conceptName cannot narrow $relationshipName, as $relationshipName is not a relationship",
               restrictionContext.toCompilationUnit()
            )
         ).left()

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
