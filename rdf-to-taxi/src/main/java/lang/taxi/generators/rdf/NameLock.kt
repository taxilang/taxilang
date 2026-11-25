package lang.taxi.generators.rdf

import com.fasterxml.jackson.module.kotlin.readValue
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText

/**
 * The kind of declaration a term became.  A term whose kind changes between imports is a breaking change.
 */
enum class DeclarationKind {
   CONCEPT,
   ENUM,
   SEMANTIC_TYPE,
   SYNTHESIZED_TYPE,
   RELATIONSHIP
}

/**
 * The Taxi name a term was given.
 *
 * [key] is the term's IRI, or for a declaration the importer creates, a key made from the IRIs it comes from
 * (a synthesized type is `<class IRI> <property IRI>`, and a relationship split from a union domain is
 * `<property IRI> <member IRI>`).
 * [label] is the term's label when it was named, so a reworded label can be reported.
 */
data class LockedName(
   val key: String,
   val kind: DeclarationKind,
   val name: String,
   val packageName: String? = null,
   val label: String? = null,
   val deprecated: Boolean = false
)

/**
 * Records the name given to every term, so later imports keep them.  On a later run, a term's name is taken
 * from the lock before any naming rule (other than an explicit name in the profile), so a reworded label
 * never renames anything.  [packages] records each package's version.
 */
data class NameLock(
   val packages: Map<String, String> = emptyMap(),
   val names: List<LockedName> = emptyList()
) {
   companion object {
      const val DEFAULT_FILE_NAME = "ontology-import.lock.json"

      fun fromJson(json: String): NameLock = RdfImportJson.mapper.readValue(json)

      /**
       * Reads the lock file, or returns null if there isn't one yet.
       */
      fun readIfPresent(path: Path): NameLock? = if (path.exists()) fromJson(path.readText()) else null
   }

   private val byKey = names.associateBy { it.key }

   fun lookup(key: String): LockedName? = byKey[key]

   fun toJson(): String = RdfImportJson.mapper.writeValueAsString(this) + "\n"
}

/**
 * What changed about one term since the previous import.
 */
enum class ChangeKind(val breaking: Boolean, val heading: String) {
   ADDED(false, "ADDED"),
   DEPRECATED(false, "DEPRECATED"),
   LABEL_CHANGED(false, "UNCHANGED NAME, LABEL CHANGED"),
   RENAMED(true, "RENAMED (breaking)"),
   KIND_CHANGED(true, "CHANGED KIND (breaking)"),
   REMOVED(true, "REMOVED (breaking)")
}

data class NameChange(
   val change: ChangeKind,
   val key: String,
   val name: String?,
   val previousName: String?,
   val packageName: String?,
   val detail: String? = null
)

/**
 * The differences between this import and the previous one, from the two lock files.
 * [suggestedVersions] suggests a version for each package: the next major version when it has a breaking change.
 */
data class ChangeSummary(
   val changes: List<NameChange>,
   val suggestedVersions: Map<String, String>
) {
   companion object {
      fun between(previous: NameLock, current: NameLock): ChangeSummary {
         val changes = mutableListOf<NameChange>()
         current.names.forEach { now ->
            val before = previous.lookup(now.key)
            when {
               before == null -> changes.add(NameChange(ChangeKind.ADDED, now.key, now.name, null, now.packageName, now.kind.name.lowercase()))
               before.kind != now.kind -> changes.add(
                  NameChange(ChangeKind.KIND_CHANGED, now.key, now.name, before.name, now.packageName, "${before.kind.name.lowercase()} -> ${now.kind.name.lowercase()}")
               )
               before.name != now.name -> changes.add(NameChange(ChangeKind.RENAMED, now.key, now.name, before.name, now.packageName))
               else -> {
                  if (now.deprecated && !before.deprecated) {
                     changes.add(NameChange(ChangeKind.DEPRECATED, now.key, now.name, before.name, now.packageName, "marked deprecated"))
                  }
                  if (now.label != before.label) {
                     changes.add(
                        NameChange(ChangeKind.LABEL_CHANGED, now.key, now.name, before.name, now.packageName, "label \"${before.label}\" -> \"${now.label}\", name kept from the lock file")
                     )
                  }
               }
            }
         }
         val currentKeys = current.names.map { it.key }.toSet()
         previous.names.filter { it.key !in currentKeys }.forEach { removed ->
            changes.add(NameChange(ChangeKind.REMOVED, removed.key, null, removed.name, removed.packageName, "no longer emitted"))
         }
         val sorted = changes.sortedWith(compareBy({ it.change.ordinal }, { it.key }))
         return ChangeSummary(sorted, suggestVersions(previous, current, sorted))
      }

      private fun suggestVersions(previous: NameLock, current: NameLock, changes: List<NameChange>): Map<String, String> {
         return current.packages.mapValues { (packageName, version) ->
            val previousVersion = previous.packages[packageName] ?: return@mapValues version
            val breaking = changes.any { it.packageName == packageName && it.change.breaking }
            val (major, minor) = parts(previousVersion)
            when {
               breaking -> "${maxOf(major, parts(version).first) + 1}.0.0"
               compareVersions(version, previousVersion) > 0 -> version
               changes.any { it.packageName == packageName } -> "$major.${minor + 1}.0"
               else -> version
            }
         }.toSortedMap()
      }

      private fun parts(version: String): Triple<Int, Int, Int> {
         val numbers = version.substringBefore('-').substringBefore('+').split('.').map { it.toIntOrNull() ?: 0 }
         return Triple(numbers.getOrElse(0) { 0 }, numbers.getOrElse(1) { 0 }, numbers.getOrElse(2) { 0 })
      }

      private fun compareVersions(a: String, b: String): Int {
         val (a1, a2, a3) = parts(a)
         val (b1, b2, b3) = parts(b)
         return compareValuesBy(Triple(a1, a2, a3), Triple(b1, b2, b3), { it.first }, { it.second }, { it.third })
      }
   }

   val breaking: Boolean
      get() = changes.any { it.change.breaking }

   fun toText(): String = buildString {
      appendLine("CHANGES SINCE THE LAST IMPORT")
      if (changes.isEmpty()) {
         appendLine("  none")
      }
      changes.groupBy { it.change }.forEach { (change, changesOfKind) ->
         appendLine("  ${change.heading}")
         changesOfKind.forEach { nameChange ->
            val name = listOfNotNull(nameChange.previousName?.takeIf { it != nameChange.name }, nameChange.name).joinToString(" -> ")
            val detail = nameChange.detail?.let { "  ($it)" } ?: ""
            appendLine("    ${nameChange.key}  $name$detail")
         }
      }
      suggestedVersions.forEach { (packageName, version) -> appendLine("  Suggested version for $packageName: $version") }
   }.trimEnd()
}
