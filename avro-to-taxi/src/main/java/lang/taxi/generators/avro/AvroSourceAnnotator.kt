package lang.taxi.generators.avro

import com.fasterxml.jackson.databind.node.ObjectNode
import lang.taxi.generators.JsonSourceDocument
import lang.taxi.generators.LocatedSourceEdit
import lang.taxi.generators.SourceAnnotationResult
import lang.taxi.generators.SourceAnnotator
import lang.taxi.generators.SourceEdit
import lang.taxi.generators.avro.AvroTypeMapper.Companion.TAXI_TYPENAME
import lang.taxi.sources.SourceCode
import lang.taxi.sources.SourceCodeLanguages

/**
 * Writes taxi metadata into an Avro schema: the counterpart of [getTaxiMetadata], which the
 * generator reads. A type becomes a `"taxi.dataType": { "name", "create" }` property on the
 * field object the member was generated from; a description becomes the field's `doc`.
 *
 * The object form is always written, even where the string form would do, so `create` is
 * explicit rather than inferred from where the annotation sits. Annotations are written on
 * the field, never on its type schema: the field is where the reader understands `create`,
 * and every field can be annotated - a field whose type is a named reference (`"type":
 * "Person"`) is annotated like any other.
 *
 * Members are found by the line and column the generator recorded for them
 * ([lang.taxi.types.CompilationUnit.location]), which [JsonSourceDocument] maps back to the
 * element - all of them against the document as given, before it's rewritten.
 *
 * This iteration rewrites the schema as a tree: parse, set the properties, serialise. That
 * keeps the document valid and the edits exact, but re-formats it - comments go, and
 * layout follows Jackson's. Editing the text in place, keeping the rest of the document
 * byte-for-byte, is the follow-up, here and for OpenAPI; callers should expect the whole
 * document to change until then.
 */
class AvroSourceAnnotator : SourceAnnotator {
   override val language: String = SourceCodeLanguages.AVRO

   override fun canApply(edit: SourceEdit): Boolean = when (edit) {
      is SourceEdit.SetType -> true
      // The generator reads a field's `doc` as its typeDoc
      is SourceEdit.SetDescription -> true
      // Avro schemas can't declare annotations yet
      is SourceEdit.SetAnnotations, is SourceEdit.AddAnnotation, is SourceEdit.RemoveAnnotation -> false
   }

   override fun apply(document: SourceCode, edits: List<LocatedSourceEdit>): SourceAnnotationResult {
      val schema = AvroSourceDocument.parse(document)
      val notApplied = mutableMapOf<LocatedSourceEdit, String>()
      // Resolve every location first: the tree isn't reshaped until it's serialised, but
      // keeping resolution and mutation apart makes that independence explicit.
      val resolved = edits.mapNotNull { located ->
         when (val target = schema.resolve(located, document)) {
            is Resolved.Field -> located to target.node
            is Resolved.Failed -> {
               notApplied[located] = target.reason
               null
            }
         }
      }
      resolved.forEach { (located, node) -> annotate(node, located.edit) }
      val rewritten = if (resolved.isEmpty()) document else document.copy(content = schema.write())
      return SourceAnnotationResult(rewritten, notApplied)
   }

   private fun annotate(field: ObjectNode, edit: SourceEdit) {
      when (edit) {
         is SourceEdit.SetType -> {
            // Replaced whole, rather than merged, so nothing from a previous declaration - in
            // either form - survives a change of type.
            val declaration = field.putObject(TAXI_TYPENAME)
            declaration.put("name", edit.type.fullyQualifiedName)
            declaration.put("create", edit.create)
         }

         is SourceEdit.SetDescription -> field.put(DOC, edit.description)
         is SourceEdit.SetAnnotations, is SourceEdit.AddAnnotation, is SourceEdit.RemoveAnnotation ->
            error("Avro schemas can't declare annotations yet - check canApply before applying an edit")
      }
   }

   private sealed interface Resolved {
      data class Field(val node: ObjectNode) : Resolved
      data class Failed(val reason: String) : Resolved
   }

   private fun JsonSourceDocument.resolve(located: LocatedSourceEdit, document: SourceCode): Resolved {
      val location = located.at.location
      val where = "${document.sourceName} at line ${location.line}, column ${location.char}"
      val pointer = pointerAt(location)
         ?: return Resolved.Failed("No element starts at $where, so it can't be annotated. Was the document edited since it was generated from?")
      val node = nodeAt(pointer)
      if (node !is ObjectNode || !AvroPointers.isField(pointer)) {
         return Resolved.Failed("The element at $where (${pointer.ifEmpty { "the schema's root" }}) isn't a field of a record, so it can't be annotated. Only fields carry taxi types")
      }
      return Resolved.Field(node)
   }

   companion object {
      private const val DOC = "doc"
   }
}
