package lang.taxi.generators.rdf

import lang.taxi.ontology.Cardinality
import org.eclipse.rdf4j.model.IRI

/**
 * An imported relationship: one for each object property.
 *
 * [source] is the property's domain, when it's a single concept: it's written as the relationship's declared source.
 * [target] is the property's range, when it's a single concept, or null when it has none.
 * [cardinality] is the cardinality of [target].
 * [listedBy] are the members of a union domain: each lists the relationship in its body.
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
 * [axioms] are kept on the concept's declaration.
 */
internal data class ConceptBody(
   val members: List<BodyMember> = emptyList(),
   val narrowings: List<BodyNarrowing> = emptyList(),
   val participations: List<BodyParticipation> = emptyList(),
   val axioms: List<String> = emptyList()
)

/**
 * A value member, eg: `Isin` or `MaturityDate?`.  [order] is the IRI of the property behind it.
 * [axioms] are what the class's restrictions say about it that Taxi can't act on.
 */
internal data class BodyMember(val type: MemberType, val cardinality: Cardinality, val order: String, val axioms: List<String> = emptyList())

/**
 * A narrowing of a relationship, eg: `hasIssuer -> BondIssuer`.
 */
internal data class BodyNarrowing(val property: IRI, val target: IRI, val cardinality: Cardinality, val axioms: List<String> = emptyList())

/**
 * A relationship the concept lists without narrowing it, eg: `isIssuedBy`.
 */
internal data class BodyParticipation(val property: IRI, val axioms: List<String> = emptyList())

/**
 * Works out each concept's members, and the relationships it takes part in, from the restrictions on its class.
 * The result says nothing the ontology doesn't, and compiles:
 *
 * - Only a restriction that limits every value is acted on: `owl:allValuesFrom` narrows a relationship's target, and an
 *   unqualified count (or `owl:FunctionalProperty`) sets a cardinality.  Anything else a restriction says is kept as
 *   an `@OwlStatement` on the line it qualifies.
 * - A member a parent already has isn't repeated, unless the child narrows its cardinality, or has axioms to keep on it.
 * - When parents disagree about a member's cardinality, the child restates it with the narrowest one.
 * - A restriction that would widen an inherited member's cardinality is kept as an `@OwlStatement`, and reported.
 * - A class whose restrictions use a relationship takes part in it, whatever kind of restriction it is.  It narrows
 *   the relationship (`isIssuedBy -> Insurer[]`) when the restrictions say something more specific about every value,
 *   and lists it on its own (`isIssuedBy`) otherwise.  The members of a union domain list it too.
 * - A narrowing must point to a concept that is the current target or a sub-class of it, and must not widen the
 *   cardinality.  A restriction that names an unrelated class, or would widen the cardinality, is kept as an
 *   `@OwlStatement`, reported, and the class keeps the target it would have without it.
 * - When parents narrow the same relationship differently, the child restates the most specific narrowing.
 *   When no narrowing is more specific than the others, the parents' narrowings are kept as `@OwlStatement`s instead,
 *   and reported.
 *
 * [hierarchy] holds only the classes that are concepts.
 */
internal class ConceptBodies(
   private val hierarchy: Hierarchy,
   private val valueFacts: Map<IRI, Map<MemberType, MemberFacts>>,
   /**
    * For each class, what its restrictions say about each object property that isn't a link to an enum or a
    * collapsed class.
    */
   private val linkFacts: Map<IRI, Map<IRI, PropertyFacts>>,
   private val functionalProperties: Set<IRI>,
   private val relationships: Map<IRI, RelationshipEnds>,
   /**
    * Axioms the reading of the ontology already put on each concept's declaration.
    */
   private val classAxioms: Map<IRI, List<String>>,
   private val unstated: Cardinality
) {
   private data class Target(val target: IRI, val cardinality: Cardinality)

   /**
    * What a class's own restrictions on a relationship come to.
    * [target] is what they narrow the relationship to, or null when they say nothing about every value's class
    * and the relationship has no target.
    * [onlyLeftOut] are the `owl:allValuesFrom` classes that couldn't be used, and [cardinalityLeftOut] is true when
    * the stated cardinality couldn't be: both are kept as `@OwlStatement`s.
    * [actedOn] is true when a class or cardinality the class states for every value was used.
    */
   private class OwnRestriction(
      val target: Target?,
      val onlyLeftOut: List<IRI>,
      val cardinalityLeftOut: Boolean,
      val actedOn: Boolean
   )

   private class LinkPass(
      val narrowings: Map<IRI, List<BodyNarrowing>>,
      val participations: Map<IRI, List<BodyParticipation>>,
      val axioms: Map<IRI, List<String>>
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

   fun compute(report: ImportReportBuilder): Map<IRI, ConceptBody> {
      val memberAxioms = mutableMapOf<IRI, MutableList<String>>()
      val members = computeMembers(report, memberAxioms)
      val links = computeLinks(report)
      return hierarchy.parentsFirst().associateWith { classIri ->
         val axioms = classAxioms[classIri].orEmpty() + memberAxioms[classIri].orEmpty() + links.axioms[classIri].orEmpty()
         ConceptBody(
            members[classIri].orEmpty(),
            links.narrowings[classIri].orEmpty(),
            links.participations[classIri].orEmpty(),
            axioms.distinct()
         )
      }
   }

   private fun computeMembers(report: ImportReportBuilder, conceptAxioms: MutableMap<IRI, MutableList<String>>): Map<IRI, List<BodyMember>> {
      val effective = mutableMapOf<IRI, Map<MemberType, Cardinality>>()
      val emitted = mutableMapOf<IRI, List<BodyMember>>()
      hierarchy.parentsFirst().forEach { classIri ->
         val inherited = hierarchy.parentsOf(classIri)
            .flatMap { parent -> effective[parent].orEmpty().map { (type, cardinality) -> type to (parent to cardinality) } }
            .groupBy({ it.first }, { it.second })
         val declared = valueFacts[classIri].orEmpty()

         val classEffective = mutableMapOf<MemberType, Cardinality>()
         val classMembers = mutableListOf<BodyMember>()
         (declared.keys + inherited.keys).sortedWith(memberComparator).forEach { type ->
            val order = memberOrder[type] ?: ""
            val fromParents = inherited[type].orEmpty()
            val parentCardinalities = fromParents.map { it.second }.distinct()
            val inheritedCardinality = parentCardinalities.minByOrNull { it.ordinal }
            val memberFacts = declared[type]
            if (memberFacts == null) {
               if (parentCardinalities.size > 1) {
                  classMembers.add(BodyMember(type, inheritedCardinality!!, order))
               }
               classEffective[type] = inheritedCardinality!!
               return@forEach
            }

            val facts = memberFacts.facts
            var cardinalityLeftOut = false
            val own: Cardinality? = when {
               facts.statesCardinality -> {
                  val choice = CardinalityRules.choose(facts.min, facts.max, memberFacts.functional, unstated)
                  reportRounding(report, choice, classIri, memberFacts.order, facts)
                  val chosen = choice.cardinality
                  if (chosen == null) {
                     // The class has no values for the property, so it isn't a member: the restrictions are kept on the concept
                     conceptAxioms.getOrPut(classIri) { mutableListOf() }.addAll(facts.allAxioms())
                     inheritedCardinality?.let { classEffective[type] = it }
                     return@forEach
                  }
                  val widened = fromParents.filter { (_, parentCardinality) -> chosen.isWiderThan(parentCardinality) }
                  widened.forEach { (parent, parentCardinality) ->
                     report.add(
                        ReportCode.MEMBER_CARDINALITY_CONFLICT,
                        listOf(classIri.stringValue(), order, parent.stringValue()),
                        detail = "${classIri.localName} states ${order.substringAfterLast('/')} as ${chosen.description}, which widens ${parentCardinality.description} inherited from ${parent.localName}"
                     )
                  }
                  cardinalityLeftOut = widened.isNotEmpty()
                  chosen.takeUnless { cardinalityLeftOut }
               }

               // Nothing stated about how many, so an inherited cardinality stands
               fromParents.isEmpty() -> CardinalityRules.choose(null, null, memberFacts.functional, unstated).cardinality
               else -> null
            }
            val axioms = facts.axiomsToKeep(cardinalityLeftOut = cardinalityLeftOut)
            val cardinality = own ?: inheritedCardinality!!
            val restatesParents = own != null && parentCardinalities.isNotEmpty() && parentCardinalities.all { it == own }
            val written = (own != null && !restatesParents) || parentCardinalities.size > 1 || axioms.isNotEmpty()
            if (written) {
               classMembers.add(BodyMember(type, cardinality, order, axioms))
            }
            classEffective[type] = cardinality
         }
         effective[classIri] = classEffective
         emitted[classIri] = classMembers
      }
      return emitted
   }

   /**
    * Narrowings are worked out in passes.  When parents narrow a relationship in ways no child can reconcile,
    * the parents' narrowings are kept as `@OwlStatement`s instead and the pass is repeated, until every concept compiles.
    */
   private fun computeLinks(report: ImportReportBuilder): LinkPass {
      val leftOut = mutableSetOf<Pair<IRI, IRI>>()
      val conflicts = ImportReportBuilder()
      while (true) {
         val passReport = ImportReportBuilder()
         val newlyLeftOut = mutableSetOf<Pair<IRI, IRI>>()
         val pass = linkPass(leftOut, passReport, conflicts, newlyLeftOut)
         if (newlyLeftOut.isEmpty() || leftOut.containsAll(newlyLeftOut)) {
            report.addAll(conflicts)
            report.addAll(passReport)
            return pass
         }
         leftOut.addAll(newlyLeftOut)
      }
   }

   private fun linkPass(
      leftOut: Set<Pair<IRI, IRI>>,
      report: ImportReportBuilder,
      conflicts: ImportReportBuilder,
      newlyLeftOut: MutableSet<Pair<IRI, IRI>>
   ): LinkPass {
      // The target each class has for each relationship it takes part in, when there is one
      val effective = mutableMapOf<IRI, Map<IRI, Target>>()
      // The relationships each class takes part in
      val takesPart = mutableMapOf<IRI, Set<IRI>>()
      val narrowings = mutableMapOf<IRI, List<BodyNarrowing>>()
      val participations = mutableMapOf<IRI, List<BodyParticipation>>()
      val axioms = mutableMapOf<IRI, List<String>>()

      hierarchy.parentsFirst().forEach { classIri ->
         val parents = hierarchy.parentsOf(classIri)
         val inherited = parents
            .flatMap { parent -> effective[parent].orEmpty().map { (property, target) -> property to (parent to target) } }
            .groupBy({ it.first }, { it.second })
         val inheritedParticipation = parents.flatMap { takesPart[it].orEmpty() }.toSet()
         val restricted = linkFacts[classIri].orEmpty()
         val sourceOf = relationships.values.filter { it.source == classIri }.map { it.property }
         val properties = (restricted.keys + inherited.keys + sourceOf + listedIn[classIri].orEmpty())
            .distinct()
            .sortedWith(iriOrder)

         val classEffective = mutableMapOf<IRI, Target>()
         val classTakesPart = inheritedParticipation.toMutableSet()
         val classNarrowings = mutableListOf<BodyNarrowing>()
         val classParticipations = mutableListOf<BodyParticipation>()
         val classAxioms = mutableListOf<String>()
         properties.forEach { property ->
            val ends = relationships[property]
            val facts = restricted[property]
            if (ends == null) {
               // Not imported as a relationship (eg: its name is taken by a class), so the restrictions are kept on the concept
               facts?.let { classAxioms.addAll(it.allAxioms()) }
               return@forEach
            }
            val alreadyTakesPart = property in inheritedParticipation || ends.source == classIri
            classTakesPart.add(property)

            val fromParents = inherited[property].orEmpty()
            val parentTargets = fromParents.map { it.second }.distinct()
            // When parents narrow along one line of inheritance, the child restates the most specific
            val restated = if (parentTargets.size > 1) {
               mostSpecific(parentTargets.map { it.target })?.let { Target(it, parentTargets.minOf { target -> target.cardinality }) }
            } else {
               null
            }
            val current = when {
               restated != null -> listOf(restated)
               parentTargets.isNotEmpty() -> parentTargets
               else -> listOfNotNull(ends.target?.let { Target(it, ends.cardinality) })
            }

            val own = facts?.let { ownRestriction(classIri, property, it, current, ends, (classIri to property) in leftOut, report) }
            val target = own?.target ?: restated ?: current.singleOrNull()
            val lineAxioms = facts?.axiomsToKeep(own!!.onlyLeftOut, own.cardinalityLeftOut).orEmpty()

            if (target == null && parentTargets.size > 1) {
               conflicts.add(
                  ReportCode.RELATIONSHIP_REFINEMENT_CONFLICT,
                  listOf(classIri.stringValue(), property.stringValue()) + fromParents.map { it.first.stringValue() },
                  detail = "${classIri.localName}'s parents narrow ${property.localName} to unrelated classes " +
                     "(${parentTargets.joinToString(", ") { it.target.localName }}), so those narrowings are kept as @OwlStatement instead"
               )
               val conflictingParents = fromParents.map { it.first }
               (conflictingParents + conflictingParents.flatMap { hierarchy.ancestors(it) }).forEach { ancestor ->
                  if (linkFacts[ancestor]?.get(property)?.only?.isNotEmpty() == true) {
                     newlyLeftOut.add(ancestor to property)
                  }
               }
            }
            target?.let { classEffective[property] = it }

            // A narrowing is written when the class's target differs from what each parent (or the relationship) gives it
            val baseline = parentTargets.ifEmpty { current }
            val narrows = target != null && (baseline.isEmpty() || baseline.any { it != target })
            when {
               narrows -> classNarrowings.add(BodyNarrowing(property, target!!.target, target.cardinality, lineAxioms))

               facts != null -> {
                  if (own!!.actedOn && own.target != null) {
                     report.add(
                        ReportCode.RESTRICTION_REDUNDANT,
                        listOf(classIri.stringValue(), property.stringValue()),
                        detail = "${classIri.localName} already has ${property.localName} -> ${own.target.target.localName}${own.target.cardinality.suffix}"
                     )
                  }
                  classParticipations.add(BodyParticipation(property, lineAxioms))
                  report.add(ReportCode.RELATIONSHIP_PARTICIPATION, listOf(classIri.stringValue(), property.stringValue()))
               }

               // A member of the relationship's union domain
               !alreadyTakesPart && parentTargets.isEmpty() -> {
                  classParticipations.add(BodyParticipation(property))
                  report.add(ReportCode.RELATIONSHIP_PARTICIPATION, listOf(classIri.stringValue(), property.stringValue()))
               }
            }
         }
         effective[classIri] = classEffective
         takesPart[classIri] = classTakesPart
         narrowings[classIri] = classNarrowings
         participations[classIri] = classParticipations
         axioms[classIri] = classAxioms
      }
      return LinkPass(narrowings, participations, axioms)
   }

   /**
    * What a class's own restrictions on a relationship come to.  [current] is the target the class would have
    * without them: inherited, or the relationship's own.  It's empty when the relationship has no target.
    * [onlyIsLeftOut] is true when the class's `owl:allValuesFrom` restrictions conflict with a sub-class's, so can't be used.
    */
   private fun ownRestriction(
      classIri: IRI,
      property: IRI,
      facts: PropertyFacts,
      current: List<Target>,
      ends: RelationshipEnds,
      onlyIsLeftOut: Boolean,
      report: ImportReportBuilder
   ): OwnRestriction {
      fun conflict(reason: String) {
         report.add(
            ReportCode.RELATIONSHIP_REFINEMENT_CONFLICT,
            listOf(classIri.stringValue(), property.stringValue()),
            detail = "$reason, so it's kept as @OwlStatement instead"
         )
      }

      val onlyLeftOut = mutableListOf<IRI>()
      // An enum or a collapsed class can't be the target of a relationship
      val onlyConcepts = facts.only.filter { it in hierarchy }
      onlyLeftOut.addAll(facts.only - onlyConcepts.toSet())
      if (onlyIsLeftOut) {
         onlyLeftOut.addAll(onlyConcepts)
      }
      var target = mostSpecific(current.map { it.target })
      if (onlyConcepts.isNotEmpty() && !onlyIsLeftOut) {
         val narrowed = mostSpecific(onlyConcepts + current.map { it.target })
         if (narrowed == null) {
            val named = (onlyConcepts + current.map { it.target }).distinct()
            conflict("${classIri.localName}'s ${property.localName} would have to be all of ${named.joinToString(", ") { it.localName }}, which are unrelated")
            onlyLeftOut.addAll(onlyConcepts)
         } else {
            target = narrowed
         }
      }

      var cardinality = current.minOfOrNull { it.cardinality } ?: ends.cardinality
      var cardinalityLeftOut = false
      if (facts.statesCardinality) {
         val choice = CardinalityRules.choose(facts.min, facts.max, property in functionalProperties, unstated)
         reportRounding(report, choice, classIri, property.stringValue(), facts)
         val chosen = choice.cardinality
         val widened = chosen?.let { current.firstOrNull { chosen.isWiderThan(it.cardinality) } }
         when {
            // No values at all, or nothing to give a cardinality to
            chosen == null || target == null -> cardinalityLeftOut = true
            widened != null -> {
               conflict("${chosen.description} would widen ${property.localName}'s current cardinality, ${widened.cardinality.description}")
               cardinalityLeftOut = true
            }

            else -> cardinality = chosen
         }
      }
      return OwnRestriction(
         target = target?.let { Target(it, cardinality) },
         onlyLeftOut = onlyLeftOut,
         cardinalityLeftOut = cardinalityLeftOut,
         actedOn = (facts.only - onlyLeftOut.toSet()).isNotEmpty() || (facts.statesCardinality && !cardinalityLeftOut)
      )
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
