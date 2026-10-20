package lang.taxi.generators

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import lang.taxi.generators.SchemaMetadataAnnotations.ParseResult

/**
 * The property, named [key], that holds a member's annotations in a JSON-shaped source - an
 * OpenAPI spec's `x-taxi-annotations`, an Avro schema's `taxi.annotations` - and the edits a
 * [SourceAnnotator] makes to it: [set], [add] and [remove].
 *
 * The property is a list of strings in Taxi annotation syntax, read back with
 * [SchemaMetadataAnnotations]. A single string is accepted too, as the readers accept it, and
 * is rewritten as a list when edited. Entries are kept as written wherever an edit doesn't
 * touch them, including ones that can't be read.
 */
class JsonAnnotationsProperty(val key: String) {

   /** Writes [annotations] as the element's property; none removes the key rather than leaving an empty list */
   fun set(node: ObjectNode, annotations: List<String>) {
      if (annotations.isEmpty()) {
         node.remove(key)
      } else {
         val list = node.putArray(key)
         annotations.forEach { list.add(it) }
      }
   }

   /**
    * Adds [annotation] to the ones declared on [node]. One already declared with the same name
    * is replaced in place; a new one goes at the end. Returns why it couldn't be added, or
    * null when it was.
    */
   fun add(node: ObjectNode, annotation: String): String? {
      val added = when (val parsed = SchemaMetadataAnnotations.parse(annotation)) {
         is ParseResult.Invalid -> return "'$annotation' isn't a valid annotation, so it wasn't added: ${parsed.reason}"
         is ParseResult.Parsed -> parsed.annotations.singleOrNull()
            ?: return "'$annotation' should be a single annotation, such as \"@Id\", so it wasn't added"
      }
      val declared = declared(node)
      val (kept, replaced) = declared.withoutAnnotationsNamed(added.name)
      // A replaced annotation keeps its place in the list; a new one goes at the end
      val position = if (replaced) declared.indexOfFirst { it.names.any { name -> SchemaMetadataAnnotations.sameName(name, added.name) } } else kept.size
      set(node, kept.toMutableList().apply { add(position.coerceAtMost(size), annotation.trim()) })
      return null
   }

   /**
    * Removes the annotation named [name] (with or without a leading `@`) from the ones declared
    * on [node], matching names as [SchemaMetadataAnnotations.sameName] does. An entry holding
    * several annotations keeps the others. Returns false when none was declared, leaving
    * [node] as it was.
    */
   fun remove(node: ObjectNode, name: String): Boolean {
      val (kept, removed) = declared(node).withoutAnnotationsNamed(name.removePrefix("@"))
      if (removed) set(node, kept)
      return removed
   }

   /**
    * One entry of the property, as written. [names] is empty for an entry that can't be read,
    * which is kept as it is.
    */
   private data class DeclaredEntry(val text: String, val names: List<String>, val written: List<String>)

   private fun declared(node: ObjectNode): List<DeclaredEntry> {
      val entries: List<JsonNode> = when (val value = node.get(key)) {
         null -> emptyList()
         is ArrayNode -> value.toList()
         else -> listOf(value)
      }
      return entries.map { entry ->
         val text = if (entry.isTextual) entry.asText() else entry.toString()
         when (val parsed = SchemaMetadataAnnotations.parse(text)) {
            is ParseResult.Parsed -> DeclaredEntry(text, parsed.annotations.map { it.name }, parsed.written)
            is ParseResult.Invalid -> DeclaredEntry(text, emptyList(), emptyList())
         }
      }
   }

   /**
    * The entries as text, less any annotation named [name], and whether one was taken out.
    * An entry holding several annotations keeps the others, as written.
    */
   private fun List<DeclaredEntry>.withoutAnnotationsNamed(name: String): Pair<List<String>, Boolean> {
      var removed = false
      val kept = flatMap { entry ->
         val matches = entry.names.map { SchemaMetadataAnnotations.sameName(it, name) }
         if (matches.none { it }) {
            listOf(entry.text)
         } else {
            removed = true
            val remaining = entry.written.filterIndexed { index, _ -> !matches[index] }
            if (remaining.isEmpty()) emptyList() else listOf(remaining.joinToString(" "))
         }
      }
      return kept to removed
   }
}
