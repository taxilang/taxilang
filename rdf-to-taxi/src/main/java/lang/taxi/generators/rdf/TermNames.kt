package lang.taxi.generators.rdf

import lang.taxi.ReservedWords
import lang.taxi.generators.NamingUtils
import lang.taxi.types.PrimitiveType
import lang.taxi.types.QualifiedName
import org.eclipse.rdf4j.model.IRI

/**
 * The kinds of ontology term that get a Taxi name.  Each is named slightly differently.
 */
internal enum class TermKind {
   /**
    * Becomes a concept.  The name starts with an upper case letter.
    */
   CLASS,

   /**
    * Becomes a semantic type.  A leading `has` is dropped, and the name starts with an upper case letter.
    */
   DATATYPE_PROPERTY,

   /**
    * Becomes a relationship.  The local name is kept as it is, as it reads as a verb (eg: `hasIssuer`).
    */
   OBJECT_PROPERTY
}

/**
 * Gives each ontology term a Taxi name, and makes sure no two terms get the same one.
 *
 * Names come from the first of these that applies:
 * 1. an explicit name in the profile
 * 2. the term's label, when its local name is opaque (eg: `FI_0000522`)
 * 3. the term's local name
 *
 * Characters that can't appear in a Taxi name become `_`, and names that are Taxi keywords
 * or built-in types get a `_` suffix.
 */
internal class TermNames(
   private val profile: RdfImportProfile,
   private val text: TermText,
   private val report: ImportReportBuilder
) {
   companion object {
      private val illegalCharacters = Regex("[^A-Za-z0-9_]+")
      private val reservedNames: Set<String> = ReservedWords.words +
         NamingUtils.reservedWordsFromLexer() +
         PrimitiveType.entries.map { QualifiedName.from(it.qualifiedName).typeName }

      /**
       * `hasMaturityDate` becomes `MaturityDate`, but `hash` is left alone.
       */
      private val leadingHas = Regex("^has(?=[A-Z0-9_])")
   }

   private val qualifiedNamesByIri = mutableMapOf<String, String>()
   private val irisByQualifiedName = mutableMapOf<String, String>()

   /**
    * Names the term, if it hasn't been named already, and returns its qualified name.
    */
   fun assign(iri: IRI, kind: TermKind): String {
      qualifiedNamesByIri[iri.stringValue()]?.let { return it }
      val namespace = profile.namespaceFor(iri.stringValue())
      val name = deriveName(iri, kind)
      val qualifiedName = withoutCollision(iri, namespace, name, kind)
      qualifiedNamesByIri[iri.stringValue()] = qualifiedName
      irisByQualifiedName[qualifiedName] = iri.stringValue()
      return qualifiedName
   }

   fun qualifiedName(iri: IRI): String =
      qualifiedNamesByIri[iri.stringValue()] ?: error("No name has been assigned to ${iri.stringValue()}")

   private fun deriveName(iri: IRI, kind: TermKind): String {
      profile.names[iri.stringValue()]?.let { return it }

      val localName = localName(iri)
      val name = if (profile.opaqueLocalNamePattern.matches(localName)) {
         val label = text.label(iri)
         if (label != null) {
            nameFromLabel(label, kind).also { name ->
               report.add(ReportCode.NAME_FROM_LABEL, iri.stringValue(), detail = "label \"$label\"", taxiName = name)
            }
         } else {
            report.add(ReportCode.NAME_OPAQUE, iri.stringValue(), taxiName = localName)
            localName
         }
      } else {
         nameFromLocalName(localName, kind)
      }
      val legalName = name.replace(illegalCharacters, "_")
         .let { if (it.isEmpty() || it.first().isDigit()) "_$it" else it }
      return if (legalName in reservedNames) {
         "${legalName}_".also { report.add(ReportCode.NAME_RESERVED, iri.stringValue(), taxiName = it) }
      } else {
         legalName
      }
   }

   private fun localName(iri: IRI): String {
      return iri.localName.ifEmpty {
         iri.stringValue().trimEnd('/', '#').substringAfterLast('/').substringAfterLast('#')
      }
   }

   private fun nameFromLocalName(localName: String, kind: TermKind): String = when (kind) {
      TermKind.CLASS -> localName.capitalised()
      TermKind.DATATYPE_PROPERTY -> localName.replace(leadingHas, "").trimStart('_').ifEmpty { localName }.capitalised()
      TermKind.OBJECT_PROPERTY -> localName
   }

   /**
    * Joins the label's words in camel case, eg: `day count convention` becomes `DayCountConvention`.
    */
   private fun nameFromLabel(label: String, kind: TermKind): String {
      val allWords = label.split(illegalCharacters).filter { it.isNotEmpty() }
      val words = if (kind == TermKind.DATATYPE_PROPERTY && allWords.size > 1 && allWords.first().equals("has", ignoreCase = true)) {
         allWords.drop(1)
      } else {
         allWords
      }
      val upperCamel = words.joinToString("") { it.capitalised() }
      return if (kind == TermKind.OBJECT_PROPERTY) upperCamel.replaceFirstChar { it.lowercase() } else upperCamel
   }

   /**
    * Classes are named first, so they keep their names.  A semantic type that clashes gets a `Value` suffix.
    * Anything else that clashes gets a number.
    */
   private fun withoutCollision(iri: IRI, namespace: String, name: String, kind: TermKind): String {
      fun qualify(candidate: String) = if (namespace.isEmpty()) candidate else "$namespace.$candidate"
      val wanted = qualify(name)
      val holder = irisByQualifiedName[wanted] ?: return wanted

      val preferred = if (kind == TermKind.DATATYPE_PROPERTY) listOf("${name}Value") else emptyList()
      val candidates = preferred.asSequence() + generateSequence(2) { it + 1 }.map { "${preferred.firstOrNull() ?: name}$it" }
      val chosen = candidates.map { qualify(it) }.first { it !in irisByQualifiedName }
      report.add(
         ReportCode.NAME_COLLISION,
         listOf(iri.stringValue(), holder),
         detail = "$name is already used by $holder",
         taxiName = QualifiedName.from(chosen).typeName
      )
      return chosen
   }

   private fun String.capitalised(): String = replaceFirstChar { it.uppercaseChar() }
}
