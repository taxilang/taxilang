package lang.taxi.expressions

import lang.taxi.accessors.Argument
import lang.taxi.ontology.Cardinality
import lang.taxi.ontology.EffectiveSignature
import lang.taxi.ontology.Relationship
import lang.taxi.ontology.RelationshipRealisation
import lang.taxi.types.ArrayType
import lang.taxi.types.CompilationUnit
import lang.taxi.types.MemberTypeReferenceExpression
import lang.taxi.types.Type

/**
 * Following a relationship from the current projection scope to its target end.
 * eg: `worksFor` in `employer: LegalEntityName? = worksFor::LegalEntityName`
 *
 * This is the left-hand side of a `::` chain.  Each `::Member` after it is an ordinary
 * [MemberTypeReferenceExpression], with this as its source expression.
 *
 * - [scope] is the projection scope the relationship is followed from.  Its type is the type
 *   the query declared (eg: `Person` in `find { Person } as { ... }`), not the model found at runtime.
 * - [signature] is the relationship as seen from that type: its target concept and cardinality,
 *   after any restrictions on the scope's concepts.
 * - [realisation] is set when the scope's type is a model that realises the relationship.  The target end
 *   is then read from the scope's value itself - from a field, or from the value's own fields when it's flat.
 *   When it's null, a model that realises the relationship has to be found: see `Satisfaction.realisers(signature)`.
 *
 * A relationship is never called: nothing is invoked to evaluate this, other than finding a realiser.
 */
data class RelationshipTraversal(
   val relationship: Relationship,
   val scope: Argument,
   val signature: EffectiveSignature,
   val realisation: RelationshipRealisation?,
   override val compilationUnits: List<CompilationUnit>
) : Expression() {
   /**
    * The target concept, or a collection of it when the relationship leads to many.
    * When restrictions narrow the target to several unrelated concepts, the target end satisfies all of them,
    * and the first is used here.
    */
   override val returnType: Type = signature.targets.first().target.type.let { target ->
      if (signature.cardinality == Cardinality.Many) ArrayType.of(target) else target
   }
}

/**
 * How many values an expression that starts with a [RelationshipTraversal] gives: the relationship's cardinality,
 * or many once any `::Member[]` gathers.  eg: `worksFor::LegalEntityName` is zero or one when
 * `worksFor` leads to `LegalEntity?`.
 *
 * Returns null for an expression that doesn't start with a relationship traversal.
 */
fun Expression.traversalCardinality(): Cardinality? {
   return when (this) {
      is RelationshipTraversal -> signature.cardinality ?: Cardinality.ZeroOrOne
      is MemberTypeReferenceExpression -> {
         val sourceCardinality = sourceExpression?.traversalCardinality() ?: return null
         if (returnType is ArrayType) Cardinality.Many else sourceCardinality
      }

      else -> null
   }
}
