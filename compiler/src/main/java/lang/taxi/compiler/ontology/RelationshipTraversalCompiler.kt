package lang.taxi.compiler.ontology

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import lang.taxi.CompilationError
import lang.taxi.ErrorCodes
import lang.taxi.Errors
import lang.taxi.TaxiParser.ExpressionGroupContext
import lang.taxi.TaxiParser.FunctionCallContext
import lang.taxi.TaxiParser.MemberReferenceContext
import lang.taxi.TaxiParser.ParameterConstraintContext
import lang.taxi.TaxiParser.TypeExpressionContext
import lang.taxi.TaxiParser.TypeMemberDeclarationContext
import lang.taxi.TaxiParser.TypeProjectionContext
import lang.taxi.TaxiParser.TypeReferenceContext
import lang.taxi.accessors.Argument
import lang.taxi.accessors.ProjectionFunctionScope
import lang.taxi.compiler.SymbolKind
import lang.taxi.compiler.TokenProcessor
import lang.taxi.expressions.Expression
import lang.taxi.expressions.ProjectingExpression
import lang.taxi.expressions.RelationshipTraversal
import lang.taxi.expressions.traversalCardinality
import lang.taxi.ontology.Cardinality
import lang.taxi.ontology.Relationship
import lang.taxi.ontology.Satisfaction
import lang.taxi.toCompilationUnit
import lang.taxi.toCompilationUnits
import lang.taxi.types.Arrays
import lang.taxi.types.Concept
import lang.taxi.types.ObjectType
import lang.taxi.types.Type
import org.antlr.v4.runtime.ParserRuleContext
import org.antlr.v4.runtime.RuleContext

/**
 * Compiles a relationship name on the left of `::` in a projection field,
 * eg: `employer: LegalEntityName? = worksFor::LegalEntityName`, and checks the `::` members that follow it.
 *
 * Which concepts take part in the relationship, which models satisfy them, and which realise it,
 * come from [lang.taxi.ontology.Satisfaction].
 */
internal class RelationshipTraversalCompiler(private val tokenProcessor: TokenProcessor) {

   /**
    * Compiles [lhs] as the first step of a relationship traversal from the current projection scope.
    * Returns null if [lhs] doesn't name a relationship, so the caller reports its own error.
    *
    * The relationship is in scope when the projection scope's declared type is a concept that takes part in it,
    * or a model that satisfies a concept that takes part in it.  When several projection scopes are active,
    * the innermost one that qualifies is used.
    */
   fun compileTraversal(
      lhs: ExpressionGroupContext,
      scopes: List<Argument>
   ): Either<List<CompilationError>, RelationshipTraversal>? {
      val typeExpression = lhs.expressionAtom()?.typeExpression() ?: return null
      if (typeExpression.parameterConstraint() != null) return null
      val typeReference = typeExpression.nullableTypeReference().typeReference() ?: return null
      return compileTraversal(typeReference, lhs, scopes)
   }

   /**
    * Compiles [typeReference] as the first step of a relationship traversal from the current projection scope.
    * Returns null if it doesn't name a relationship.  Errors are reported against [context].
    */
   fun compileTraversal(
      typeReference: TypeReferenceContext,
      context: ParserRuleContext,
      scopes: List<Argument>
   ): Either<List<CompilationError>, RelationshipTraversal>? {
      if (typeReference.arrayMarker() != null || typeReference.typeArguments() != null) {
         return null
      }
      val relationship = resolveRelationship(typeReference) ?: return null
      val name = relationship.toQualifiedName().typeName

      // The ontology is only null while types and services are still compiling, which is never inside a query
      val ontology = tokenProcessor.ontologyOrNull
      val projectionScopes = scopes.filterIsInstance<ProjectionFunctionScope>()
      if (projectionScopes.isEmpty() || ontology == null) {
         val example = ontology?.participants(relationship)?.firstOrNull()?.toQualifiedName()?.typeName
            ?: relationship.source?.toQualifiedName()?.typeName ?: "SomeConcept"
         return notInScope(
            "$name is a relationship, and can only be followed in a field of a projection (eg: find { $example } as { field: SomeType = $name::SomeType })",
            context
         )
      }
      if (isInCriteria(context)) {
         return notInScope(
            "$name is a relationship, and can't be followed in criteria. Relationships can only be followed to provide the value of a field in a projection",
            context
         )
      }
      val scope = projectionScopes.lastOrNull { scope -> takesPart(relationship, scopeType(scope), ontology) }
         ?: return notInScope(
            "$name is not in scope here. It can only be followed from a concept that takes part in it (${
               ontology.participants(relationship).joinToString(", ") { it.qualifiedName }.ifEmpty { "there are none" }
            }), or a model that satisfies one, but the projection is over ${projectionScopes.last().type.toQualifiedName().parameterizedName}",
            context
         )

      val (signature, realisation) = when (val scopeType = scopeType(scope)) {
         is Concept -> ontology.effectiveSignature(relationship, listOf(scopeType)) to null
         is ObjectType -> ontology.effectiveSignature(relationship, ontology.declaredConcepts(scopeType)) to
            ontology.realisationOf(scopeType, relationship).getOrNull()

         else -> error("A scope of type ${scopeType::class.simpleName} can't be the source of a relationship")
      }
      return RelationshipTraversal(relationship, scope, signature, realisation, context.toCompilationUnits()).right()
   }

   /**
    * Compiles a relationship that follows another in a traversal, eg: `hasAddress` in `isIssuedBy::hasAddress::PostalCode`.
    * Returns null if [memberReference] doesn't name a relationship, so it's compiled as a type.
    *
    * When the previous step has a target, the relationship is followed from that target concept, which must take
    * part in it.  When it has none, nothing says what the step starts from, so the relationship only has to exist
    * and have a concept that takes part in it.
    *
    * When the name is also a type, and the relationship can't be followed here, the caller compiles it as the type
    * instead - see [namesType].
    */
   fun compileNextStep(
      previous: RelationshipTraversal,
      memberReference: MemberReferenceContext
   ): Either<List<CompilationError>, RelationshipTraversal>? {
      val typeReference = memberReference.typeReference()
      if (typeReference.typeArguments() != null) return null
      val relationship = resolveRelationship(typeReference) ?: return null
      val name = relationship.toQualifiedName().typeName
      if (memberReference.arrayMarker() != null || typeReference.arrayMarker() != null) {
         return notInScope(
            "$name is a relationship, so it can't gather with []. Gather on the type at the end of the traversal instead (eg: ::$name::SomeType[])",
            memberReference
         )
      }
      val ontology = tokenProcessor.ontology
      val source = previous.targetConstraint?.type as? Concept
      val signature = if (source != null) {
         if (!ontology.takesPart(source, relationship)) {
            return notInScope(
               "$name can't be followed from ${source.qualifiedName}, which ${previous.relationship.toQualifiedName().typeName} leads to, as ${source.qualifiedName} doesn't take part in it. Concepts that take part in $name: ${
                  ontology.participants(relationship).joinToString(", ") { it.qualifiedName }.ifEmpty { "none" }
               }",
               memberReference
            )
         }
         ontology.effectiveSignature(relationship, listOf(source))
      } else {
         if (ontology.participants(relationship).isEmpty()) {
            return notInScope(
               "$name can't be followed, as no concept takes part in it",
               memberReference
            )
         }
         ontology.effectiveSignature(relationship, emptyList())
      }
      return RelationshipTraversal(
         relationship,
         previous.scope,
         signature,
         realisation = null,
         compilationUnits = (memberReference.parent as ParserRuleContext).toCompilationUnits(),
         sourceType = source,
         previous = previous
      ).right()
   }

   /**
    * The error for a traversal that ends in a relationship with no target, eg: `issuer : isIssuedBy`.
    * Nothing says what that would be, so the query must name the type it wants: `isIssuedBy::LegalEntityName`.
    * Returns null when [traversal] has a target.
    */
   fun untypedError(traversal: RelationshipTraversal, context: ParserRuleContext): CompilationError? {
      if (traversal.targetConstraint != null) return null
      val name = traversal.relationship.toQualifiedName().typeName
      val from = traversal.sourceType?.let { " from ${it.toQualifiedName().parameterizedName}" } ?: ""
      return Errors.withCode(
         ErrorCodes.RELATIONSHIP_TRAVERSAL_UNTYPED,
         "$name has no target$from, so nothing says what this field would be. Name the type to fetch through it (eg: $name::SomeType)",
         context.toCompilationUnit()
      )
   }

   /**
    * The error for a relationship name used on its own as a field's type or value, when it has no target -
    * eg: `issuer : isIssuedBy`.  Returns null when [typeReference] isn't a relationship that can be followed from
    * here, or when it has a target, so the caller reports its own error.
    */
   fun untypedError(typeReference: TypeReferenceContext, context: ParserRuleContext, scopes: List<Argument>): CompilationError? {
      val traversal = compileTraversal(typeReference, context, scopes)?.getOrNull() ?: return null
      return untypedError(traversal, context)
   }

   /**
    * Checks a `::Member` that follows a relationship traversal (directly, or after other members).
    * Returns null when [source] isn't part of a traversal.
    *
    * - After a relationship or member that gathers (`[]`), the member must gather too.
    * - When the relationship's target is a concept, the first member must be a member of that concept.
    * - When its target is a semantic type (as a concept narrowing it can make it), the member must be that type,
    *   or a type it inherits from.
    * - When it has none, the member must be a semantic type.  Whether it can be reached is left to the query planner.
    *
    * Type aliases are looked through, so an alias of a model is treated as the model.
    */
   fun checkMember(
      source: Expression?,
      memberType: Type,
      memberReference: MemberReferenceContext
   ): CompilationError? {
      val sourceCardinality = source?.traversalCardinality() ?: return null
      val gathers = memberReference.arrayMarker() != null || memberReference.typeReference().arrayMarker() != null
      val member = Arrays.unwrapPossibleArrayType(memberType)
      val memberName = member.toQualifiedName().parameterizedName
      if (sourceCardinality == Cardinality.Many && !gathers) {
         return Errors.withCode(
            ErrorCodes.TRAVERSAL_SCALAR_AFTER_COLLECTION,
            "${memberReference.text} follows a collection, so it must gather every value. Use ::$memberName[]",
            memberReference.toCompilationUnit()
         )
      }
      if (source !is RelationshipTraversal) return null
      val target = source.targetConstraint?.type
      val resolvedMember = member.resolveAliases()
      val relationshipName = source.relationship.toQualifiedName().typeName
      val from = source.sourceType?.toQualifiedName()?.parameterizedName
      if (target == null) {
         val isSemanticType = resolvedMember !is Concept && (resolvedMember !is ObjectType || resolvedMember.isScalar)
         return if (isSemanticType) null else Errors.withCode(
            ErrorCodes.RELATIONSHIP_TRAVERSAL_UNTYPED,
            "$relationshipName has no target${from?.let { " from $it" } ?: ""}, so it can only be followed to a semantic type (eg: $relationshipName::LegalEntityName). Following it to a ${
               if (resolvedMember is Concept) "concept" else "model"
            }, such as $memberName, isn't supported yet",
            memberReference.toCompilationUnit()
         )
      }
      if (target !is Concept) {
         // The relationship leads to a semantic type, so the member is that type, or one it inherits from
         if (target.resolveAliases().isAssignableTo(resolvedMember)) return null
         val targetName = target.toQualifiedName().parameterizedName
         return Errors.withCode(
            ErrorCodes.CONCEPT_MEMBER_NOT_FOUND,
            "$memberName can't be reached through $relationshipName, which leads to $targetName from ${from ?: "here"}. Follow it to $targetName, or a type $targetName inherits from",
            memberReference.toCompilationUnit()
         )
      }
      return if (isConceptMember(target, resolvedMember)) null else Errors.withCode(
         ErrorCodes.CONCEPT_MEMBER_NOT_FOUND,
         "$memberName is not a member of ${target.qualifiedName}, which ${source.relationship.qualifiedName} leads to from ${from ?: "here"}. Available members are: ${
            tokenProcessor.ontology.effectiveMembers(target).members.joinToString()
         }",
         memberReference.toCompilationUnit()
      )
   }

   /**
    * Checks the projection of a relationship traversal, eg: `hasHolders as LegalEntityName[]`.
    * Returns null when the projection is fine, or when [projecting] doesn't project a traversal.
    *
    * After a traversal that gathers, each value is projected in turn, so the projection must build a collection
    * (`as T[]`).  Building a single value from the whole collection isn't supported.
    */
   fun checkProjection(
      projecting: ProjectingExpression,
      input: ParserRuleContext,
      typeProjection: TypeProjectionContext,
      context: ParserRuleContext
   ): CompilationError? {
      val sourceCardinality = projecting.expression.traversalCardinality() ?: return null
      val projectedType = projecting.projection.projectedType
      if (sourceCardinality != Cardinality.Many || Arrays.isArray(projectedType)) return null
      val suggestion = if (typeProjection.anonymousTypeDefinition() != null) "as { ... }[]" else "as ${projectedType.toQualifiedName().parameterizedName}[]"
      return Errors.withCode(
         ErrorCodes.TRAVERSAL_SCALAR_AFTER_COLLECTION,
         "${input.text} gives a collection, so each of its values must be projected. Use $suggestion",
         context.toCompilationUnit()
      )
   }

   /**
    * Checks that a field's value, when it's a relationship traversal, has a cardinality the field accepts:
    * a traversal that may give no value needs a `T?` field, and one that gathers needs a `T[]` field.
    */
   fun checkFieldCardinality(
      value: Expression?,
      fieldType: Type,
      fieldNullable: Boolean,
      context: ParserRuleContext
   ): CompilationError? {
      if (value == null) return null
      val provided = value.traversalCardinality() ?: return null
      val declared = Cardinality.of(fieldType, fieldNullable)
      declared.rejects(provided, collectionOnly = true) ?: return null
      return Errors.withCode(
         ErrorCodes.TRAVERSAL_CARDINALITY_MISMATCH,
         "This field is declared as ${declared.describe(Arrays.unwrapPossibleArrayType(fieldType))} (${declared.description}), but the relationship gives ${provided.describe(Arrays.unwrapPossibleArrayType(value.returnType))} (${provided.description})",
         context.toCompilationUnit()
      )
   }

   private fun resolveRelationship(typeReference: TypeReferenceContext): Relationship? {
      val relationship = tokenProcessor
         .resolveImportableToken(typeReference.qualifiedName(), typeReference, SymbolKind.RELATIONSHIP)
         .getOrNull() as? Relationship ?: return null
      // A relationship that didn't compile has already been reported
      return relationship.takeIf { it.isDefined }
   }

   /**
    * True if [typeReference] also names a type, eg: a type `isIssuedBy` in one namespace, and a relationship
    * `isIssuedBy` imported from another.
    */
   fun namesType(typeReference: TypeReferenceContext): Boolean {
      return tokenProcessor.resolveImportableToken(typeReference.qualifiedName(), typeReference, SymbolKind.TYPE)
         .getOrNull() is Type
   }

   /**
    * True if [typeReference] names a relationship.
    */
   fun namesRelationship(typeReference: TypeReferenceContext): Boolean = resolveRelationship(typeReference) != null

   private fun isConceptMember(concept: Concept, type: Type): Boolean {
      return tokenProcessor.ontology.effectiveMembers(concept).members.any { member -> member.type.isAssignableTo(type) }
   }

   private fun scopeType(scope: Argument): Type = Arrays.unwrapPossibleArrayType(scope.type)

   private fun takesPart(relationship: Relationship, scopeType: Type, ontology: Satisfaction): Boolean {
      return when (scopeType) {
         is Concept -> ontology.takesPart(scopeType, relationship)
         is ObjectType -> ontology.declaredConcepts(scopeType).any { concept ->
            ontology.takesPart(concept, relationship) && ontology.satisfies(scopeType, concept)
         }
         else -> false
      }
   }

   /**
    * True if [context] sits inside criteria - eg: `Person(worksFor::LegalEntityName == 'Acme')` -
    * within the current field.
    */
   private fun isInCriteria(context: RuleContext): Boolean {
      return generateSequence(context.parent) { it.parent }
         .takeWhile { it !is TypeMemberDeclarationContext }
         .any { ancestor ->
            when (ancestor) {
               is ParameterConstraintContext -> (ancestor.parent as? TypeExpressionContext)
                  ?.nullableTypeReference()?.typeReference()?.qualifiedName()?.text?.let { namesType(it, ancestor) } ?: true

               is FunctionCallContext -> namesType(ancestor.qualifiedName().text, ancestor)
               else -> false
            }
         }
   }

   /**
    * True if [name] is a type, rather than a function.  `Person(...)` gives criteria, `concat(...)` calls a function.
    */
   private fun namesType(name: String, context: ParserRuleContext): Boolean {
      return tokenProcessor.findInSymbolTree(name, context, compileIfRequired = false)
         .getOrNull()?.singleOrNull()?.value is Type
   }

   private fun notInScope(message: String, context: ParserRuleContext): Either<List<CompilationError>, Nothing> {
      return listOf(Errors.withCode(ErrorCodes.UNRESOLVED_TYPE, message, context.toCompilationUnit())).left()
   }
}
