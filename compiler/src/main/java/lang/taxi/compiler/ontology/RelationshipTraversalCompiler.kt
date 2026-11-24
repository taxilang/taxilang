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
import lang.taxi.accessors.Argument
import lang.taxi.accessors.ProjectionFunctionScope
import lang.taxi.compiler.SymbolKind
import lang.taxi.compiler.TokenProcessor
import lang.taxi.expressions.Expression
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
    * Compiles [lhs] as a relationship traversal from the current projection scope.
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
      val typeReference = typeExpression.nullableTypeReference().typeReference() ?: return null
      if (typeReference.arrayMarker() != null || typeReference.typeArguments() != null || typeExpression.parameterConstraint() != null) {
         return null
      }
      val relationship = tokenProcessor
         .resolveImportableToken(typeReference.qualifiedName(), typeReference, SymbolKind.RELATIONSHIP)
         .getOrNull() as? Relationship ?: return null
      // A relationship that didn't compile has already been reported
      if (!relationship.isDefined) return null
      val name = relationship.toQualifiedName().typeName

      // The ontology is only null while types and services are still compiling, which is never inside a query
      val ontology = tokenProcessor.ontologyOrNull
      val projectionScopes = scopes.filterIsInstance<ProjectionFunctionScope>()
      if (projectionScopes.isEmpty() || ontology == null) {
         val example = ontology?.participants(relationship)?.firstOrNull()?.toQualifiedName()?.typeName
            ?: relationship.source?.toQualifiedName()?.typeName ?: "SomeConcept"
         return notInScope(
            "$name is a relationship, and can only be followed in a field of a projection (eg: find { $example } as { field: SomeType = $name::SomeType })",
            lhs
         )
      }
      if (isInCriteria(lhs)) {
         return notInScope(
            "$name is a relationship, and can't be followed in criteria. Relationships can only be followed to provide the value of a field in a projection",
            lhs
         )
      }
      val scope = projectionScopes.lastOrNull { scope -> takesPart(relationship, scopeType(scope), ontology) }
         ?: return notInScope(
            "$name is not in scope here. It can only be followed from a concept that takes part in it (${
               ontology.participants(relationship).joinToString(", ") { it.qualifiedName }.ifEmpty { "there are none" }
            }), or a model that satisfies one, but the projection is over ${projectionScopes.last().type.toQualifiedName().parameterizedName}",
            lhs
         )

      val (signature, realisation) = when (val scopeType = scopeType(scope)) {
         is Concept -> ontology.effectiveSignature(relationship, listOf(scopeType)) to null
         is ObjectType -> ontology.effectiveSignature(relationship, ontology.declaredConcepts(scopeType)) to
            ontology.realisationOf(scopeType, relationship).getOrNull()

         else -> error("A scope of type ${scopeType::class.simpleName} can't be the source of a relationship")
      }
      // Only when the relationship's target didn't compile, or nothing gives it a target, which has already been reported
      if (signature.targets.isEmpty()) return null
      return RelationshipTraversal(relationship, scope, signature, realisation, lhs.toCompilationUnits()).right()
   }

   /**
    * Checks a `::Member` that follows a relationship traversal (directly, or after other members).
    * Returns null when [source] isn't part of a traversal.
    *
    * - After a relationship or member that gathers (`[]`), the member must gather too.
    * - The first member must be a member of the relationship's target concept.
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
      val targets = source.signature.targets.mapNotNull { it.target.type as? Concept }
      val isMember = targets.any { target -> isConceptMember(target, member) }
      return if (isMember) null else Errors.withCode(
         ErrorCodes.CONCEPT_MEMBER_NOT_FOUND,
         "$memberName is not a member of ${targets.joinToString(" or ") { it.qualifiedName }}, which ${source.relationship.qualifiedName} leads to from ${source.scope.type.toQualifiedName().parameterizedName}. Available members are: ${
            targets.flatMap { tokenProcessor.ontology.effectiveMembers(it).members }.joinToString()
         }",
         memberReference.toCompilationUnit()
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
