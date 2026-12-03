package lang.taxi.generators.rdf

import lang.taxi.ReservedWords
import lang.taxi.generators.NamingUtils
import lang.taxi.types.PrimitiveType
import lang.taxi.types.QualifiedName
import org.eclipse.rdf4j.model.IRI
import org.eclipse.rdf4j.model.util.Values

/**
 * The kinds of declaration that get a Taxi name.  Each is named slightly differently.
 */
internal enum class TermKind {
   /**
    * A class, which becomes a concept, an enum or (when collapsed) a semantic type.
    * The name starts with an upper case letter.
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
 * A declaration that needs a name.
 *
 * [key] identifies the declaration: the term's IRI, or for a declaration the importer creates, a key made from the IRIs it comes from.
 * [iris] are the ontology terms it comes from, used in the report.
 * [name] is the name it wants.  [module] is the namespace part it moves into if its name clashes with a declaration
 * from another module: the last part of its ontology namespace IRI, eg: `contracts` for `…/FND/Agreements/Contracts/`.
 */
internal data class NameRequest(
   val key: String,
   val iris: List<String>,
   val namespace: String,
   val name: String,
   val kind: TermKind,
   val module: String?,
   val declarationKind: DeclarationKind
)

/**
 * Gives each declaration a Taxi name, and makes sure no two get the same one.
 *
 * Names come from the first of these that applies:
 * 1. an explicit name in the profile
 * 2. the term's label, when its local name is opaque (eg: `FI_0000522`)
 * 3. the term's local name
 *
 * Characters that can't appear in a Taxi name become `_`, and names that are Taxi keywords
 * or built-in types get a `_` suffix.
 *
 * Names are given out in batches: classes first, then datatype properties, then relationships.
 * A name taken in an earlier batch is kept.  A name kept from the lock file is held for its declaration from the start,
 * so nothing new in an earlier batch can take it.  When names clash:
 * - a datatype property that clashes with a class gets a `Value` suffix (eg: `IsinValue`)
 * - otherwise, each declaration that wants the name moves into a namespace named after its module, and keeps the name
 *   (eg: `fibo.contracts.hasCounterparty` and `fibo.privatelabelmbsissuance.hasCounterparty`)
 * - if that doesn't separate them (they come from the same module), they're numbered
 *
 * Each term is written in the namespace the profile's `namespaces` maps it to.  Any other term goes in
 * `<base>.<vocabulary>`, eg: `qudt.dcterms.Description`:
 * - the base is the last part of the name of the package the term is written into (eg: `qudt` for `taxonomies/qudt`),
 *   or the profile's `defaultNamespace` when it's set
 * - the vocabulary is the prefix the source files declare for the term's namespace IRI (eg: `@prefix dcterms:`), or else
 *   the last part of that IRI.  When two namespace IRIs would get the same one, the one named second is numbered (eg: `dcterms2`).
 *   Terms are named in IRI order, classes first, so this doesn't depend on the order of the input.
 * Each namespace chosen this way is reported, so it can be mapped in the profile instead.
 */
internal class TermNames(
   private val profile: RdfImportProfile,
   private val text: TermText,
   private val report: ImportReportBuilder,
   private val graph: OntologyGraph,
   /**
    * Which package each term is written into.  Unless the profile sets `defaultNamespace`, a term it doesn't map is
    * written under a namespace named after its package.
    */
   private val packaging: Packaging,
   /**
    * The names given by the previous import.  A term keeps its locked name, unless the profile names it explicitly,
    * or it has become a different kind of declaration.
    */
   private val lock: NameLock? = null
) {
   companion object {
      private val identifier = Regex("[A-Za-z_][A-Za-z0-9_]*")
      private val illegalCharacters = Regex("[^A-Za-z0-9_]+")
      private val reservedNames: Set<String> = ReservedWords.words +
         NamingUtils.reservedWordsFromLexer() +
         PrimitiveType.entries.map { QualifiedName.from(it.qualifiedName).typeName }

      /**
       * `hasMaturityDate` becomes `MaturityDate`, but `hash` is left alone.
       */
      private val leadingHas = Regex("^has(?=[A-Z0-9_])")

      fun qualify(namespace: String, name: String) = if (namespace.isEmpty()) name else "$namespace.$name"

      /**
       * The words in [text]: the runs of characters that can appear in a Taxi name.
       */
      fun words(text: String): List<String> = text.split(illegalCharacters).filter { it.isNotEmpty() }

      /**
       * The last part of an ontology namespace IRI, eg: `fi` for `https://ontology.acme.example/fi/`.
       */
      fun lastSegmentOf(namespaceIri: String): String =
         namespaceIri.trimEnd('/', '#', ':').split('/', '#', ':').lastOrNull { it.isNotEmpty() } ?: ""

      /**
       * True when Taxi can read [namespace]: each part between the dots is a name that isn't a Taxi keyword or built-in type.
       * eg: `acme.fi`, but not `fibo.external`, `acme-fi` or an empty namespace.
       */
      fun isReadableNamespace(namespace: String): Boolean =
         namespace.split('.').all { part -> identifier.matches(part) && part !in reservedNames }

      /**
       * One part of a namespace, made from [text]: its words joined in lower case, eg: `vocabterms` for `Vocab-Terms`.
       * A `_` is added before a leading digit, and after a Taxi keyword (eg: `external_`).  Null when [text] has no words.
       */
      fun namespacePart(text: String): String? {
         val joined = words(text).joinToString("").lowercase().ifEmpty { return null }
         val part = if (joined.first().isDigit()) "_$joined" else joined
         return if (part in reservedNames) "${part}_" else part
      }
   }

   /**
    * The namespace given to each ontology namespace IRI the profile doesn't map, keyed by the base it's under and the IRI.
    */
   private val derivedNamespaces = mutableMapOf<Pair<String, String>, String>()

   /**
    * The Taxi namespace a term is written into.  A namespace chosen for a term the profile doesn't map is reported the
    * first time.  If another ontology namespace already has it, it's numbered (eg: `dcterms2`).
    */
   fun namespaceFor(iri: IRI): String {
      profile.namespaceFor(iri.stringValue())?.let { return it }
      val (base, baseSource) = if (profile.defaultNamespace.isNotEmpty()) {
         profile.defaultNamespace to "defaultNamespace"
      } else {
         val packageName = packaging.packageOfTerm(iri)
         (namespacePart(packageName.substringAfterLast('/')) ?: "ontology") to "the name of its package, $packageName"
      }
      return derivedNamespaces.getOrPut(base to iri.namespace) {
         val prefix = graph.prefixFor(iri.namespace)
         val wanted = "$base.${namespacePart(prefix ?: lastSegmentOf(iri.namespace)) ?: "vocabulary"}"
         val namespace = generateSequence(1) { it + 1 }.map { if (it == 1) wanted else "$wanted$it" }.first { it !in derivedNamespaces.values && it !in profile.namespaces.values }
         val vocabularySource = prefix?.let { "the prefix $it: the source files declare" } ?: "the last part of the namespace IRI"
         report.add(ReportCode.NAMESPACE_DERIVED, iri.namespace, detail = "named after $vocabularySource, under $base (from $baseSource)", taxiName = namespace)
         namespace
      }
   }

   private val qualifiedNamesByKey = mutableMapOf<String, String>()
   private val requestsByQualifiedName = mutableMapOf<String, NameRequest>()

   fun requestFor(iri: IRI, kind: TermKind, declarationKind: DeclarationKind): NameRequest = NameRequest(
      key = iri.stringValue(),
      iris = listOf(iri.stringValue()),
      namespace = namespaceFor(iri),
      name = deriveName(iri, kind),
      kind = kind,
      module = moduleOf(iri.stringValue()),
      declarationKind = declarationKind
   )

   /**
    * The namespace part a declaration moves into when its name clashes with one from another module: the last part of
    * its ontology namespace IRI, eg: `contracts` for `…/FND/Agreements/Contracts/hasCounterparty`.
    * Null for a key that isn't an IRI.
    */
   private fun moduleOf(key: String): String? =
      runCatching { Values.iri(key) }.getOrNull()?.let { namespacePart(lastSegmentOf(it.namespace)) }

   /**
    * Every declaration named so far, with the name it was given, in the order they were named.
    */
   val assigned: List<Pair<NameRequest, String>>
      get() = assignedRequests.map { it to qualifiedNamesByKey.getValue(it.key) }

   private val assignedRequests = mutableListOf<NameRequest>()

   /**
    * The name the lock file gives a declaration, if it should be kept.
    */
   private fun lockedName(request: NameRequest): String? = lockedName(request.key, request.declarationKind)

   private fun lockedName(key: String, declarationKind: DeclarationKind): String? {
      if (key in profile.names) return null
      val locked = lock?.lookup(key) ?: return null
      val lockedNamespace = QualifiedName.from(locked.name).namespace
      // A name in no namespace comes from an import made before every term was given a namespace, so isn't kept
      if (lockedNamespace.isEmpty()) return null
      // A namespace the profile now maps the term to wins over the lock, as an explicit name does.  The lock may also
      // have the term in its module's namespace under the mapped one, where a clash moved it: it stays there, even
      // once the clash is gone.
      profile.namespaceFor(key)?.let { mapped ->
         val moduleNamespace = moduleOf(key)?.let { qualify(mapped, it) }
         if (lockedNamespace != mapped && lockedNamespace != moduleNamespace) return null
      }
      return locked.name.takeIf { locked.kind == declarationKind }
   }

   /**
    * Names from the lock file held for the declarations this import will name, keyed by the name, with the key of
    * the declaration that holds it.
    */
   private val heldNames = mutableMapOf<String, String>()

   /**
    * Holds the lock file's names for every declaration this import will name, before any batch is named.
    * Without this, a new class (named in the first batch) could take the locked name of an existing property
    * (named in a later batch), renaming the property.
    */
   fun reserveLockedNames(declarations: Map<String, DeclarationKind>) {
      declarations.forEach { (key, declarationKind) ->
         lockedName(key, declarationKind)?.let { name -> heldNames.putIfAbsent(name, key) }
      }
   }

   private fun isReservedForAnother(qualifiedName: String, keys: Collection<String>): Boolean =
      heldNames[qualifiedName]?.let { it !in keys } ?: false

   /**
    * True when a declaration with this key has been named.
    */
   fun isNamed(key: String): Boolean = key in qualifiedNamesByKey

   fun qualifiedName(iri: IRI): String = qualifiedName(iri.stringValue())

   fun qualifiedName(key: String): String =
      qualifiedNamesByKey[key] ?: error("No name has been assigned to $key")

   fun typeName(key: String): String = QualifiedName.from(qualifiedName(key)).typeName

   /**
    * Names a batch of declarations.  Names given in earlier batches are kept.
    */
   fun assign(requests: List<NameRequest>) {
      val unnamed = requests.filter { it.key !in qualifiedNamesByKey }.distinctBy { it.key }
      assignedRequests.addAll(unnamed)
      // Names kept from the lock file are taken first, so anything new that wants the same name is the one that changes
      val (_, pending) = unnamed.partition { request ->
         val lockedName = lockedName(request)
         if (lockedName != null && lockedName !in requestsByQualifiedName) {
            qualifiedNamesByKey[request.key] = lockedName
            requestsByQualifiedName[lockedName] = request
            true
         } else {
            false
         }
      }
      val current = pending.associateTo(LinkedHashMap()) { it.key to it.name }
      val currentNamespace = pending.associateTo(LinkedHashMap()) { it.key to it.namespace }
      val valueSuffixed = mutableSetOf<String>()
      val moved = mutableSetOf<String>()
      val clashes = LinkedHashMap<Set<String>, Pair<String, List<NameRequest>>>()

      fun qualifiedNameOf(request: NameRequest) = qualify(currentNamespace.getValue(request.key), current.getValue(request.key))
      fun isTaken(qualifiedName: String, exceptKey: String) =
         qualifiedName in requestsByQualifiedName || isReservedForAnother(qualifiedName, listOf(exceptKey)) ||
            pending.any { it.key != exceptKey && qualifiedNameOf(it) == qualifiedName }

      while (true) {
         val clashing = pending.groupBy { qualifiedNameOf(it) }
            .filter { (qualifiedName, requests) ->
               requests.size > 1 || qualifiedName in requestsByQualifiedName || isReservedForAnother(qualifiedName, requests.map { it.key })
            }
         if (clashing.isEmpty()) break

         clashing.forEach { (qualifiedName, requests) ->
            val holder = requestsByQualifiedName[qualifiedName]
            val participants = listOfNotNull(holder) + requests
            clashes.putIfAbsent(participants.map { it.key }.toSet(), QualifiedName.from(qualifiedName).typeName to participants)

            fun canTakeValueSuffix(request: NameRequest) =
               holder?.kind == TermKind.CLASS && request.kind == TermKind.DATATYPE_PROPERTY && request.key !in valueSuffixed

            // Moving into a module's namespace only separates declarations from different modules, including one the
            // lock file holds the name for
            val otherModules = participants.map { it.key to it.module } +
               listOfNotNull(heldNames[qualifiedName]?.let { key -> key to moduleOf(key) })
            fun canMove(request: NameRequest) = request.module != null && request.key !in moved &&
               otherModules.none { (key, module) -> key != request.key && module == request.module }

            val movable = requests.filter { canTakeValueSuffix(it) || canMove(it) }
            if (movable.isNotEmpty()) {
               movable.forEach { request ->
                  if (canTakeValueSuffix(request)) {
                     current[request.key] = current.getValue(request.key) + "Value"
                     valueSuffixed.add(request.key)
                  } else {
                     currentNamespace[request.key] = qualify(currentNamespace.getValue(request.key), request.module!!)
                     moved.add(request.key)
                  }
               }
            } else {
               // Neither a suffix nor a module's namespace has separated them, so number them.  The first keeps its name, unless an earlier batch has it,
               // or the lock file holds it for something else.
               val nameIsHeld = holder != null || isReservedForAnother(qualifiedName, requests.map { it.key })
               val toNumber = if (nameIsHeld) requests else requests.drop(1)
               toNumber.forEach { request ->
                  val base = current.getValue(request.key)
                  val number = generateSequence(2) { it + 1 }
                     .first { !isTaken(qualify(currentNamespace.getValue(request.key), "$base$it"), request.key) }
                  current[request.key] = "$base$number"
               }
            }
         }
      }

      pending.forEach { request ->
         val qualifiedName = qualifiedNameOf(request)
         qualifiedNamesByKey[request.key] = qualifiedName
         requestsByQualifiedName[qualifiedName] = request
      }
      clashes.values.forEach { (wanted, participants) ->
         report.addWithNames(
            ReportCode.NAME_COLLISION,
            participants.map { it.iris.first() },
            participants.map { qualifiedName(it.key) },
            detail = "all wanted $wanted"
         )
      }
   }

   /**
    * The name a term wants, before clashes are resolved.
    */
   fun deriveName(iri: IRI, kind: TermKind): String = derivedNames.getOrPut(iri to kind) { derive(iri, kind) }

   private val derivedNames = mutableMapOf<Pair<IRI, TermKind>, String>()

   private fun derive(iri: IRI, kind: TermKind): String {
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
      val legalName = legalName(name)
      return if (legalName in reservedNames) {
         "${legalName}_".also { report.add(ReportCode.NAME_RESERVED, iri.stringValue(), taxiName = it) }
      } else {
         legalName
      }
   }

   /**
    * Replaces characters that can't appear in a Taxi name with `_`.
    */
   fun legalName(name: String): String = name.replace(illegalCharacters, "_")
      .let { if (it.isEmpty() || it.first().isDigit()) "_$it" else it }

   fun isReserved(name: String): Boolean = name in reservedNames

   fun localName(iri: IRI): String {
      return iri.localName.ifEmpty {
         iri.stringValue().trimEnd('/', '#').substringAfterLast('/').substringAfterLast('#')
      }
   }

   private fun nameFromLocalName(localName: String, kind: TermKind): String = when (kind) {
      TermKind.DATATYPE_PROPERTY -> localName.replace(leadingHas, "").trimStart('_').ifEmpty { localName }.capitalised()
      TermKind.OBJECT_PROPERTY -> localName
      TermKind.CLASS -> localName.capitalised()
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

   private fun String.capitalised(): String = replaceFirstChar { it.uppercaseChar() }
}
