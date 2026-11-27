package lang.taxi.ontology

import lang.taxi.ImmutableEquality
import lang.taxi.types.Annotatable
import lang.taxi.types.Annotation
import lang.taxi.types.Arrays
import lang.taxi.types.CompilationUnit
import lang.taxi.types.Compiled
import lang.taxi.types.Concept
import lang.taxi.types.DefinableToken
import lang.taxi.types.Documented
import lang.taxi.types.ImportableToken
import lang.taxi.types.Named
import lang.taxi.types.TokenDefinition
import lang.taxi.types.Type

class RelationshipDefinition(
   /**
    * The concept the relationship starts from, or null when it's left out (eg: `relationship isIssuedBy -> Issuer[]`).
    * Declaring a source is shorthand for the source listing the relationship in its body.
    * Other concepts take part in the relationship by listing it in their own bodies.
    */
   val source: Concept?,
   /**
    * The concept the relationship points to, or null when it's left out (eg: `relationship isIssuedBy`).
    * When it's left out, each concept that takes part gives the target, by narrowing the relationship.
    * `Target[]` is held as an ArrayType, and `Target?` sets [targetNullable] -
    * the same way as concept members, fields and parameters.
    */
   val target: Type?,
   val targetNullable: Boolean = false,
   override val annotations: List<Annotation> = emptyList(),
   override val typeDoc: String? = null,
   override val compilationUnit: CompilationUnit
) : TokenDefinition, Documented, Annotatable {
   // Compare by name, as the source and target concepts can refer back to this relationship
   private val sourceName = source?.qualifiedName
   private val targetName = target?.toQualifiedName()?.parameterizedName

   private val equality = ImmutableEquality(
      this,
      RelationshipDefinition::sourceName,
      RelationshipDefinition::targetName,
      RelationshipDefinition::targetNullable,
      RelationshipDefinition::annotations,
      RelationshipDefinition::typeDoc
   )

   override fun equals(other: Any?) = equality.isEqualTo(other)
   override fun hashCode(): Int = equality.hash()
}

/**
 * A named, directed link between two concepts.
 * eg: `relationship worksFor: Person -> LegalEntity?`
 *
 * The source and target can be left out: `relationship isIssuedBy -> Issuer[]`.  The concepts that take part
 * in the relationship list it in their bodies, and can narrow its target there.
 *
 * A relationship is neither a type nor a function: it can't be assigned, created or called.
 */
data class Relationship(
   override val qualifiedName: String,
   override var definition: RelationshipDefinition?
) : Named, Compiled, ImportableToken, DefinableToken<RelationshipDefinition>, Documented, Annotatable {
   companion object {
      fun undefined(name: String): Relationship {
         return Relationship(name, definition = null)
      }
   }

   override val compilationUnits: List<CompilationUnit>
      get() = listOfNotNull(definition?.compilationUnit)

   val source: Concept?
      get() = definition?.source

   val target: Type?
      get() = definition?.target

   val targetNullable: Boolean
      get() = definition?.targetNullable ?: false

   /**
    * The target concept and its cardinality, as declared - before any concept restricts it.
    * eg: `Issuer?` for `relationship hasIssuer: Security -> Issuer?`
    * Null when the relationship doesn't declare a target.
    */
   val declaredTarget: EffectiveMember?
      get() = definition?.let { definition ->
         definition.target?.let { EffectiveMember(Arrays.unwrapPossibleArrayType(it), Cardinality.of(it, definition.targetNullable)) }
      }

   override val annotations: List<Annotation>
      get() = definition?.annotations ?: emptyList()

   override val typeDoc: String?
      get() = definition?.typeDoc
}
