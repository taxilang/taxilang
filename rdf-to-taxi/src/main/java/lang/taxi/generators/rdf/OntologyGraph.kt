package lang.taxi.generators.rdf

import org.eclipse.rdf4j.model.BNode
import org.eclipse.rdf4j.model.IRI
import org.eclipse.rdf4j.model.Literal
import org.eclipse.rdf4j.model.Model
import org.eclipse.rdf4j.model.Resource
import org.eclipse.rdf4j.model.Value
import org.eclipse.rdf4j.model.impl.LinkedHashModel
import org.eclipse.rdf4j.model.vocabulary.OWL
import org.eclipse.rdf4j.model.vocabulary.RDF
import org.eclipse.rdf4j.model.vocabulary.RDFS
import org.eclipse.rdf4j.model.vocabulary.SKOS
import org.eclipse.rdf4j.model.vocabulary.XSD
import org.eclipse.rdf4j.rio.RDFFormat
import org.eclipse.rdf4j.rio.Rio
import java.io.StringReader
import java.nio.file.Path
import kotlin.io.path.inputStream
import kotlin.io.path.name

/**
 * An RDF document to import: its content, and the syntax it's written in.
 * [name] is used in the import report.
 */
data class RdfSource(val name: String, val content: String, val format: RDFFormat = RDFFormat.TURTLE) {
   companion object {
      /**
       * Reads a file, choosing the syntax from its extension (eg: `.ttl`, `.rdf`, `.owl`, `.nt`).
       * `.owl` files are read as RDF/XML.
       */
      fun fromFile(path: Path): RdfSource {
         val format = Rio.getParserFormatForFileName(path.name)
            .orElseGet {
               if (path.name.endsWith(".owl")) RDFFormat.RDFXML else error("Can't tell the RDF syntax of ${path.name} from its extension")
            }
         val content = path.inputStream().use { it.readBytes().toString(Charsets.UTF_8) }
         return RdfSource(path.name, content, format)
      }
   }
}

/**
 * Read-only queries over the statements loaded from one or more RDF documents.
 * Every query that returns several terms returns them in IRI order, so output doesn't depend on the order of the input.
 */
internal class OntologyGraph(val model: Model) {
   companion object {
      fun load(sources: List<RdfSource>): OntologyGraph {
         val model = LinkedHashModel()
         sources.forEach { source ->
            model.addAll(Rio.parse(StringReader(source.content), "", source.format))
         }
         return OntologyGraph(model)
      }

      /**
       * Built-in terms that never become a declaration of their own.
       */
      private val BUILT_IN_CLASSES = setOf(OWL.THING, OWL.NOTHING, RDFS.RESOURCE, RDFS.LITERAL, OWL.CLASS, RDFS.CLASS)
   }

   fun objects(subject: Resource, predicate: IRI): List<Value> = model.filter(subject, predicate, null).objects().toList()

   fun iriObjects(subject: Resource, predicate: IRI): List<IRI> =
      objects(subject, predicate).filterIsInstance<IRI>().sortedBy { it.stringValue() }

   fun subjectsOfType(type: IRI): List<IRI> =
      model.filter(null, RDF.TYPE, type).subjects().filterIsInstance<IRI>().distinct().sortedBy { it.stringValue() }

   fun subjectsWith(predicate: IRI): List<IRI> =
      model.filter(null, predicate, null).subjects().filterIsInstance<IRI>().distinct().sortedBy { it.stringValue() }

   fun hasType(subject: Resource, type: IRI): Boolean = model.contains(subject, RDF.TYPE, type)

   fun isBuiltInClass(iri: IRI): Boolean = iri in BUILT_IN_CLASSES

   /**
    * True for XSD datatypes and the RDF / RDFS literal types: things that describe a value, not a class of things.
    */
   fun isDatatype(iri: IRI): Boolean {
      return iri.namespace == XSD.NAMESPACE || iri == RDFS.LITERAL || iri == RDF.LANGSTRING ||
         iri == RDFS.DATATYPE || hasType(iri, RDFS.DATATYPE)
   }

   /**
    * The anonymous restrictions a class lists as superclasses, eg: `[ a owl:Restriction ; owl:onProperty ... ]`
    */
   fun restrictionsOn(classIri: IRI): List<Resource> =
      objects(classIri, RDFS.SUBCLASSOF).filterIsInstance<BNode>().filter { model.contains(it, OWL.ONPROPERTY, null) }

   /**
    * The anonymous superclasses of a class that aren't restrictions, such as unions and intersections.
    */
   fun otherClassExpressionsOn(classIri: IRI): List<Resource> =
      objects(classIri, RDFS.SUBCLASSOF).filterIsInstance<BNode>().filterNot { model.contains(it, OWL.ONPROPERTY, null) }

   fun integer(subject: Resource, predicate: IRI): Int? =
      objects(subject, predicate).filterIsInstance<Literal>().firstOrNull()?.let { literal ->
         literal.label.trim().toIntOrNull()
      }

   fun isTrue(subject: Resource, predicate: IRI): Boolean =
      objects(subject, predicate).filterIsInstance<Literal>().any { it.label.trim().equals("true", ignoreCase = true) }
}

/**
 * Builds the docs for a term from its labels and definitions, in one language.
 */
internal class TermText(private val graph: OntologyGraph, private val language: String) {

   /**
    * The doc block for a term: its label, a blank line, its definition (or comment, if it has no definition),
    * a blank line, then its alternative labels on one line.  Parts the term doesn't have are left out.
    * Returns null when the term has none of them.
    */
   fun docFor(iri: IRI): String? {
      val label = label(iri)
      val definition = texts(iri, SKOS.DEFINITION).firstOrNull() ?: texts(iri, RDFS.COMMENT).firstOrNull()
      val altLabels = texts(iri, SKOS.ALT_LABEL)
      val alsoKnownAs = if (altLabels.isEmpty()) null else "Also known as: ${altLabels.joinToString(", ")}"
      val parts = listOfNotNull(label, definition, alsoKnownAs)
      return if (parts.isEmpty()) null else parts.joinToString("\n\n")
   }

   fun label(iri: IRI): String? = texts(iri, RDFS.LABEL).firstOrNull() ?: texts(iri, SKOS.PREF_LABEL).firstOrNull()

   /**
    * The text values of a property in the chosen language, with text tagged with the language
    * ahead of untagged text, and in alphabetical order after that.
    */
   private fun texts(iri: IRI, predicate: IRI): List<String> {
      return graph.objects(iri, predicate)
         .filterIsInstance<Literal>()
         .mapNotNull { literal ->
            val tag = literal.language.orElse(null)
            when {
               tag == null -> 1 to literal.label
               tag.equals(language, ignoreCase = true) || tag.lowercase().startsWith(language.lowercase() + "-") -> 0 to literal.label
               else -> null
            }
         }
         .map { (priority, text) -> priority to cleanText(text) }
         .filter { (_, text) -> text.isNotEmpty() }
         .sortedWith(compareBy({ it.first }, { it.second }))
         .map { it.second }
         .distinct()
   }

   /**
    * Docs end at `]]`, so it can't appear inside them.
    */
   private fun cleanText(text: String): String = text.trim().replace("]]", "] ]")
}
