package lang.taxi.generators.rdf

import org.eclipse.rdf4j.model.IRI
import org.eclipse.rdf4j.model.vocabulary.OWL
import org.eclipse.rdf4j.model.vocabulary.RDFS

/**
 * The ontologies (`owl:Ontology`) in the loaded files, and which one each term belongs to.
 * A term the profile doesn't map to a namespace is written under a namespace named after its ontology.
 *
 * - A term belongs to the ontology that defines it (`rdfs:isDefinedBy`), or failing that, the ontology whose IRI is
 *   the longest prefix of the term's IRI.
 * - An ontology is named after the last part of its IRI: `fi` for `https://ontology.acme.example/fi/`.
 *   When two ontologies would get the same name, the second is numbered: `fi-2`.
 * - A term no loaded ontology defines belongs to `shared`. When the files have no `owl:Ontology`, every term
 *   belongs to `ontology`.
 */
internal class OntologyModules(private val graph: OntologyGraph) {
   /**
    * Each ontology's name, keyed by its IRI, in IRI order.
    */
   private val names: Map<String, String> = run {
      val ontologies = graph.subjectsOfType(OWL.ONTOLOGY)
      // An ontology's header (its label, version, authors, licence, and so on) is metadata, not axioms
      ontologies.forEach { graph.markUsed(it) }
      // rdfs:isDefinedBy only says which ontology a term belongs to, which is read here
      graph.statementsWith(RDFS.ISDEFINEDBY)
      val usedNames = mutableSetOf<String>()
      ontologies.associate { ontology ->
         val wanted = ontology.stringValue().trimEnd('/', '#').substringAfterLast('/').substringAfterLast('#')
            .replace(Regex("[^A-Za-z0-9._-]+"), "-").ifEmpty { "ontology" }
         ontology.stringValue() to generateSequence(1) { it + 1 }.map { if (it == 1) wanted else "$wanted-$it" }.first { usedNames.add(it) }
      }
   }

   /**
    * The name of the ontology a term belongs to.
    */
   fun nameOf(term: IRI): String {
      if (names.isEmpty()) {
         return "ontology"
      }
      val termIri = term.stringValue()
      val definedBy = graph.iriObjects(term, RDFS.ISDEFINEDBY).map { it.stringValue() }
      names.entries.firstOrNull { (ontology, _) -> ontology in definedBy }?.let { return it.value }
      return names.entries
         .filter { (ontology, _) -> termIri.startsWith(ontology) || termIri.startsWith(ontology.trimEnd('/', '#') + "#") }
         .maxByOrNull { (ontology, _) -> ontology.length }
         ?.value
         ?: "shared"
   }
}
