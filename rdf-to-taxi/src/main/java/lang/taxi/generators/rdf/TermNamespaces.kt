package lang.taxi.generators.rdf

import lang.taxi.TaxiLexer
import lang.taxi.TaxiParser
import org.antlr.v4.runtime.BaseErrorListener
import org.antlr.v4.runtime.CharStreams
import org.antlr.v4.runtime.CommonTokenStream
import org.antlr.v4.runtime.RecognitionException
import org.antlr.v4.runtime.Recognizer
import org.antlr.v4.runtime.Token
import org.eclipse.rdf4j.model.IRI

/**
 * Checks names against Taxi's grammar.
 */
internal object TaxiNamespaceNames {
   private val whitespaceOrBacktick = Regex("[\\s`]")

   /**
    * True when Taxi can read [namespace] as a namespace, eg: `acme.fi`.  False for an empty namespace, and for one with
    * a part Taxi reads as a keyword (eg: `fibo.external`), or with characters a name can't contain (eg: `acme-fi`).
    */
   fun isLegal(namespace: String): Boolean {
      if (namespace.isEmpty() || whitespaceOrBacktick.containsMatchIn(namespace)) return false
      var failed = false
      val listener = object : BaseErrorListener() {
         override fun syntaxError(
            recognizer: Recognizer<*, *>?,
            offendingSymbol: Any?,
            line: Int,
            charPositionInLine: Int,
            msg: String?,
            e: RecognitionException?
         ) {
            failed = true
         }
      }
      val lexer = TaxiLexer(CharStreams.fromString(namespace)).apply {
         removeErrorListeners()
         addErrorListener(listener)
      }
      val tokens = CommonTokenStream(lexer)
      val parser = TaxiParser(tokens).apply {
         removeErrorListeners()
         addErrorListener(listener)
      }
      parser.qualifiedName()
      return !failed && tokens.LA(1) == Token.EOF
   }

   /**
    * Explains why a namespace from the profile can't be used, or returns null if it can.
    */
   fun problemWith(namespace: String): String? = when {
      namespace.isEmpty() -> "it's empty"
      isLegal(namespace) -> null
      else -> {
         val badParts = namespace.split('.').filter { !isLegal(it) }
         if (badParts.isEmpty()) {
            "Taxi can't read it as a namespace"
         } else {
            "Taxi can't read ${badParts.joinToString(", ") { "\"$it\"" }} as part of a namespace: " +
               "it's a Taxi keyword, or contains characters a name can't have"
         }
      }
   }
}

/**
 * Chooses the Taxi namespace each term is written into, so that nothing is written in no namespace.
 *
 * - A term whose IRI matches an entry in the profile's `namespaces` goes in that namespace.
 * - Every other term goes in `<base>.<vocabulary>`, eg: `qudt.dcterms` for `http://purl.org/dc/terms/description`.
 *
 * The base is the profile's `defaultNamespace` when set.  Otherwise it comes from the name of the package the import
 * is written into: `taxonomies/qudt` gives `qudt`.
 *
 * The vocabulary is the prefix the source files declare for the term's namespace IRI (eg: `@prefix dcterms:`), or
 * when they declare none, the last part of the namespace IRI.  It's made lower case, with characters a name can't
 * contain left out, and a `_` added if it's a Taxi keyword (eg: `external_`).  When two namespace IRIs would get
 * the same namespace, the first in IRI order keeps it, and the others are numbered (eg: `dcterms2`).
 *
 * Namespaces given by the previous import (recorded in the lock file) are kept.  Each namespace chosen this way
 * is listed in the report, so it can be mapped in the profile instead.
 */
internal class TermNamespaces(
   private val profile: RdfImportProfile,
   private val graph: OntologyGraph,
   private val report: ImportReportBuilder,
   private val lock: NameLock? = null
) {
   companion object {
      /**
       * A name built from [text] that Taxi can read as one part of a namespace: lower case, with characters a name
       * can't contain left out.  Null if nothing is left.
       */
      fun namespacePart(text: String): String? {
         val joined = TermNames.words(text).joinToString("").lowercase()
         if (joined.isEmpty()) return null
         val startsWell = if (joined.first().isDigit()) "_$joined" else joined
         return if (TaxiNamespaceNames.isLegal(startsWell)) startsWell else "${startsWell}_"
      }

      /**
       * The namespace part for a package name, eg: `qudt` for `taxonomies/qudt`.
       */
      fun basePartFor(packageName: String): String? = namespacePart(packageName.substringAfterLast('/'))
   }

   /**
    * The namespace chosen for each ontology namespace IRI the profile doesn't map.
    */
   private val derived = mutableMapOf<String, String>()

   /**
    * The namespaces chosen for terms the profile doesn't map, keyed by the ontology namespace IRI.
    */
   val derivedNamespaces: Map<String, String>
      get() = derived.toSortedMap()

   /**
    * Chooses the namespace for every term in [terms] that the profile doesn't map.
    * [packageName] is the package the import is written into, used when the profile has no `defaultNamespace`.
    *
    * Throws [RdfImportException] when a term needs a namespace, and there's nothing to build it from.
    */
   fun choose(terms: Collection<IRI>, packageName: String?) {
      val unmapped = terms
         .filter { profile.namespaceIriFor(it.stringValue()) == null }
         .map { it.namespace }
         .distinct()
         .sorted()
         .filter { it !in derived }
      if (unmapped.isEmpty()) return

      val base = profile.defaultNamespace.ifEmpty { null }
         ?: packageName?.let { basePartFor(it) }
         ?: throw RdfImportException(
            "These ontology namespaces aren't mapped to a Taxi namespace, and there's no namespace to put them under:\n" +
               unmapped.joinToString("\n") { " - $it" } +
               "\nSet defaultNamespace (or, for taxi import rdf, defaultPackage) in the import profile, or map each of them in namespaces."
         )

      // Namespaces already in use can't be given to anything else
      val taken = (profile.namespaces.values + derived.values).toMutableSet()
      val locked = lock?.namespaces.orEmpty().filterKeys { profile.namespaceIriFor(it) == null }
      taken.addAll(locked.filterKeys { it !in unmapped }.values)

      val (keptFromLock, toChoose) = unmapped.partition { namespaceIri ->
         val lockedNamespace = locked[namespaceIri]
         if (lockedNamespace != null && lockedNamespace !in taken) {
            taken.add(lockedNamespace)
            derived[namespaceIri] = lockedNamespace
            true
         } else {
            false
         }
      }
      keptFromLock.forEach { namespaceIri ->
         report.add(ReportCode.NAMESPACE_DERIVED, namespaceIri, detail = "kept from the lock file", taxiName = derived.getValue(namespaceIri))
      }
      toChoose.forEach { namespaceIri ->
         val prefix = graph.prefixFor(namespaceIri)?.let { prefix -> namespacePart(prefix)?.let { prefix to it } }
         val (source, vocabulary) = if (prefix != null) {
            "the source files declare the prefix ${prefix.first}: for it" to prefix.second
         } else {
            "from the namespace IRI, as the source files declare no prefix for it" to
               (namespacePart(TermNames.lastSegmentOf(namespaceIri)) ?: "vocabulary")
         }
         val wanted = "$base.$vocabulary"
         val namespace = generateSequence(1) { it + 1 }
            .map { if (it == 1) wanted else "$wanted$it" }
            .first { it !in taken }
         taken.add(namespace)
         derived[namespaceIri] = namespace
         report.add(ReportCode.NAMESPACE_DERIVED, namespaceIri, detail = source, taxiName = namespace)
      }
   }

   /**
    * The Taxi namespace a term is written into.  For a term the profile doesn't map, [choose] must have been called first.
    */
   fun namespaceFor(iri: IRI): String {
      profile.namespaceFor(iri.stringValue())?.let { return it }
      return derived[iri.namespace] ?: error("No namespace has been chosen for ${iri.namespace}")
   }
}
