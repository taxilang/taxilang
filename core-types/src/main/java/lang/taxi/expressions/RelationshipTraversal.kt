package lang.taxi.expressions

import lang.taxi.accessors.Argument
import lang.taxi.ontology.Cardinality
import lang.taxi.ontology.EffectiveMember
import lang.taxi.ontology.EffectiveSignature
import lang.taxi.ontology.Relationship
import lang.taxi.ontology.RelationshipRealisation
import lang.taxi.types.ArrayType
import lang.taxi.types.Arrays
import lang.taxi.types.CompilationUnit
import lang.taxi.types.MemberTypeReferenceExpression
import lang.taxi.types.PrimitiveType
import lang.taxi.types.Type

/**
 * One step of following relationships from the current projection scope.
 * eg: `worksFor` in `employer: LegalEntityName? = worksFor::LegalEntityName`
 *
 * A traversal can follow several relationships in turn, without naming the concepts in between:
 * `isIssuedBy::hasAddress::PostalCode` is two steps.  Each step is a `RelationshipTraversal`, and points
 * back to the step before it with [previous].  A `::Member` at the end is an ordinary
 * [MemberTypeReferenceExpression], whose source expression is the last step.
 *
 * A traversal can also be projected with `as`: `isIssuedBy as LegalEntityName`.  That's a [ProjectingExpression]
 * whose input is the last step, and it projects the target end itself.  The value is built starting from the
 * target end only, not from the facts of the projection scope the field sits in.
 *
 * For each step:
 * - [sourceType] is the type the step starts from.  For the first step, it's the projection scope's declared
 *   type (eg: `Person` in `find { Person } as { ... }`), not the model found at runtime.  For a later step, it's
 *   the previous step's target concept, or null when the previous step has no target.
 * - [relationship] is the relationship followed.  It's identified by its qualified name, and any `@Iri`
 *   is among its annotations.
 * - [targetConstraint] is what the target end must be, when the relationship as seen from [sourceType] has a
 *   single target.  It's null when nothing says what's at the other end - the relationship has no target and
 *   nothing narrows it, or narrowings from unrelated concepts leave no single target.  The type then comes from
 *   [requestedType], and working out how to reach it is left to the query planner.
 * - [requestedType] is set on the last step, when the traversal ends in a type: `LegalEntityName` in
 *   `isIssuedBy::LegalEntityName`.  It's null on earlier steps, and when the traversal ends in a relationship.
 *
 * Also:
 * - [scope] is the projection scope the first step is followed from.  It's the same for every step.
 * - [signature] is the relationship as seen from [sourceType]: its targets and cardinality, after any restrictions.
 *   When [sourceType] is null, it's the relationship's own declaration.
 * - [realisation] is set on the first step when the scope's type is a model that realises the relationship.
 *   The target end is then read from the scope's value itself - from a field, or from the value's own fields when
 *   it's flat.  When it's null, a model that realises the relationship has to be found:
 *   see `Satisfaction.realisers(signature)`.
 *
 * A relationship is never called: nothing is invoked to evaluate this, other than finding a realiser.
 */
data class RelationshipTraversal(
   val relationship: Relationship,
   val scope: Argument,
   val signature: EffectiveSignature,
   val realisation: RelationshipRealisation?,
   override val compilationUnits: List<CompilationUnit>,
   val sourceType: Type? = Arrays.unwrapPossibleArrayType(scope.type),
   val previous: RelationshipTraversal? = null,
   val requestedType: Type? = null
) : Expression() {

   /**
    * What the target end must be, with its cardinality, or null when nothing says what's at the other end.
    * See the class docs.
    */
   val targetConstraint: EffectiveMember?
      get() {
         val target = signature.targets.singleOrNull()?.target ?: return null
         return EffectiveMember(target.type, signature.cardinality ?: target.cardinality)
      }

   /**
    * Every step of the traversal, from the first to this one.
    */
   val steps: List<RelationshipTraversal>
      get() = (previous?.steps ?: emptyList()) + this

   /**
    * The target concept, or a collection of it when the relationship leads to many.
    * When there's no [targetConstraint], nothing says what this step leads to, so it's `Any`.
    */
   override val returnType: Type
      get() {
         val target = targetConstraint?.type ?: PrimitiveType.ANY
         return if (signature.cardinality == Cardinality.Many) ArrayType.of(target) else target
      }
}

/**
 * How many values an expression that starts with a [RelationshipTraversal] gives: the widest cardinality of the
 * relationships followed, or many once any `::Member[]` gathers.  eg: `worksFor::LegalEntityName` is zero or one
 * when `worksFor` leads to `LegalEntity?`.
 *
 * A relationship with no cardinality (it has no target, and nothing narrows it) gives zero or one value, unless
 * the query gathers with `::Member[]`.
 *
 * A projection of a traversal (`hasHolders as LegalEntityName[]`) gives many values when it builds a collection,
 * and otherwise as many as the traversal does.
 *
 * Returns null for an expression that doesn't start with a relationship traversal.
 */
fun Expression.traversalCardinality(): Cardinality? {
   return when (this) {
      is RelationshipTraversal -> {
         val own = signature.cardinality ?: Cardinality.ZeroOrOne
         val before = previous?.traversalCardinality() ?: return own
         if (own.isWiderThan(before)) own else before
      }

      is MemberTypeReferenceExpression -> {
         val sourceCardinality = sourceExpression?.traversalCardinality() ?: return null
         if (returnType is ArrayType) Cardinality.Many else sourceCardinality
      }

      is ProjectingExpression -> {
         val sourceCardinality = expression.traversalCardinality() ?: return null
         if (Arrays.isArray(projection.projectedType)) Cardinality.Many else sourceCardinality
      }

      else -> null
   }
}
