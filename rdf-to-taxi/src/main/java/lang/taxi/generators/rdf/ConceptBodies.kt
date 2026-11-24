package lang.taxi.generators.rdf

import lang.taxi.ontology.Cardinality
import org.eclipse.rdf4j.model.IRI

/**
 * An imported relationship: one for each object property.
 *
 * [source] is the property's domain, when it's a single concept: it's written as the relationship's declared source.
 * [listedBy] are the members of a union domain: each lists the relationship in its body.
 * [target] is the property's range, or null when it has none: then each concept that takes part gives its own target.
 * [cardinality] is the cardinality of [target].
 */
internal data class RelationshipEnds(
   val property: IRI,
   val source: IRI?,
   val target: IRI?,
   val cardinality: Cardinality,
   val listedBy: List<IRI> = emptyList()
)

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
 * What goes inside a concept's `{ }`: its value members, the relationships it narrows, and the relationships
 * it takes part in without narrowing them.  Each is in IRI order of its property.
 */
internal data class ConceptBody(
   val members: List<BodyMember> = emptyList(),
   val narrowings: List<BodyNarrowing> = emptyList(),
   val participations: List<IRI> = emptyList()
)

/**
 * The body of each concept, and the relationships whose domain can't be written as their source,
 * because the domain has no target for the relationship.
 */
internal data class ConceptBodiesResult(
   val bodies: Map<IRI, ConceptBody>,
   val sourcesLeftOut: Set<IRI>
)

/**
 * A value member, eg: `Isin` or `MaturityDate?`.  [order] is the IRI of the property behind it.
 */
internal data class BodyMember(val type: MemberType, val cardinality: Cardinality, val order: String)

/**
 * A narrowing of a relationship, eg: `hasIssuer -> BondIssuer`.
 */
internal data class BodyNarrowing(val property: IRI, val target: IRI, val cardinality: Cardinality)

/**
 * Works out each concept's members, and the relationships it takes part in, from the restrictions on its class,
 * so that the result compiles:
 *
 * - A member a parent already has isn't repeated, unless the child narrows its cardinality.
 * - When parents disagree about a member's cardinality, the child restates it with the narrowest one.
 * - A restriction that would widen an inherited member is left out and reported.
 * - A class whose restrictions use a relationship takes part in it.  It lists the relationship on its own
 *   (`isIssuedBy`) when the restriction says no more than the relationship, and narrows it (`isIssuedBy -> Insurer[]`)
 *   when the restriction gives a more specific target or cardinality.  The members of a union domain list it too.
 *   A class that already takes part, because it's the relationship's source or inherits it, isn't listed again.
 * - A narrowing must point to a concept that is the current target or a sub-class of it, and must not widen the
 *   cardinality.  Otherwise it is left out and reported, and the class takes part without narrowing.
 * - When parents narrow the same relationship differently, the child restates the most specific narrowing.
 *   When no narrowing is more specific than the others, the parents' narrowings are left out, and reported.
 * - A relationship with no target needs every concept that takes part to give one.  A class that would take part
 *   without one isn't listed, and is reported.  When that class is the relationship's source, the relationship is
 *   written without a source.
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
   private val relationships: Map<IRI, RelationshipEnds>,
   private val unstated: Cardinality
) {
   private data class Target(val target: IRI, val cardinality: Cardinality)

   /**
    * What a class's own restrictions on a relationship come to.
    */
   private sealed class OwnRestriction {
      data class Narrows(val target: Target) : OwnRestriction()

      /**
       * The restrictions can't be written as a narrowing, and were reported.  The class still uses the relationship.
       */
      object Rejected : OwnRestriction()

      /**
       * The restrictions say the class has no values for the relationship.
       */
      object NoValues : OwnRestriction()

      /**
       * The relationship has no target, and the restrictions don't name one.
       */
      object NoTarget : OwnRestriction()
   }

   private class NarrowingPass(
      val narrowings: Map<IRI, List<BodyNarrowing>>,
      val participations: Map<IRI, List<IRI>>,
      val sourcesLeftOut: Set<IRI>
   )

   private val iriOrder = compareBy<IRI> { it.stringValue() }

   /**
    * The relationships each class is listed in because it's a member of the relationship's union domain.
    */
   private val listedIn: Map<IRI, Set<IRI>> = relationships.values
      .flatMap { ends -> ends.listedBy.map { it to ends.property } }
      .groupBy({ it.first }, { it.second })
      .mapValues { (_, properties) -> properties.toSet() }

   /**
    * The order members are written in: by the IRI of the property behind them.
    */
   private val memberOrder: Map<MemberType, String> = valueFacts.values
      .flatMap { facts -> facts.map { (type, memberFacts) -> type to memberFacts.order } }
      .groupBy({ it.first }, { it.second })
      .mapValues { (_, orders) -> orders.min() }
   private val memberComparator = compareBy<MemberType>({ memberOrder[it] ?: "" }, { it.toString() })

   fun compute(report: ImportReportBuilder): ConceptBodiesResult {
      val members = computeMembers(report)
      val links = computeNarrowings(report)
      val bodies = hierarchy.parentsFirst().associateWith { classIri ->
         ConceptBody(members[classIri].orEmpty(), links.narrowings[classIri].orEmpty(), links.participations[classIri].orEmpty())
      }
      return ConceptBodiesResult(bodies, links.sourcesLeftOut)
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
   private fun computeNarrowings(report: ImportReportBuilder): NarrowingPass {
      val leftOut = mutableSetOf<Pair<IRI, IRI>>()
      val conflicts = ImportReportBuilder()
      while (true) {
         val passReport = ImportReportBuilder()
         val newlyLeftOut = mutableSetOf<Pair<IRI, IRI>>()
         val pass = narrowingPass(leftOut, passReport, conflicts, newlyLeftOut)
         if (newlyLeftOut.isEmpty() || leftOut.containsAll(newlyLeftOut)) {
            report.addAll(conflicts)
            report.addAll(passReport)
            return pass
         }
         leftOut.addAll(newlyLeftOut)
      }
   }

   private fun narrowingPass(
      leftOut: Set<Pair<IRI, IRI>>,
      report: ImportReportBuilder,
      conflicts: ImportReportBuilder,
      newlyLeftOut: MutableSet<Pair<IRI, IRI>>
   ): NarrowingPass {
      // The target each class has for each relationship it takes part in
      val effective = mutableMapOf<IRI, Map<IRI, Target>>()
      val narrowings = mutableMapOf<IRI, List<BodyNarrowing>>()
      val participations = mutableMapOf<IRI, List<IRI>>()
      val sourcesLeftOut = mutableSetOf<IRI>()

      hierarchy.parentsFirst().forEach { classIri ->
         val inherited = hierarchy.parentsOf(classIri)
            .flatMap { parent -> effective[parent].orEmpty().map { (property, target) -> property to (parent to target) } }
            .groupBy({ it.first }, { it.second })
         val restricted = linkFacts[classIri].orEmpty()
         val declaredSourceOf = relationships.values.filter { it.source == classIri }.map { it.property }
         val properties = (restricted.keys + inherited.keys + declaredSourceOf + listedIn[classIri].orEmpty())
            .sortedWith(iriOrder)

         val classEffective = mutableMapOf<IRI, Target>()
         val classNarrowings = mutableListOf<BodyNarrowing>()
         val classParticipations = mutableListOf<IRI>()
         properties.forEach { property ->
            val ends = relationships[property]
            if (ends == null) {
               report.add(
                  ReportCode.NARROWING_DROPPED,
                  listOf(classIri.stringValue(), property.stringValue()),
                  detail = "${property.localName} wasn't imported as a relationship"
               )
               return@forEach
            }
            val isSource = ends.source == classIri
            val fromParents = inherited[property].orEmpty()
            val inheritsIt = fromParents.isNotEmpty()
            val current = fromParents.map { it.second }.distinct()
               .ifEmpty { listOfNotNull(ends.target?.let { Target(it, ends.cardinality) }) }
            val facts = restricted[property]?.takeUnless { (classIri to property) in leftOut }
            val own = facts?.let { ownRestriction(classIri, property, facts, current, ends, report) }

            fun takePart(target: Target) {
               if (!inheritsIt && !isSource) {
                  classParticipations.add(property)
                  report.add(ReportCode.RELATIONSHIP_PARTICIPATION, listOf(classIri.stringValue(), property.stringValue()))
               }
               classEffective[property] = target
            }

            when {
               own is OwnRestriction.Narrows && current.isNotEmpty() && current.all { it == own.target } -> {
                  if (inheritsIt || isSource) {
                     report.add(
                        ReportCode.RESTRICTION_REDUNDANT,
                        listOf(classIri.stringValue(), property.stringValue()),
                        detail = "${classIri.localName} already has ${property.localName} -> ${own.target.target.localName}${own.target.cardinality.suffix}"
                     )
                  }
                  takePart(own.target)
               }

               own is OwnRestriction.Narrows -> {
                  classNarrowings.add(BodyNarrowing(property, own.target.target, own.target.cardinality))
                  classEffective[property] = own.target
               }

               inheritsIt -> {
                  val targets = fromParents.map { it.second }.distinct()
                  if (targets.size == 1) {
                     classEffective[property] = targets.single()
                  } else {
                     val target = mostSpecific(targets.map { it.target })
                     if (target != null) {
                        val restated = Target(target, targets.minOf { it.cardinality })
                        classNarrowings.add(BodyNarrowing(property, restated.target, restated.cardinality))
                        classEffective[property] = restated
                     } else {
                        val parents = fromParents.map { it.first }
                        conflicts.add(
                           ReportCode.RELATIONSHIP_REFINEMENT_CONFLICT,
                           listOf(classIri.stringValue(), property.stringValue()) + parents.map { it.stringValue() },
                           detail = "${classIri.localName}'s parents narrow ${property.localName} to unrelated classes " +
                              "(${targets.joinToString(", ") { it.target.localName }}), so those narrowings were left out"
                        )
                        (parents + parents.flatMap { hierarchy.ancestors(it) }).forEach { ancestor ->
                           if (linkFacts[ancestor]?.containsKey(property) == true) {
                              newlyLeftOut.add(ancestor to property)
                           }
                        }
                     }
                  }
               }

               own is OwnRestriction.NoValues && !isSource && property !in listedIn[classIri].orEmpty() -> Unit

               // The class uses the relationship, as its source, a member of its union domain, or in a restriction
               // that couldn't be written as a narrowing
               current.isNotEmpty() -> takePart(current.single())

               else -> {
                  val why = if ((classIri to property) in leftOut) {
                     "${property.localName} has no range, and ${classIri.localName}'s narrowing of it was left out, because a " +
                        "sub-class inherits narrowings to unrelated classes, so ${classIri.localName} doesn't take part in it"
                  } else if (isSource) {
                     "${property.localName} has no range, and ${classIri.localName}, its domain, doesn't restrict it to a class, " +
                        "so it's written without a source"
                  } else {
                     "${property.localName} has no range, and ${classIri.localName}'s restrictions don't name a class, " +
                        "so ${classIri.localName} doesn't take part in it"
                  }
                  report.add(ReportCode.PARTICIPANT_TARGET_MISSING, listOf(classIri.stringValue(), property.stringValue()), detail = why)
                  if (isSource) {
                     sourcesLeftOut.add(property)
                  }
               }
            }
         }
         effective[classIri] = classEffective
         narrowings[classIri] = classNarrowings
         participations[classIri] = classParticipations
      }
      return NarrowingPass(narrowings, participations, sourcesLeftOut)
   }

   /**
    * What a class's own restrictions on a relationship come to.  [current] is the target the class would have
    * without them: inherited, or the relationship's own.  It's empty when the relationship has no target.
    */
   private fun ownRestriction(
      classIri: IRI,
      property: IRI,
      facts: PropertyFacts,
      current: List<Target>,
      ends: RelationshipEnds,
      report: ImportReportBuilder
   ): OwnRestriction {
      fun conflict(reason: String): OwnRestriction {
         report.add(
            ReportCode.RELATIONSHIP_REFINEMENT_CONFLICT,
            listOf(classIri.stringValue(), property.stringValue()),
            detail = reason
         )
         return OwnRestriction.Rejected
      }

      facts.fillers.firstOrNull { it !in hierarchy }?.let { notAConcept ->
         return conflict("${notAConcept.localName} is an enum or a collapsed class, so can't be the target of a relationship")
      }
      val target = when {
         facts.fillers.isNotEmpty() -> mostSpecific(facts.fillers)
            ?: return conflict("the restrictions name unrelated classes (${facts.fillers.joinToString(", ") { it.localName }})")

         current.isEmpty() -> null

         else -> mostSpecific(current.map { it.target })
            ?: return conflict("${classIri.localName} inherits narrowings of ${property.localName} to unrelated classes")
      }
      val cardinality = if (facts.statesCardinality) {
         val choice = CardinalityRules.choose(facts.min, facts.max, property in functionalProperties, unstated)
         reportRounding(report, choice, classIri, property.stringValue(), facts)
         choice.cardinality ?: return OwnRestriction.NoValues
      } else {
         current.minOfOrNull { it.cardinality } ?: ends.cardinality
      }
      if (target == null) {
         return OwnRestriction.NoTarget
      }

      current.firstOrNull { !hierarchy.isSameOrDescendant(target, it.target) }?.let { widened ->
         return conflict("${target.localName} is not ${widened.target.localName} or a sub-class of it, so it can't narrow ${property.localName}")
      }
      current.firstOrNull { cardinality.isWiderThan(it.cardinality) }?.let { widened ->
         return conflict("${cardinality.description} would widen ${property.localName}'s current cardinality, ${widened.cardinality.description}")
      }
      return OwnRestriction.Narrows(Target(target, cardinality))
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
