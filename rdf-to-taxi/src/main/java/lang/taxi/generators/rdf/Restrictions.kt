package lang.taxi.generators.rdf

import lang.taxi.ontology.Cardinality
import lang.taxi.types.PrimitiveType
import org.eclipse.rdf4j.model.IRI
import org.eclipse.rdf4j.model.vocabulary.XSD

/**
 * What a class's restrictions say about one property, once every restriction on that property is combined.
 *
 * [min] and [max] are the tightest bounds stated, or null when none was.
 * [fillers] are the named classes or datatypes the values must be (from `owl:allValuesFrom`,
 * `owl:someValuesFrom`, `owl:onClass` and `owl:onDataRange`).
 */
internal data class PropertyFacts(
   val min: Int? = null,
   val max: Int? = null,
   val fillers: List<IRI> = emptyList()
) {
   val statesCardinality: Boolean
      get() = min != null || max != null

   fun combine(other: PropertyFacts): PropertyFacts = PropertyFacts(
      min = listOfNotNull(min, other.min).maxOrNull(),
      max = listOfNotNull(max, other.max).minOrNull(),
      fillers = (fillers + other.fillers).distinct().sortedBy { it.stringValue() }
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
    * | at least one (min 1, or someValuesFrom)               | `T[]`|
    * | nothing about how many                                | [unstated] |
    * | any other number                                      | `T[]`, reported as rounded |
    */
   fun choose(min: Int?, max: Int?, functional: Boolean, unstated: Cardinality): CardinalityChoice {
      if (max == 0) {
         return CardinalityChoice(null)
      }
      val upper = listOfNotNull(max, if (functional) 1 else null).minOrNull()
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
