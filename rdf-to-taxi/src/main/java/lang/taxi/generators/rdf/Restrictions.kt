package lang.taxi.generators.rdf

import lang.taxi.ontology.Cardinality
import lang.taxi.types.PrimitiveType
import org.eclipse.rdf4j.model.IRI
import org.eclipse.rdf4j.model.vocabulary.XSD

/**
 * One restriction a class states on a property, written out in OWL Manchester syntax ([axiom]).
 * [axiom] is null when it can't be kept (which is reported).
 *
 * [only] is the named class or datatype every value must be (`owl:allValuesFrom`), when the restriction says so.
 * [cardinality] is true for a count that limits every value: unqualified `owl:cardinality`, `owl:minCardinality`
 * or `owl:maxCardinality`, or a qualified one whose class covers every value the property can have.
 * Restrictions that are neither are kept as `@OwlStatement`, as Taxi has no way to act on them.
 * [alsoKept] is true when the restriction is acted on, but only in part, so it's kept as well, eg: `exactly 2`,
 * written as `[]`.
 */
internal data class StatedRestriction(
   val axiom: String?,
   val only: IRI? = null,
   val cardinality: Boolean = false,
   val alsoKept: Boolean = false
) {
   /**
    * True when Taxi can't act on the restriction at all.
    */
   val keptOnly: Boolean
      get() = only == null && !cardinality
}

/**
 * What a class's restrictions say about one property, once every restriction on that property is combined.
 *
 * [min] and [max] are the tightest bounds stated by restrictions that limit every value, or null when none was.
 * [restrictions] are the restrictions themselves.
 */
internal data class PropertyFacts(
   val min: Int? = null,
   val max: Int? = null,
   val restrictions: List<StatedRestriction> = emptyList()
) {
   val statesCardinality: Boolean
      get() = min != null || max != null

   /**
    * The named classes every value must be (from `owl:allValuesFrom`), in IRI order.
    */
   val only: List<IRI>
      get() = restrictions.mapNotNull { it.only }.distinct().sortedBy { it.stringValue() }

   /**
    * The axioms to keep, given which parts Taxi couldn't act on: [onlyLeftOut] are `owl:allValuesFrom` classes that
    * couldn't narrow the target, and [cardinalityLeftOut] is true when the stated cardinality couldn't be used.
    */
   fun axiomsToKeep(onlyLeftOut: Collection<IRI> = emptyList(), cardinalityLeftOut: Boolean = false): List<String> =
      restrictions.filter { restriction ->
         restriction.keptOnly || restriction.alsoKept ||
            (restriction.only != null && restriction.only in onlyLeftOut) ||
            (restriction.cardinality && cardinalityLeftOut)
      }.mapNotNull { it.axiom }.distinct()

   fun allAxioms(): List<String> = restrictions.mapNotNull { it.axiom }.distinct()

   fun combine(other: PropertyFacts): PropertyFacts = PropertyFacts(
      min = listOfNotNull(min, other.min).maxOrNull(),
      max = listOfNotNull(max, other.max).minOrNull(),
      restrictions = (restrictions + other.restrictions).distinct()
   )
}

/**
 * The cardinality chosen for a member or relationship target.
 * [rounded] is set when a number other than 0 or 1 was written as `[]`.
 * [cardinality] is null when the ontology says there are no values at all (a maximum of 0).
 */
internal data class CardinalityChoice(val cardinality: Cardinality?, val rounded: Boolean = false)

internal object CardinalityRules {
   /**
    * Applies the cardinality table:
    *
    * | The ontology states                                   | Taxi |
    * |-------------------------------------------------------|------|
    * | exactly one (cardinality 1, or min 1 with max 1)      | `T`  |
    * | at most one (max 1, or a functional property)         | `T?` |
    * | at least one (min 1)                                  | `T[]`|
    * | nothing about how many                                | [unstated] |
    * | any other number                                      | `T[]`, reported as rounded |
    */
   fun choose(min: Int?, max: Int?, functional: Boolean, unstated: Cardinality): CardinalityChoice {
      if (max == 0) {
         return CardinalityChoice(null)
      }
      val upper = listOfNotNull(max, if (functional) 1 else null).minOrNull()
      // A minimum of 0 says nothing
      val min = min?.takeIf { it > 0 }
      val lower = min ?: 0
      return when {
         upper == null && min == null -> CardinalityChoice(unstated)
         upper == 1 && lower >= 1 -> CardinalityChoice(Cardinality.One)
         upper == 1 -> CardinalityChoice(Cardinality.ZeroOrOne)
         else -> CardinalityChoice(Cardinality.Many, rounded = lower > 1 || (upper != null && upper > 1))
      }
   }
}

/**
 * The Taxi base type for each XSD datatype used as the range of a datatype property.
 */
internal object XsdTypes {
   private val byLocalName: Map<String, PrimitiveType> = mapOf(
      "string" to PrimitiveType.STRING,
      "anyURI" to PrimitiveType.STRING,
      "normalizedString" to PrimitiveType.STRING,
      "token" to PrimitiveType.STRING,
      "language" to PrimitiveType.STRING,
      "decimal" to PrimitiveType.DECIMAL,
      "double" to PrimitiveType.DOUBLE,
      "float" to PrimitiveType.DOUBLE,
      "integer" to PrimitiveType.INTEGER,
      "int" to PrimitiveType.INTEGER,
      "short" to PrimitiveType.INTEGER,
      "byte" to PrimitiveType.INTEGER,
      "nonNegativeInteger" to PrimitiveType.INTEGER,
      "positiveInteger" to PrimitiveType.INTEGER,
      "nonPositiveInteger" to PrimitiveType.INTEGER,
      "negativeInteger" to PrimitiveType.INTEGER,
      "unsignedInt" to PrimitiveType.INTEGER,
      "unsignedShort" to PrimitiveType.INTEGER,
      "unsignedByte" to PrimitiveType.INTEGER,
      "long" to PrimitiveType.LONG,
      "unsignedLong" to PrimitiveType.LONG,
      "boolean" to PrimitiveType.BOOLEAN,
      "date" to PrimitiveType.LOCAL_DATE,
      "dateTime" to PrimitiveType.INSTANT,
      "dateTimeStamp" to PrimitiveType.INSTANT,
      "time" to PrimitiveType.TIME
   )

   /**
    * The base type for an XSD datatype, or null when it isn't an XSD datatype Taxi has an equivalent for.
    */
   fun baseTypeFor(datatype: IRI): PrimitiveType? {
      if (datatype.namespace != XSD.NAMESPACE) {
         return null
      }
      return byLocalName[datatype.localName]
   }
}
