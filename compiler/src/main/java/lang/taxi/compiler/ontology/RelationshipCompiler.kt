package lang.taxi.compiler.ontology

import arrow.core.Either
import arrow.core.flatMap
import arrow.core.left
import arrow.core.right
import lang.taxi.CompilationError
import lang.taxi.ErrorCodes
import lang.taxi.Errors
import lang.taxi.Namespace
import lang.taxi.TaxiParser.RelationshipDeclarationContext
import lang.taxi.compiler.TokenProcessor
import lang.taxi.ontology.Relationship
import lang.taxi.ontology.RelationshipDefinition
import lang.taxi.toCompilationUnit
import lang.taxi.types.Arrays
import lang.taxi.types.Concept

/**
 * Compiles a `relationship` declaration, eg: `relationship worksFor: Person -> LegalEntity?`
 *
 * The source must be a single concept.  The target must be a concept, and may be optional (`?`) or a collection (`[]`).
 * Both can be left out (eg: `relationship isIssuedBy -> Issuer[]`, or `relationship isIssuedBy`): the concepts that
 * take part in the relationship then list it in their bodies, and give the target there.
 */
class RelationshipCompiler(private val tokenProcessor: TokenProcessor) {

   fun compileRelationship(
      namespace: Namespace,
      qualifiedName: String,
      ctx: RelationshipDeclarationContext
   ): Either<List<CompilationError>, Relationship> {
      val relationshipName = ctx.identifier().text
      val sourceReference = ctx.typeReference()
      val source = if (sourceReference == null) null.right() else tokenProcessor.parseType(namespace, sourceReference).flatMap { sourceType ->
         if (sourceType is Concept) {
            sourceType.right()
         } else {
            listOf(
               Errors.withCode(
                  ErrorCodes.RELATIONSHIP_INVALID_SOURCE,
                  "Relationship $relationshipName must start from a single concept, but starts from ${sourceType.toQualifiedName().shortDisplayName}. Arrays, models and other types can't be used as the source of a relationship",
                  sourceReference.toCompilationUnit()
               )
            ).left()
         }
      }

      val targetReference = ctx.nullableTypeReference()
      fun invalidTarget(targetName: String) = listOf(
         Errors.withCode(
            ErrorCodes.RELATIONSHIP_INVALID_TARGET,
            "Relationship $relationshipName must point to a concept, but points to $targetName. Models, unions, intersections and other types can't be used as the target of a relationship",
            targetReference.toCompilationUnit()
         )
      ).left()
      // Unions and intersections are rejected before they're compiled, as they can't be made up of concepts
      val target = if (targetReference == null) {
         null.right()
      } else if (targetReference.typeReference() == null) {
         invalidTarget(targetReference.text)
      } else {
         tokenProcessor.parseType(namespace, targetReference.typeReference()).flatMap { targetType ->
            if (Arrays.unwrapPossibleArrayType(targetType) is Concept) {
               targetType.right()
            } else {
               invalidTarget(targetType.toQualifiedName().shortDisplayName)
            }
         }
      }

      // Report problems with both ends together
      val errors = source.fold({ it }, { emptyList() }) + target.fold({ it }, { emptyList() })
      if (errors.isNotEmpty()) {
         return errors.left()
      }

      // The body is reserved for attributes of relationships (such as an inverse), which aren't supported yet.
      // Content in the body is reported, but doesn't stop the relationship being defined.
      // This is checked once both ends are valid, as a relationship with invalid ends can be compiled more than once.
      val body = ctx.relationshipBody()
      if (body != null && body.childCount > 2) {
         tokenProcessor.errors.add(
            Errors.withCode(
               ErrorCodes.RELATIONSHIP_BODY_UNSUPPORTED,
               "Relationship $relationshipName has content in its body, which isn't supported yet. A relationship's body must be empty, or left out",
               body.toCompilationUnit()
            )
         )
      }

      val definition = RelationshipDefinition(
         source = source.getOrNull(),
         target = target.getOrNull(),
         targetNullable = targetReference?.Nullable() != null,
         annotations = tokenProcessor.collateAnnotations(ctx.annotation()),
         typeDoc = tokenProcessor.parseTypeDoc(ctx.typeDoc()),
         compilationUnit = ctx.toCompilationUnit()
      )
      return tokenProcessor.typeSystem.register(Relationship(qualifiedName, definition)).right()
   }
}
