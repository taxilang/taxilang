package lang.taxi.generators.rdf

import lang.taxi.ontology.Cardinality
import org.eclipse.rdf4j.model.IRI

/**
 * The two ends of an imported relationship, and the cardinality of its target.
 */
internal data class RelationshipEnds(val source: IRI, val target: IRI, val cardinality: Cardinality)

/**
 * What goes inside a concept's `{ }`: its value members (from datatype properties) and the
 * relationships it narrows.  Both are in IRI order of their property.
 */
internal data class ConceptBody(
   val members: List<BodyMember> = emptyList(),
   val narrowings: List<BodyNarrowing> = emptyList()
)

/**
 * A value member, eg: `Isin` or `MaturityDate?`.  [property] is the datatype property the member's type was imported from.
 */
internal data class BodyMember(val property: IRI, val cardinality: Cardinality)

/**
 * A narrowing of a relationship, eg: `hasIssuer -> BondIssuer`.  [property] is the object property the relationship was imported from.
 */
internal data class BodyNarrowing(val property: IRI, val target: IRI, val cardinality: Cardinality)

/**
 * Works out each concept's members and narrowings from the restrictions on its class,
 * so that the result compiles:
 *
 * - A member a parent already has isn't repeated, unless the child narrows its cardinality.
 * - When parents disagree about a member's cardinality, the child restates it with the narrowest one.
 * - A restriction that would widen an inherited member is left out and reported.
 * - A narrowing must be on a relationship that starts from the class or one of its ancestors, must point to
 *   the current target or a sub-class of it, and must not widen the cardinality.  Otherwise it is left out and reported.
 * - When parents narrow the same relationship differently, the child restates the most specific narrowing.
 *   When no narrowing is more specific than the others, the parents' narrowings are left out, and reported.
 */
internal class ConceptBodies(
   private val hierarchy: Hierarchy,
   /**
    * For each class, what its restrictions (and the domains of datatype properties) say about each datatype property.
    */
   private val valueFacts: Map<IRI, Map<IRI, PropertyFacts>>,
   /**
    * For each class, what its restrictions say about each object property.
    */
   private val linkFacts: Map<IRI, Map<IRI, PropertyFacts>>,
   private val functionalProperties: Set<IRI>,
   private val relationships: Map<IRI, RelationshipEnds>,
   private val unstated: Cardinality
) {
   private data class Target(val target: IRI, val cardinality: Cardinality)

   fun compute(report: ImportReportBuilder): Map<IRI, ConceptBody> {
      val members = computeMembers(report)
      val narrowings = computeNarrowings(report)
      return hierarchy.parentsFirst().associateWith { classIri ->
         ConceptBody(members[classIri].orEmpty(), narrowings[classIri].orEmpty())
      }
   }

   private fun computeMembers(report: ImportReportBuilder): Map<IRI, List<BodyMember>> {
      val effective = mutableMapOf<IRI, Map<IRI, Cardinality>>()
      val emitted = mutableMapOf<IRI, List<BodyMember>>()
      hierarchy.parentsFirst().forEach { classIri ->
         val inherited = hierarchy.parentsOf(classIri)
            .flatMap { parent -> effective[parent].orEmpty().map { (property, cardinality) -> property to (parent to cardinality) } }
            .groupBy({ it.first }, { it.second })
         val declared = valueFacts[classIri].orEmpty().mapNotNull { (property, facts) ->
            val choice = CardinalityRules.choose(facts.min, facts.max, property in functionalProperties, unstated)
            reportRounding(report, choice, classIri, property, facts)
            choice.cardinality?.let { property to it }
         }.toMap()

         val classEffective = mutableMapOf<IRI, Cardinality>()
         val classMembers = mutableListOf<BodyMember>()
         (declared.keys + inherited.keys).sortedBy { it.stringValue() }.forEach { property ->
            val fromParents = inherited[property].orEmpty()
            val own = declared[property]?.takeUnless { cardinality ->
               val widened = fromParents.filter { (_, parentCardinality) -> cardinality.isWiderThan(parentCardinality) }
               widened.forEach { (parent, parentCardinality) ->
                  report.add(
                     ReportCode.MEMBER_CARDINALITY_CONFLICT,
                     listOf(classIri.stringValue(), property.stringValue(), parent.stringValue()),
                     detail = "${classIri.localName} states ${property.localName} as ${cardinality.description}, which widens ${parentCardinality.description} inherited from ${parent.localName}"
                  )
               }
               widened.isNotEmpty()
            }
            when {
               own != null && fromParents.isNotEmpty() && fromParents.all { (_, parentCardinality) -> parentCardinality == own } ->
                  classEffective[property] = own

               own != null -> {
                  classMembers.add(BodyMember(property, own))
                  classEffective[property] = own
               }

               else -> {
                  val cardinalities = fromParents.map { it.second }.distinct()
                  val narrowest = cardinalities.minBy { it.ordinal }
                  if (cardinalities.size > 1) {
                     classMembers.add(BodyMember(property, narrowest))
                  }
                  classEffective[property] = narrowest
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
      val effective = mutableMapOf<IRI, Map<IRI, Target>>()
      val emitted = mutableMapOf<IRI, List<BodyNarrowing>>()

      hierarchy.parentsFirst().forEach { classIri ->
         val inherited = hierarchy.parentsOf(classIri)
            .flatMap { parent -> effective[parent].orEmpty().map { (property, target) -> property to (parent to target) } }
            .groupBy({ it.first }, { it.second })
         val declared = linkFacts[classIri].orEmpty().filterKeys { property -> (classIri to property) !in leftOut }

         val classEffective = mutableMapOf<IRI, Target>()
         val classNarrowings = mutableListOf<BodyNarrowing>()
         (declared.keys + inherited.keys).sortedBy { it.stringValue() }.forEach { property ->
            val ends = relationships[property]
            if (ends == null) {
               report.add(
                  ReportCode.NARROWING_DROPPED,
                  listOf(classIri.stringValue(), property.stringValue()),
                  detail = "${property.localName} wasn't imported as a relationship"
               )
               return@forEach
            }
            val fromParents = inherited[property].orEmpty()
            val current = fromParents.map { it.second }.distinct().ifEmpty { listOf(Target(ends.target, ends.cardinality)) }
            val own = declared[property]?.let { facts -> ownNarrowing(classIri, property, facts, ends, current, report) }

            when {
               own != null && current.all { it == own } -> {
                  report.add(
                     ReportCode.RESTRICTION_REDUNDANT,
                     listOf(classIri.stringValue(), property.stringValue()),
                     detail = "${classIri.localName} already has ${property.localName} -> ${own.target.localName}${own.cardinality.suffix}"
                  )
                  classEffective[property] = own
               }

               own != null -> {
                  classNarrowings.add(BodyNarrowing(property, own.target, own.cardinality))
                  classEffective[property] = own
               }

               fromParents.isEmpty() -> Unit

               current.size == 1 -> classEffective[property] = current.single()

               else -> {
                  val target = mostSpecific(current.map { it.target })
                  if (target != null) {
                     val restated = Target(target, current.minOf { it.cardinality })
                     classNarrowings.add(BodyNarrowing(property, restated.target, restated.cardinality))
                     classEffective[property] = restated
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
    * The narrowing a class's own restrictions describe, or null if they can't be written as a valid narrowing
    * (in which case, it's reported).
    */
   private fun ownNarrowing(
      classIri: IRI,
      property: IRI,
      facts: PropertyFacts,
      ends: RelationshipEnds,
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

      if (!hierarchy.isSameOrDescendant(classIri, ends.source)) {
         return conflict("${property.localName} starts from ${ends.source.localName}, which is neither ${classIri.localName} nor one of its ancestors")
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
         reportRounding(report, choice, classIri, property, facts)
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

   private fun reportRounding(report: ImportReportBuilder, choice: CardinalityChoice, classIri: IRI, property: IRI, facts: PropertyFacts) {
      val iris = listOf(classIri.stringValue(), property.stringValue())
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
