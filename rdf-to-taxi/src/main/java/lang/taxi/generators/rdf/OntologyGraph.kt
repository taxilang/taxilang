package lang.taxi.generators.rdf

import org.eclipse.rdf4j.common.xml.XMLReaderFactory
import org.eclipse.rdf4j.model.BNode
import org.eclipse.rdf4j.model.IRI
import org.eclipse.rdf4j.model.Literal
import org.eclipse.rdf4j.model.Model
import org.eclipse.rdf4j.model.Resource
import org.eclipse.rdf4j.model.Statement
import org.eclipse.rdf4j.model.Value
import org.eclipse.rdf4j.model.impl.LinkedHashModel
import org.eclipse.rdf4j.model.vocabulary.OWL
import org.eclipse.rdf4j.model.vocabulary.RDF
import org.eclipse.rdf4j.model.vocabulary.RDFS
import org.eclipse.rdf4j.model.vocabulary.SKOS
import org.eclipse.rdf4j.model.vocabulary.XSD
import org.eclipse.rdf4j.rio.ParserConfig
import org.eclipse.rdf4j.rio.RDFFormat
import org.eclipse.rdf4j.rio.RDFParseException
import org.eclipse.rdf4j.rio.Rio
import org.eclipse.rdf4j.rio.helpers.StatementCollector
import org.eclipse.rdf4j.rio.helpers.XMLParserSettings
import org.eclipse.rdf4j.rio.RDFParser
import org.xml.sax.SAXException
import org.xml.sax.XMLReader
import java.io.ByteArrayInputStream
import java.io.StringReader
import java.nio.file.Path
import kotlin.io.path.name
import kotlin.io.path.readBytes

/**
 * An RDF document to import: its content, and the syntax it's written in.
 * [name] is used in the import report.
 * [baseUri] is the document's own address, used to resolve relative IRIs such as `rdf:about="#Bond"`.
 */
class RdfSource private constructor(
   val name: String,
   private val content: Content,
   val format: RDFFormat,
   val baseUri: String
) {
   /**
    * A document that has already been read as text.
    */
   constructor(name: String, content: String, format: RDFFormat = RDFFormat.TURTLE, baseUri: String = "") :
      this(name, Content.Text(content), format, baseUri)

   private sealed class Content {
      data class Text(val text: String) : Content()

      /**
       * The bytes of a file.  The parser works out their encoding, eg: from an XML declaration or a byte order mark.
       */
      class Bytes(val bytes: ByteArray) : Content()
   }

   /**
    * The size of the document: characters for text, bytes for a file.
    */
   internal val length: Long
      get() = when (content) {
         is Content.Text -> content.text.length.toLong()
         is Content.Bytes -> content.bytes.size.toLong()
      }

   internal fun parseWith(parser: RDFParser) {
      when (content) {
         is Content.Text -> parser.parse(StringReader(content.text), baseUri)
         is Content.Bytes -> parser.parse(ByteArrayInputStream(content.bytes), baseUri)
      }
   }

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
         return RdfSource(path.name, Content.Bytes(path.readBytes()), format, path.toUri().toString())
      }
   }
}

/**
 * A class written without a name, such as `[ owl:unionOf ( fi:Bond fi:Loan ) ]`.
 * [node] is the blank node that holds it.
 */
internal sealed class ClassExpression {
   abstract val node: Resource

   data class Restriction(override val node: Resource) : ClassExpression()
   data class Union(override val node: Resource, val members: List<Value>) : ClassExpression()
   data class Intersection(override val node: Resource, val members: List<Value>) : ClassExpression()
   data class Complement(override val node: Resource) : ClassExpression()
   data class OneOf(override val node: Resource, val members: List<Value>) : ClassExpression()
   data class Other(override val node: Resource) : ClassExpression()
}

/**
 * Read-only queries over the statements loaded from one or more RDF documents.
 * Every query that returns several terms returns them in IRI order, so output doesn't depend on the order of the input.
 *
 * The graph keeps track of the statements the importer has used.  [unusedStatements] lists the rest,
 * so the import report can count them, and nothing is lost without a trace.
 */
internal class OntologyGraph(
   val model: Model,
   /**
    * The prefixes the source files declare (eg: `@prefix dcterms: <http://purl.org/dc/terms/>` in Turtle, or
    * `xmlns:dct="http://purl.org/dc/terms/"` in RDF/XML), keyed by namespace IRI, with the number of files declaring each.
    */
   private val declaredPrefixes: Map<String, Map<String, Int>> = emptyMap()
) {
   companion object {
      fun load(sources: List<RdfSource>): OntologyGraph {
         val model = LinkedHashModel()
         val prefixes = mutableMapOf<String, MutableMap<String, Int>>()
         sources.forEach { source ->
            val prefixesInSource = mutableSetOf<Pair<String, String>>()
            val collector = object : StatementCollector(model) {
               override fun handleNamespace(prefix: String, uri: String) {
                  prefixesInSource.add(prefix to uri)
               }
            }
            val parser = Rio.createParser(source.format)
               .setParserConfig(parserConfig(source))
               .setRDFHandler(collector)
            try {
               source.parseWith(parser)
            } catch (e: RDFParseException) {
               throw RdfImportException("Can't read ${source.name}: ${e.message}")
            }
            // A default namespace (`@prefix : <...>`, or `xmlns="..."`) has no name to use
            prefixesInSource.filter { (prefix, _) -> prefix.isNotEmpty() }.forEach { (prefix, uri) ->
               prefixes.getOrPut(uri) { mutableMapOf() }.merge(prefix, 1, Int::plus)
            }
         }
         return OntologyGraph(model, prefixes)
      }

      /**
       * RDF/XML written by ontology editors such as Protégé declares entities in a DOCTYPE
       * (eg: `<!ENTITY owl "http://www.w3.org/2002/07/owl#">`), and uses them to shorten IRIs.
       * RDF4J rejects every DOCTYPE by default, so we allow them, but still refuse to load anything
       * from outside the file: no external entities, and no external DTDs.
       * Secure processing stays on, which limits how far entities can expand.
       */
      private fun parserConfig(source: RdfSource): ParserConfig {
         val config = ParserConfig()
            .set(XMLParserSettings.DISALLOW_DOCTYPE_DECL, false)
            .set(XMLParserSettings.LOAD_EXTERNAL_DTD, false)
            .set(XMLParserSettings.EXTERNAL_GENERAL_ENTITIES, false)
            .set(XMLParserSettings.EXTERNAL_PARAMETER_ENTITIES, false)
            .set(XMLParserSettings.SECURE_PROCESSING, true)
         if (source.format == RDFFormat.RDFXML) {
            config.set(XMLParserSettings.CUSTOM_XML_READER, xmlReaderFor(source))
         }
         return config
      }

      /**
       * From Java 24, Java's XML parser refuses a document that uses entities more than 2,500 times, or whose
       * entities add more than 100,000 characters in all.  A large ontology that uses an entity in every IRI
       * goes past both (FIBO does).
       *
       * Both limits are raised in proportion to the document's own size, so a document can use an entity
       * wherever it likes, but entities can't make it more than [ENTITY_TEXT_FACTOR] times longer.
       * The limit on how large one entity can grow is left as it is.  A document whose entities expand
       * without bound (eg: "billion laughs") is still refused.
       */
      private fun xmlReaderFor(source: RdfSource): XMLReader {
         val reader = XMLReaderFactory.createXMLReader()
         val length = source.length
         // Each use of an entity takes at least 3 characters (&a;), so a document can't use more than this many
         val expansions = maxOf(DEFAULT_ENTITY_EXPANSION_LIMIT, length / 3)
         val entityText = maxOf(DEFAULT_TOTAL_ENTITY_SIZE_LIMIT, length * ENTITY_TEXT_FACTOR)
         setLimit(reader, ENTITY_EXPANSION_LIMIT, expansions)
         setLimit(reader, TOTAL_ENTITY_SIZE_LIMIT, entityText)
         return reader
      }

      private fun setLimit(reader: XMLReader, property: String, limit: Long) {
         try {
            reader.setProperty(property, limit.coerceAtMost(Int.MAX_VALUE.toLong()).toString())
         } catch (e: SAXException) {
            // Not Java's own parser, so it applies its own limits
         }
      }

      private const val ENTITY_EXPANSION_LIMIT = "jdk.xml.entityExpansionLimit"
      private const val DEFAULT_ENTITY_EXPANSION_LIMIT = 2_500L
      private const val TOTAL_ENTITY_SIZE_LIMIT = "jdk.xml.totalEntitySizeLimit"
      private const val DEFAULT_TOTAL_ENTITY_SIZE_LIMIT = 100_000L
      private const val ENTITY_TEXT_FACTOR = 10L

      /**
       * Built-in terms that never become a declaration of their own.
       */
      private val BUILT_IN_CLASSES = setOf(OWL.THING, OWL.NOTHING, RDFS.RESOURCE, RDFS.LITERAL, OWL.CLASS, RDFS.CLASS)
   }

   private val used = mutableSetOf<Statement>()

   /**
    * The prefix the source files declare for a namespace IRI.  When they declare several, the one most files use,
    * and of those, the first alphabetically.  Null when none declares one.
    */
   fun prefixFor(namespaceIri: String): String? =
      declaredPrefixes[namespaceIri].orEmpty().entries
         .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
         .firstOrNull()?.key

   private fun <T : Iterable<Statement>> T.markUsed(): T = also { statements -> used.addAll(statements) }

   fun objects(subject: Resource, predicate: IRI): List<Value> =
      model.filter(subject, predicate, null).markUsed().map { it.`object` }

   fun iriObjects(subject: Resource, predicate: IRI): List<IRI> =
      objects(subject, predicate).filterIsInstance<IRI>().sortedBy { it.stringValue() }

   fun subjectsOfType(type: IRI): List<IRI> =
      model.filter(null, RDF.TYPE, type).filter { it.subject is IRI }.markUsed()
         .map { it.subject as IRI }.distinct().sortedBy { it.stringValue() }

   /**
    * The subjects of statements with this predicate.  The statements aren't marked as used:
    * this only finds terms, and the statements are read again when each term is.
    */
   fun subjectsWith(predicate: IRI): List<IRI> =
      model.filter(null, predicate, null).subjects().filterIsInstance<IRI>().distinct().sortedBy { it.stringValue() }

   /**
    * Every statement with this predicate, marked as used.
    */
   fun statementsWith(predicate: IRI): List<Statement> = model.filter(null, predicate, null).toList().markUsed()

   /**
    * Every `rdf:type` statement whose subject is an IRI.  They aren't marked as used.
    */
   fun typeStatements(): List<Statement> = model.filter(null, RDF.TYPE, null).filter { it.subject is IRI }

   fun hasType(subject: Resource, type: IRI): Boolean {
      val statements = model.filter(subject, RDF.TYPE, type).toList().markUsed()
      return statements.isNotEmpty()
   }

   /**
    * True when the IRI appears anywhere in the loaded statements.
    */
   fun mentions(iri: IRI): Boolean =
      model.contains(iri, null, null) || model.contains(null, null, iri) || model.contains(null, iri, null)

   fun isBuiltInClass(iri: IRI): Boolean = iri in BUILT_IN_CLASSES

   /**
    * True for XSD datatypes and the RDF / RDFS literal types: things that describe a value, not a class of things.
    */
   fun isDatatype(iri: IRI): Boolean {
      return iri.namespace == XSD.NAMESPACE || iri == RDFS.LITERAL || iri == RDF.LANGSTRING ||
         iri == RDFS.DATATYPE || model.contains(iri, RDF.TYPE, RDFS.DATATYPE)
   }

   /**
    * What kind of anonymous class a blank node describes.
    */
   fun classExpression(node: Resource): ClassExpression = when {
      model.contains(node, OWL.ONPROPERTY, null) -> ClassExpression.Restriction(node)
      model.contains(node, OWL.UNIONOF, null) -> ClassExpression.Union(node, list(objects(node, OWL.UNIONOF).first()))
      model.contains(node, OWL.INTERSECTIONOF, null) ->
         ClassExpression.Intersection(node, list(objects(node, OWL.INTERSECTIONOF).first()))
      model.contains(node, OWL.COMPLEMENTOF, null) -> ClassExpression.Complement(node)
      model.contains(node, OWL.ONEOF, null) -> ClassExpression.OneOf(node, list(objects(node, OWL.ONEOF).first()))
      else -> ClassExpression.Other(node)
   }

   /**
    * The items of an RDF list, eg: `( fi:Bond fi:Loan )`.
    */
   fun list(head: Value): List<Value> {
      val items = mutableListOf<Value>()
      var current: Value = head
      val visited = mutableSetOf<Value>()
      while (current is Resource && current != RDF.NIL && visited.add(current)) {
         objects(current, RDF.FIRST).firstOrNull()?.let { items.add(it) }
         current = objects(current, RDF.REST).firstOrNull() ?: break
      }
      return items
   }

   /**
    * Marks every statement about a term as used, along with those about the blank nodes it refers to
    * (such as the members of a list, or a nested restriction).
    * Used when a term or axiom is reported as a whole, so its parts aren't counted again.
    */
   fun markUsed(subject: Resource) {
      val pending = ArrayDeque<Resource>().apply { add(subject) }
      val visited = mutableSetOf<Resource>()
      while (pending.isNotEmpty()) {
         val next = pending.removeFirst()
         if (!visited.add(next)) continue
         model.filter(next, null, null).forEach { statement ->
            used.add(statement)
            (statement.`object` as? BNode)?.let { pending.add(it) }
         }
      }
   }

   fun markUsed(statement: Statement) {
      used.add(statement)
      (statement.`object` as? BNode)?.let { markUsed(it) }
   }

   /**
    * The statements no part of the importer has used.
    */
   fun unusedStatements(): List<Statement> = model.filterNot { it in used }

   /**
    * A whole number, such as a cardinality.  A number too large for an Int is read as Int.MAX_VALUE:
    * every number above 1 is treated the same way, so the exact value doesn't matter.
    */
   fun integer(subject: Resource, predicate: IRI): Int? =
      objects(subject, predicate).filterIsInstance<Literal>().firstOrNull()?.let { literal ->
         literal.label.trim().toBigIntegerOrNull()?.min(Int.MAX_VALUE.toBigInteger())?.toInt()
      }

   /**
    * True when the value is a boolean true, written either as `true` or as `1`.
    */
   fun isTrue(subject: Resource, predicate: IRI): Boolean =
      objects(subject, predicate).filterIsInstance<Literal>().any { literal ->
         val label = literal.label.trim()
         label.equals("true", ignoreCase = true) || label == "1"
      }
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
    * Docs end at `]]`, so it can't appear inside them.  Every `]` followed by another gets a space after it,
    * so a longer run such as `]]]` is broken up too.
    */
   private fun cleanText(text: String): String = text.trim().replace(Regex("\\](?=\\])"), "] ")
}
