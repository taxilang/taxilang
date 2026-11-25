package lang.taxi.generators.rdf

import lang.taxi.ontology.Cardinality
import org.eclipse.rdf4j.model.IRI

/**
 * Identifies a relationship.  Usually that's its object property, but a property whose domain is a union
 * becomes one relationship for each [unionMember].
 */
internal data class RelationshipKey(val property: IRI, val unionMember: IRI? = null) {
   val nameKey: String
      get() = if (unionMember == null) property.stringValue() else "${property.stringValue()} ${unionMember.stringValue()}"
}

/**
 * The two ends of an imported relationship, and the cardinality of its target.
 */
internal data class RelationshipEnds(val key: RelationshipKey, val source: IRI, val target: IRI, val cardinality: Cardinality)

/**
 * The type of a concept member.
 */
internal sealed class MemberType {
   /**
    * The semantic type imported from a datatype property, eg: `Isin` from `fi:hasIsin`.
    */
   data class OfProperty(val property: IRI) : MemberType()

   /**
    * An enum or a collapsed class, eg: `Currency`, reached through an object property.
    */
   data class OfClass(val classIri: IRI) : MemberType()

   /**
    * A subtype made for one class because unrelated classes share the property, eg: `PersonName`.
    */
   data class Synthesized(val owner: IRI, val property: IRI) : MemberType()
}

/**
 * What a class's restrictions (or a property's domain) say about one member.
 * [functional] is true when the property behind the member is functional.
 * [order] is the IRI of that property: members are written in this order.
 */
internal data class MemberFacts(val facts: PropertyFacts, val functional: Boolean, val order: String) {
   fun combine(other: MemberFacts) = MemberFacts(
      facts.combine(other.facts),
      functional || other.functional,
      minOf(order, other.order)
   )
}

/**
 * What goes inside a concept's `{ }`: its value members and the relationships it narrows.
 * Both are in IRI order of their property.
 */
internal data class ConceptBody(
   val members: List<BodyMember> = emptyList(),
   val narrowings: List<BodyNarrowing> = emptyList()
)

/**
 * A value member, eg: `Isin` or `MaturityDate?`.  [order] is the IRI of the property behind it.
 */
internal data class BodyMember(val type: MemberType, val cardinality: Cardinality, val order: String)

/**
 * A narrowing of a relationship, eg: `hasIssuer -> BondIssuer`.
 */
internal data class BodyNarrowing(val relationship: RelationshipKey, val target: IRI, val cardinality: Cardinality)

/**
 * Works out each concept's members and narrowings from the restrictions on its class,
 * so that the result compiles:
 *
 * - A member a parent already has isn't repeated, unless the child narrows its cardinality.
 * - When parents disagree about a member's cardinality, the child restates it with the narrowest one.
 * - A restriction that would widen an inherited member is left out and reported.
 * - A narrowing must be on a relationship that starts from the class or one of its ancestors, must point to
 *   a concept that is the current target or a sub-class of it, and must not widen the cardinality.
 *   Otherwise it is left out and reported.
 * - When parents narrow the same relationship differently, the child restates the most specific narrowing.
 *   When no narrowing is more specific than the others, the parents' narrowings are left out, and reported.
 *
 * [hierarchy] holds only the classes that are concepts.
 */
internal class ConceptBodies(
   private val hierarchy: Hierarchy,
   private val valueFacts: Map<IRI, Map<MemberType, MemberFacts>>,
   /**
    * For each class, what its restrictions say about each object property that is imported as a relationship.
    */
   private val linkFacts: Map<IRI, Map<IRI, PropertyFacts>>,
   private val functionalProperties: Set<IRI>,
   private val relationships: Map<RelationshipKey, RelationshipEnds>,
   private val unstated: Cardinality
) {
   private data class Target(val target: IRI, val cardinality: Cardinality)

   private val relationshipOrder = compareBy<RelationshipKey>({ it.property.stringValue() }, { it.unionMember?.stringValue() ?: "" })

   /**
    * The order members are written in: by the IRI of the property behind them.
    */
   private val memberOrder: Map<MemberType, String> = valueFacts.values
      .flatMap { facts -> facts.map { (type, memberFacts) -> type to memberFacts.order } }
      .groupBy({ it.first }, { it.second })
      .mapValues { (_, orders) -> orders.min() }
   private val memberComparator = compareBy<MemberType>({ memberOrder[it] ?: "" }, { it.toString() })

   fun compute(report: ImportReportBuilder): Map<IRI, ConceptBody> {
      val members = computeMembers(report)
      val narrowings = computeNarrowings(report)
      return hierarchy.parentsFirst().associateWith { classIri ->
         ConceptBody(members[classIri].orEmpty(), narrowings[classIri].orEmpty())
      }
   }

   private fun computeMembers(report: ImportReportBuilder): Map<IRI, List<BodyMember>> {
      val effective = mutableMapOf<IRI, Map<MemberType, Cardinality>>()
      val emitted = mutableMapOf<IRI, List<BodyMember>>()
      hierarchy.parentsFirst().forEach { classIri ->
         val inherited = hierarchy.parentsOf(classIri)
            .flatMap { parent -> effective[parent].orEmpty().map { (type, cardinality) -> type to (parent to cardinality) } }
            .groupBy({ it.first }, { it.second })
         val declared = valueFacts[classIri].orEmpty().mapNotNull { (type, memberFacts) ->
            val facts = memberFacts.facts
            val choice = CardinalityRules.choose(facts.min, facts.max, memberFacts.functional, unstated)
            reportRounding(report, choice, classIri, memberFacts.order, facts)
            choice.cardinality?.let { type to it }
         }.toMap()

         val classEffective = mutableMapOf<MemberType, Cardinality>()
         val classMembers = mutableListOf<BodyMember>()
         (declared.keys + inherited.keys).sortedWith(memberComparator).forEach { type ->
            val order = memberOrder[type] ?: ""
            val fromParents = inherited[type].orEmpty()
            val own = declared[type]?.takeUnless { cardinality ->
               val widened = fromParents.filter { (_, parentCardinality) -> cardinality.isWiderThan(parentCardinality) }
               widened.forEach { (parent, parentCardinality) ->
                  report.add(
                     ReportCode.MEMBER_CARDINALITY_CONFLICT,
                     listOf(classIri.stringValue(), order, parent.stringValue()),
                     detail = "${classIri.localName} states ${order.substringAfterLast('/')} as ${cardinality.description}, which widens ${parentCardinality.description} inherited from ${parent.localName}"
                  )
               }
               widened.isNotEmpty()
            }
            when {
               own != null && fromParents.isNotEmpty() && fromParents.all { (_, parentCardinality) -> parentCardinality == own } ->
                  classEffective[type] = own

               own != null -> {
                  classMembers.add(BodyMember(type, own, order))
                  classEffective[type] = own
               }

               else -> {
                  val cardinalities = fromParents.map { it.second }.distinct()
                  val narrowest = cardinalities.minBy { it.ordinal }
                  if (cardinalities.size > 1) {
                     classMembers.add(BodyMember(type, narrowest, order))
                  }
                  classEffective[type] = narrowest
               }
            }
         }
         effective[classIri] = classEffective
         emitted[classIri] = classMembers
      }
      return emitted
   }

   /**
    * Narrowings are worked out in passes.  When parents narrow a relationship in ways no child can reconcile,
    * the parents' narrowings are left out and the pass is repeated, until every concept compiles.
    */
   private fun computeNarrowings(report: ImportReportBuilder): Map<IRI, List<BodyNarrowing>> {
      val leftOut = mutableSetOf<Pair<IRI, IRI>>()
      val conflicts = ImportReportBuilder()
      while (true) {
         val passReport = ImportReportBuilder()
         val newlyLeftOut = mutableSetOf<Pair<IRI, IRI>>()
         val narrowings = narrowingPass(leftOut, passReport, conflicts, newlyLeftOut)
         if (newlyLeftOut.isEmpty() || leftOut.containsAll(newlyLeftOut)) {
            report.addAll(conflicts)
            report.addAll(passReport)
            return narrowings
         }
         leftOut.addAll(newlyLeftOut)
      }
   }

   private fun narrowingPass(
      leftOut: Set<Pair<IRI, IRI>>,
      report: ImportReportBuilder,
      conflicts: ImportReportBuilder,
      newlyLeftOut: MutableSet<Pair<IRI, IRI>>
   ): Map<IRI, List<BodyNarrowing>> {
      val effective = mutableMapOf<IRI, Map<RelationshipKey, Target>>()
      val emitted = mutableMapOf<IRI, List<BodyNarrowing>>()

      hierarchy.parentsFirst().forEach { classIri ->
         val inherited = hierarchy.parentsOf(classIri)
            .flatMap { parent -> effective[parent].orEmpty().map { (key, target) -> key to (parent to target) } }
            .groupBy({ it.first }, { it.second })
         val declared = declaredNarrowings(classIri, leftOut, report)

         val classEffective = mutableMapOf<RelationshipKey, Target>()
         val classNarrowings = mutableListOf<BodyNarrowing>()
         (declared.keys + inherited.keys).sortedWith(relationshipOrder).forEach { key ->
            val ends = relationships.getValue(key)
            val property = key.property
            val fromParents = inherited[key].orEmpty()
            val current = fromParents.map { it.second }.distinct().ifEmpty { listOf(Target(ends.target, ends.cardinality)) }
            val own = declared[key]?.let { facts -> ownNarrowing(classIri, property, facts, current, report) }

            when {
               own != null && current.all { it == own } -> {
                  report.add(
                     ReportCode.RESTRICTION_REDUNDANT,
                     listOf(classIri.stringValue(), property.stringValue()),
                     detail = "${classIri.localName} already has ${property.localName} -> ${own.target.localName}${own.cardinality.suffix}"
                  )
                  classEffective[key] = own
               }

               own != null -> {
                  classNarrowings.add(BodyNarrowing(key, own.target, own.cardinality))
                  classEffective[key] = own
               }

               fromParents.isEmpty() -> Unit

               current.size == 1 -> classEffective[key] = current.single()

               else -> {
                  val target = mostSpecific(current.map { it.target })
                  if (target != null) {
                     val restated = Target(target, current.minOf { it.cardinality })
                     classNarrowings.add(BodyNarrowing(key, restated.target, restated.cardinality))
                     classEffective[key] = restated
                  } else {
                     val parents = fromParents.map { it.first }
                     conflicts.add(
                        ReportCode.RELATIONSHIP_REFINEMENT_CONFLICT,
                        listOf(classIri.stringValue(), property.stringValue()) + parents.map { it.stringValue() },
                        detail = "${classIri.localName}'s parents narrow ${property.localName} to unrelated classes " +
                           "(${current.joinToString(", ") { it.target.localName }}), so those narrowings were left out"
                     )
                     (parents + parents.flatMap { hierarchy.ancestors(it) }).forEach { ancestor ->
                        if (linkFacts[ancestor]?.containsKey(property) == true) {
                           newlyLeftOut.add(ancestor to property)
                        }
                     }
                  }
               }
            }
         }
         effective[classIri] = classEffective
         emitted[classIri] = classNarrowings
      }
      return emitted
   }

   /**
    * The class's own restrictions on relationships, keyed by the relationship they narrow.
    * A relationship must start from the class or one of its ancestors.  When a property was split into several
    * relationships (because its domain is a union), the one that starts from the class or an ancestor is used.
    */
   private fun declaredNarrowings(
      classIri: IRI,
      leftOut: Set<Pair<IRI, IRI>>,
      report: ImportReportBuilder
   ): Map<RelationshipKey, PropertyFacts> {
      return linkFacts[classIri].orEmpty()
         .filterKeys { property -> (classIri to property) !in leftOut }
         .mapNotNull { (property, facts) ->
            val candidates = relationships.values.filter { it.key.property == property }
            val iris = listOf(classIri.stringValue(), property.stringValue())
            if (candidates.isEmpty()) {
               report.add(ReportCode.NARROWING_DROPPED, iris, detail = "${property.localName} wasn't imported as a relationship")
               return@mapNotNull null
            }
            val applicable = candidates.firstOrNull { hierarchy.isSameOrDescendant(classIri, it.source) }
            if (applicable == null) {
               val sources = candidates.joinToString(", ") { it.source.localName }
               report.add(
                  ReportCode.RELATIONSHIP_REFINEMENT_CONFLICT,
                  iris,
                  detail = "${property.localName} starts from $sources, which is neither ${classIri.localName} nor one of its ancestors"
               )
               return@mapNotNull null
            }
            applicable.key to facts
         }.toMap()
   }

   /**
    * The narrowing a class's own restrictions describe, or null if they can't be written as a valid narrowing
    * (in which case, it's reported).
    */
   private fun ownNarrowing(
      classIri: IRI,
      property: IRI,
      facts: PropertyFacts,
      current: List<Target>,
      report: ImportReportBuilder
   ): Target? {
      fun conflict(reason: String): Target? {
         report.add(
            ReportCode.RELATIONSHIP_REFINEMENT_CONFLICT,
            listOf(classIri.stringValue(), property.stringValue()),
            detail = reason
         )
         return null
      }

      facts.fillers.firstOrNull { it !in hierarchy }?.let { notAConcept ->
         return conflict("${notAConcept.localName} is an enum or a collapsed class, so can't be the target of a relationship")
      }
      val target = if (facts.fillers.isEmpty()) {
         mostSpecific(current.map { it.target })
            ?: return conflict("${classIri.localName} inherits narrowings of ${property.localName} to unrelated classes")
      } else {
         mostSpecific(facts.fillers)
            ?: return conflict("the restrictions name unrelated classes (${facts.fillers.joinToString(", ") { it.localName }})")
      }
      val cardinality = if (facts.statesCardinality) {
         val choice = CardinalityRules.choose(facts.min, facts.max, property in functionalProperties, unstated)
         reportRounding(report, choice, classIri, property.stringValue(), facts)
         choice.cardinality ?: return null
      } else {
         current.minOf { it.cardinality }
      }

      current.firstOrNull { !hierarchy.isSameOrDescendant(target, it.target) }?.let { widened ->
         return conflict("${target.localName} is not ${widened.target.localName} or a sub-class of it, so it can't narrow ${property.localName}")
      }
      current.firstOrNull { cardinality.isWiderThan(it.cardinality) }?.let { widened ->
         return conflict("${cardinality.description} would widen ${property.localName}'s current cardinality, ${widened.cardinality.description}")
      }
      return Target(target, cardinality)
   }

   /**
    * The class among [classes] that is the same as, or a sub-class of, every other.  Null if there isn't one.
    */
   private fun mostSpecific(classes: List<IRI>): IRI? {
      return classes.distinct().firstOrNull { candidate -> classes.all { hierarchy.isSameOrDescendant(candidate, it) } }
   }

   private fun reportRounding(report: ImportReportBuilder, choice: CardinalityChoice, classIri: IRI, property: String, facts: PropertyFacts) {
      val iris = listOf(classIri.stringValue(), property)
      val stated = "min ${facts.min ?: "-"}, max ${facts.max ?: "-"}"
      when {
         choice.cardinality == null -> report.add(ReportCode.CARDINALITY_ZERO, iris, detail = stated)
         choice.rounded -> report.add(ReportCode.CARDINALITY_ROUNDED, iris, detail = "$stated, written as []")
      }
   }
}

private val Cardinality.suffix: String
   get() = when (this) {
      Cardinality.One -> ""
      Cardinality.ZeroOrOne -> "?"
      Cardinality.Many -> "[]"
   }
