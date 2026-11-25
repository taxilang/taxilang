package lang.taxi.generators.rdf

import org.eclipse.rdf4j.model.IRI

/**
 * Parent links between terms (classes, or properties) with no loops, so they can become Taxi inheritance.
 *
 * [parents] holds each term's parents, in IRI order.
 */
internal class Hierarchy private constructor(
   private val terms: List<IRI>,
   val parents: Map<IRI, List<IRI>>
) {
   companion object {
      /**
       * Builds the hierarchy from the parents the ontology states.
       *
       * Where terms are each other's ancestors, the link that closes the loop is left out, and reported as [cycleCode].
       */
      fun build(
         terms: Collection<IRI>,
         statedParents: Map<IRI, List<IRI>>,
         report: ImportReportBuilder,
         cycleCode: ReportCode
      ): Hierarchy {
         val sortedTerms = terms.sortedBy { it.stringValue() }
         val parents = sortedTerms.associateWith { term ->
            statedParents[term].orEmpty().filter { it != term }.distinct().sortedBy { it.stringValue() }.toMutableList()
         }
         removeCycles(sortedTerms, parents, report, cycleCode)
         return Hierarchy(sortedTerms, parents)
      }

      private fun removeCycles(
         terms: List<IRI>,
         parents: Map<IRI, MutableList<IRI>>,
         report: ImportReportBuilder,
         cycleCode: ReportCode
      ) {
         val onPath = mutableSetOf<IRI>()
         val finished = mutableSetOf<IRI>()
         fun visit(term: IRI) {
            if (term in finished) return
            onPath.add(term)
            parents[term]?.toList()?.forEach { parent ->
               if (parent in onPath) {
                  parents.getValue(term).remove(parent)
                  report.add(
                     cycleCode,
                     listOf(term.stringValue(), parent.stringValue()),
                     detail = "${term.localName} and ${parent.localName} are each other's ancestors, so ${term.localName} doesn't inherit ${parent.localName}"
                  )
               } else {
                  visit(parent)
               }
            }
            onPath.remove(term)
            finished.add(term)
         }
         terms.forEach { visit(it) }
      }
   }

   private val ancestorsCache = mutableMapOf<IRI, Set<IRI>>()

   operator fun contains(term: IRI): Boolean = term in parents

   /**
    * The same hierarchy, with [extraTerms] added as terms with no parents.
    */
   fun withTerms(extraTerms: Collection<IRI>): Hierarchy {
      val newTerms = extraTerms.filterNot { it in parents }
      return Hierarchy(
         (terms + newTerms).distinct().sortedBy { it.stringValue() },
         parents + newTerms.associateWith { emptyList() }
      )
   }

   /**
    * Only the terms in [kept], and the links between them.
    */
   fun restrictedTo(kept: Set<IRI>): Hierarchy {
      return Hierarchy(
         terms.filter { it in kept },
         parents.filterKeys { it in kept }.mapValues { (_, termParents) -> termParents.filter { it in kept } }
      )
   }

   /**
    * The same hierarchy, without parents that are already ancestors through another parent
    * (as happens in an ontology that has been through a reasoner), so each `inherits` list is as short as it can be.
    * [onRedundant] is called for each link left out.
    */
   fun withoutRedundantParents(onRedundant: (term: IRI, parent: IRI) -> Unit): Hierarchy {
      val reduced = parents.mapValues { (term, termParents) ->
         termParents.filter { parent ->
            val redundant = termParents.any { other -> other != parent && parent in ancestors(other) }
            if (redundant) {
               onRedundant(term, parent)
            }
            !redundant
         }
      }
      return Hierarchy(terms, reduced)
   }

   fun parentsOf(term: IRI): List<IRI> = parents[term].orEmpty()

   fun ancestors(term: IRI): Set<IRI> = ancestorsCache.getOrPut(term) {
      parentsOf(term).flatMap { parent -> listOf(parent) + ancestors(parent) }.toSet()
   }

   fun isSameOrDescendant(term: IRI, ancestor: IRI): Boolean = term == ancestor || ancestor in ancestors(term)

   /**
    * Every term, with parents ahead of their children.  Terms are otherwise in IRI order.
    */
   fun parentsFirst(): List<IRI> {
      val ordered = LinkedHashSet<IRI>()
      fun visit(term: IRI) {
         if (term in ordered) return
         parentsOf(term).forEach { visit(it) }
         ordered.add(term)
      }
      terms.forEach { visit(it) }
      return ordered.toList()
   }
}
