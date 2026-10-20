package lang.taxi.generators.avro

import com.fasterxml.jackson.databind.node.ObjectNode
import lang.taxi.generators.JsonAnnotationsProperty
import lang.taxi.generators.JsonSourceDocument
import lang.taxi.generators.LocatedSourceEdit
import lang.taxi.generators.SourceAnnotationResult
import lang.taxi.generators.SourceAnnotator
import lang.taxi.generators.SourceEdit
import lang.taxi.generators.avro.AvroTypeMapper.Companion.TAXI_ANNOTATIONS
import lang.taxi.generators.avro.AvroTypeMapper.Companion.TAXI_TYPENAME
import lang.taxi.sources.SourceCode
import lang.taxi.sources.SourceCodeLanguages

/**
 * Writes taxi metadata into an Avro schema: the counterpart of [getTaxiMetadata], which the
 * generator reads. A type becomes a `"taxi.dataType": { "name", "create" }` property on the
 * field object the member was generated from; a description becomes its `doc`; annotations
 * become a `"taxi.annotations"` list.
 *
 * The object form of `taxi.dataType` is always written, even where the string form would
 * do, so `create` is explicit rather than inferred from where the annotation sits. Types are
 * written on the field, never on its type schema: the field is where the reader understands
 * `create`, and every field can be annotated - a field whose type is a named reference
 * (`"type": "Person"`) is annotated like any other.
 *
 * Annotations and descriptions can also be written on a model or enum, which is located at
 * the record or enum schema it was generated from. A record is declared once and can be
 * referenced by name from other fields, each of which may generate a model of its own: an
 * edit to any of those models goes to the one declaration, so it applies to all of them.
 * A record's or enum's type is set where it's used, on the field, so [SourceEdit.SetType]
 * isn't applied to one. Edits that add or remove one annotation work on what the schema
 * declares, so the generator's own `@AvroField` and `@AvroMessage` are neither visible to
 * them nor removable.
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
      // The generator reads a field's, record's or enum's `doc` as its typeDoc
      is SourceEdit.SetDescription -> true
      is SourceEdit.SetAnnotations -> true
      is SourceEdit.AddAnnotation -> true
      is SourceEdit.RemoveAnnotation -> true
   }

   override fun apply(document: SourceCode, edits: List<LocatedSourceEdit>): SourceAnnotationResult {
      val schema = AvroSourceDocument.parse(document)
      val notApplied = mutableMapOf<LocatedSourceEdit, String>()
      // Resolve every location first: the tree isn't reshaped until it's serialised, but
      // keeping resolution and mutation apart makes that independence explicit.
      val resolved = edits.mapNotNull { located ->
         when (val target = schema.resolve(located, document)) {
            is Resolved.Element -> Triple(located, target.node, target.where)
            is Resolved.Failed -> {
               notApplied[located] = target.reason
               null
            }
         }
      }
      // Edits are applied in the order given, so several on one member build on each other.
      // Adding or removing an annotation can still fail here, as it depends on what's declared.
      var changed = false
      resolved.forEach { (located, node, where) ->
         val failure = annotate(node, located.edit, where)
         if (failure != null) {
            notApplied[located] = failure
         } else {
            changed = true
         }
      }
      val rewritten = if (changed) document.copy(content = schema.write()) else document
      return SourceAnnotationResult(rewritten, notApplied)
   }

   /** Applies [edit] to [node]; returns why it couldn't be, or null when it was */
   private fun annotate(node: ObjectNode, edit: SourceEdit, where: String): String? {
      when (edit) {
         is SourceEdit.SetType -> {
            // Replaced whole, rather than merged, so nothing from a previous declaration - in
            // either form - survives a change of type.
            val declaration = node.putObject(TAXI_TYPENAME)
            declaration.put("name", edit.type.fullyQualifiedName)
            declaration.put("create", edit.create)
         }

         is SourceEdit.SetDescription -> node.put(DOC, edit.description)

         // Replaced whole, as the type is.
         is SourceEdit.SetAnnotations -> annotationsProperty.set(node, edit.annotations)

         is SourceEdit.AddAnnotation -> return annotationsProperty.add(node, edit.annotation)
         is SourceEdit.RemoveAnnotation -> {
            if (!annotationsProperty.remove(node, edit.name)) {
               return "No annotation @${edit.name.removePrefix("@")} is declared in $TAXI_ANNOTATIONS at $where, so there's nothing to remove. " +
                  "If the generated Taxi has it, it's written by the generator from the rest of the schema (as @lang.taxi.formats.AvroField is, from the field's position), and can't be removed"
            }
         }
      }
      return null
   }

   private sealed interface Resolved {
      data class Element(val node: ObjectNode, val where: String) : Resolved
      data class Failed(val reason: String) : Resolved
   }

   private fun JsonSourceDocument.resolve(located: LocatedSourceEdit, document: SourceCode): Resolved {
      val location = located.at.location
      val where = "${document.sourceName} at line ${location.line}, column ${location.char}"
      val pointer = pointerAt(location)
         ?: return Resolved.Failed("No element starts at $where, so it can't be annotated. Was the document edited since it was generated from?")
      val node = nodeAt(pointer)
      val describedAs = pointer.ifEmpty { "the schema's root" }
      if (node !is ObjectNode) {
         return Resolved.Failed("The element at $where ($describedAs) isn't a field, record or enum, so it can't be annotated")
      }
      if (AvroPointers.isField(pointer)) {
         return Resolved.Element(node, "$where ($describedAs)")
      }
      val namedType = node.get(TYPE)?.asText()
      if (namedType != RECORD && namedType != ENUM) {
         return Resolved.Failed("The element at $where ($describedAs) isn't a field, record or enum, so it can't be annotated")
      }
      if (located.edit is SourceEdit.SetType) {
         return Resolved.Failed(
            "The element at $where ($describedAs) is the declaration of the $namedType ${node.get(NAME)?.asText()}. " +
               "Taxi types are written on the fields that use it, where create can be declared, so set the type on the field instead"
         )
      }
      return Resolved.Element(node, "$where ($describedAs)")
   }

   companion object {
      private const val DOC = "doc"
      private const val TYPE = "type"
      private const val NAME = "name"
      private const val RECORD = "record"
      private const val ENUM = "enum"
      private val annotationsProperty = JsonAnnotationsProperty(TAXI_ANNOTATIONS)
   }
}
