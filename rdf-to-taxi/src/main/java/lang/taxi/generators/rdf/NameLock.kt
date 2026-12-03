package lang.taxi.generators.rdf

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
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
   RELATIONSHIP
}

/**
 * The Taxi name a term was given.
 *
 * [key] is the term's IRI.
 * [label] is the term's label when it was named, so a reworded label can be reported.
 */
data class LockedName(
   val key: String,
   val kind: DeclarationKind,
   val name: String,
   val label: String? = null,
   val deprecated: Boolean = false
)

/**
 * Records the name given to every term, so later imports keep them.  On a later run, a term's name is taken
 * from the lock before any naming rule (other than an explicit name in the profile), so a reworded label
 * never renames anything.
 */
data class NameLock(
   val names: List<LockedName> = emptyList()
) {
   companion object {
      const val DEFAULT_FILE_NAME = "ontology-import.lock.json"

      /**
       * Written indented, with map keys sorted, so the same names always give the same bytes.
       * Fields this version doesn't know (such as those older versions wrote) are ignored when reading.
       */
      private val mapper: ObjectMapper = jacksonObjectMapper()
         .enable(SerializationFeature.INDENT_OUTPUT)
         .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
         .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
         .setSerializationInclusion(JsonInclude.Include.NON_NULL)

      fun fromJson(json: String): NameLock = mapper.readValue(json)

      /**
       * Reads the lock file, or returns null if there isn't one yet.
       */
      fun readIfPresent(path: Path): NameLock? = if (path.exists()) fromJson(path.readText()) else null
   }

   private val byKey = names.associateBy { it.key }

   fun lookup(key: String): LockedName? = byKey[key]

   fun toJson(): String = mapper.writeValueAsString(this) + "\n"
}

/**
 * What changed about one term since the previous import.
 */
enum class ChangeKind(val breaking: Boolean) {
   ADDED(false),
   DEPRECATED(false),
   LABEL_CHANGED(false),
   RENAMED(true),
   KIND_CHANGED(true),
   REMOVED(true)
}

data class NameChange(
   val change: ChangeKind,
   val key: String,
   val name: String?,
   val previousName: String?,
   val detail: String? = null
)

/**
 * The differences between this import and the previous one, from the two lock files.
 */
data class ChangeSummary(
   val changes: List<NameChange>
) {
   companion object {
      fun between(previous: NameLock, current: NameLock): ChangeSummary {
         val changes = mutableListOf<NameChange>()
         current.names.forEach { now ->
            val before = previous.lookup(now.key)
            when {
               before == null -> changes.add(NameChange(ChangeKind.ADDED, now.key, now.name, null, now.kind.name.lowercase()))
               before.kind != now.kind -> changes.add(
                  NameChange(ChangeKind.KIND_CHANGED, now.key, now.name, before.name, "${before.kind.name.lowercase()} -> ${now.kind.name.lowercase()}")
               )
               before.name != now.name -> changes.add(NameChange(ChangeKind.RENAMED, now.key, now.name, before.name))
               else -> {
                  if (now.deprecated && !before.deprecated) {
                     changes.add(NameChange(ChangeKind.DEPRECATED, now.key, now.name, before.name, "marked deprecated"))
                  }
                  if (now.label != before.label) {
                     changes.add(
                        NameChange(ChangeKind.LABEL_CHANGED, now.key, now.name, before.name, "label \"${before.label}\" -> \"${now.label}\", name kept from the lock file")
                     )
                  }
               }
            }
         }
         val currentKeys = current.names.map { it.key }.toSet()
         previous.names.filter { it.key !in currentKeys }.forEach { removed ->
            changes.add(NameChange(ChangeKind.REMOVED, removed.key, null, removed.name, "no longer emitted"))
         }
         return ChangeSummary(changes.sortedWith(compareBy({ it.change.ordinal }, { it.key })))
      }
   }

   val breaking: Boolean
      get() = changes.any { it.change.breaking }
}
