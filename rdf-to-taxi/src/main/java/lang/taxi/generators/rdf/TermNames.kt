package lang.taxi.generators.rdf

import lang.taxi.ReservedWords
import lang.taxi.generators.NamingUtils
import lang.taxi.types.PrimitiveType
import lang.taxi.types.QualifiedName
import org.eclipse.rdf4j.model.IRI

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
    * A semantic type the importer creates, with no term of its own in the ontology.
    */
   SYNTHESIZED,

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
 * [name] is the name it wants.  [namespaceSuffix] is added to the name if it clashes with a declaration of the same kind.
 */
internal data class NameRequest(
   val key: String,
   val iris: List<String>,
   val namespace: String,
   val name: String,
   val kind: TermKind,
   val namespaceSuffix: String,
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
 * Names are given out in batches: classes first, then datatype properties, then synthesized types, then relationships.
 * A name taken in an earlier batch is kept.  A name kept from the lock file is held for its declaration from the start,
 * so nothing new in an earlier batch can take it.  When names clash:
 * - a datatype property that clashes with a class gets a `Value` suffix (eg: `IsinValue`)
 * - otherwise, every declaration that wants the name gets a suffix from its namespace (eg: `BondFi` and `BondParty`)
 * - if that still clashes, they're numbered
 */
internal class TermNames(
   private val profile: RdfImportProfile,
   private val text: TermText,
   private val report: ImportReportBuilder,
   /**
    * The names given by the previous import.  A term keeps its locked name, unless the profile names it explicitly,
    * or it has become a different kind of declaration.
    */
   private val lock: NameLock? = null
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

      fun qualify(namespace: String, name: String) = if (namespace.isEmpty()) name else "$namespace.$name"
   }

   private val qualifiedNamesByKey = mutableMapOf<String, String>()
   private val requestsByQualifiedName = mutableMapOf<String, NameRequest>()

   fun requestFor(iri: IRI, kind: TermKind, declarationKind: DeclarationKind): NameRequest = NameRequest(
      key = iri.stringValue(),
      iris = listOf(iri.stringValue()),
      namespace = profile.namespaceFor(iri.stringValue()),
      name = deriveName(iri, kind),
      kind = kind,
      namespaceSuffix = namespaceSuffixFor(iri),
      declarationKind = declarationKind
   )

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
      val valueSuffixed = mutableSetOf<String>()
      val namespaceSuffixed = mutableSetOf<String>()
      val clashes = LinkedHashMap<Set<String>, Pair<String, List<NameRequest>>>()

      fun qualifiedNameOf(request: NameRequest) = qualify(request.namespace, current.getValue(request.key))
      fun isTaken(qualifiedName: String, exceptKey: String) =
         qualifiedName in requestsByQualifiedName || isReservedForAnother(qualifiedName, listOf(exceptKey)) ||
            pending.any { it.key != exceptKey && qualifiedNameOf(it) == qualifiedName }

      // A declaration in no namespace can't be referred to from inside a namespace that declares the same short name:
      // there, the short name finds the namespace's own declaration.  So that's a clash too.
      // Moves one side of each such clash, and says whether it moved anything.
      fun resolveShadowing(): Boolean {
         val pendingKeys = pending.map { it.key }.toSet()
         fun nameOf(request: NameRequest) = qualifiedNamesByKey[request.key] ?: qualifiedNameOf(request)
         fun shadowedBy(request: NameRequest): List<NameRequest> {
            val shortName = current.getValue(request.key)
            return (requestsByQualifiedName.values + pending).filter { other ->
               other.key != request.key &&
                  other.namespace.isEmpty() != request.namespace.isEmpty() &&
                  QualifiedName.from(nameOf(other)).typeName == shortName
            }
         }
         // The declaration in no namespace moves, unless it was named in an earlier batch
         val moving = pending
            .map { request -> request to shadowedBy(request) }
            .filter { (request, others) -> others.isNotEmpty() && (request.namespace.isEmpty() || others.none { it.key in pendingKeys }) }
         moving.forEach { (request, others) ->
            val participants = others + request
            clashes.putIfAbsent(participants.map { it.key }.toSet(), current.getValue(request.key) to participants)
            val base = current.getValue(request.key)
            current[request.key] = if (request.key !in namespaceSuffixed) {
               namespaceSuffixed.add(request.key)
               base + request.namespaceSuffix
            } else {
               base + generateSequence(2) { it + 1 }.first { !isTaken(qualify(request.namespace, "$base$it"), request.key) }
            }
         }
         return moving.isNotEmpty()
      }

      while (true) {
         val clashing = pending.groupBy { qualifiedNameOf(it) }
            .filter { (qualifiedName, requests) ->
               requests.size > 1 || qualifiedName in requestsByQualifiedName || isReservedForAnother(qualifiedName, requests.map { it.key })
            }
         if (clashing.isEmpty()) {
            if (resolveShadowing()) continue else break
         }

         clashing.forEach { (qualifiedName, requests) ->
            val holder = requestsByQualifiedName[qualifiedName]
            val participants = listOfNotNull(holder) + requests
            clashes.putIfAbsent(participants.map { it.key }.toSet(), QualifiedName.from(qualifiedName).typeName to participants)

            fun canTakeValueSuffix(request: NameRequest) =
               holder?.kind == TermKind.CLASS && request.kind == TermKind.DATATYPE_PROPERTY && request.key !in valueSuffixed

            val movable = requests.filter { canTakeValueSuffix(it) || it.key !in namespaceSuffixed }
            if (movable.isNotEmpty()) {
               movable.forEach { request ->
                  if (canTakeValueSuffix(request)) {
                     current[request.key] = current.getValue(request.key) + "Value"
                     valueSuffixed.add(request.key)
                  } else {
                     current[request.key] = current.getValue(request.key) + request.namespaceSuffix
                     namespaceSuffixed.add(request.key)
                  }
               }
            } else {
               // Suffixes haven't separated them, so number them.  The first keeps its name, unless an earlier batch has it,
               // or the lock file holds it for something else.
               val nameIsHeld = holder != null || isReservedForAnother(qualifiedName, requests.map { it.key })
               val toNumber = if (nameIsHeld) requests else requests.drop(1)
               toNumber.forEach { request ->
                  val base = current.getValue(request.key)
                  val number = generateSequence(2) { it + 1 }
                     .first { !isTaken(qualify(request.namespace, "$base$it"), request.key) }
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
            participants.map { typeName(it.key) },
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

   /**
    * The suffix that separates a term from one of the same kind in another namespace: the last part of
    * its ontology namespace IRI, in upper camel case.  eg: `https://ontology.acme.example/fi/` gives `Fi`.
    */
   fun namespaceSuffixFor(iri: IRI): String {
      val namespaceIri = profile.namespaceIriFor(iri.stringValue()) ?: iri.namespace
      val lastSegment = namespaceIri.trimEnd('/', '#', ':').split('/', '#', ':').lastOrNull { it.isNotEmpty() } ?: ""
      return lastSegment.split(illegalCharacters).filter { it.isNotEmpty() }.joinToString("") { it.capitalised() }
   }

   private fun nameFromLocalName(localName: String, kind: TermKind): String = when (kind) {
      TermKind.DATATYPE_PROPERTY -> localName.replace(leadingHas, "").trimStart('_').ifEmpty { localName }.capitalised()
      TermKind.OBJECT_PROPERTY -> localName
      TermKind.CLASS, TermKind.SYNTHESIZED -> localName.capitalised()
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
