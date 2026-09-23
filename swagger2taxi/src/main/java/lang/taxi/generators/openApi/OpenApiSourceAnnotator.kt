package lang.taxi.generators.openApi

import com.fasterxml.jackson.databind.node.ObjectNode
import lang.taxi.generators.LocatedSourceEdit
import lang.taxi.generators.SourceAnnotationResult
import lang.taxi.generators.SourceAnnotator
import lang.taxi.generators.SourceEdit
import lang.taxi.generators.openApi.v3.TaxiExtension
import lang.taxi.sources.SourceCode
import lang.taxi.sources.SourceCodeLanguages

/**
 * Writes taxi metadata into an OpenAPI spec: the counterpart of [lang.taxi.generators.openApi.v3.taxiExtension],
 * which the generator reads. A type becomes an `x-taxi-type: { name, create }` extension on
 * the schema object the member was generated from; a description becomes its `description`.
 *
 * Members are found by the line and column the generator recorded for them
 * ([lang.taxi.types.CompilationUnit.location]), which [OpenApiSourceDocument] maps back to
 * the element - all of them against the document as given, before it's rewritten.
 *
 * This iteration rewrites the spec as a tree: parse, set the properties, serialise. That
 * keeps the document valid and the edits exact, but re-formats it - comments go, quoting and
 * key order follow Jackson's. Editing the text in place, keeping the rest of the document
 * byte-for-byte, is the follow-up; callers should expect the whole document to change
 * until then.
 *
 * An element that is a `$ref` isn't annotated: OpenAPI ignores anything written next to a
 * `$ref`, so the extension would have no effect. The type is declared by the referenced
 * component, and that is where it has to be edited.
 */
class OpenApiSourceAnnotator : SourceAnnotator {
   override val language: String = SourceCodeLanguages.OAS

   override fun canApply(edit: SourceEdit): Boolean = when (edit) {
      is SourceEdit.SetType -> true
      is SourceEdit.SetDescription -> true
   }

   override fun apply(document: SourceCode, edits: List<LocatedSourceEdit>): SourceAnnotationResult {
      val spec = OpenApiSourceDocument.parse(document)
      val notApplied = mutableMapOf<LocatedSourceEdit, String>()
      // Resolve every location first: the tree isn't reshaped until it's serialised, but
      // keeping resolution and mutation apart makes that independence explicit.
      val resolved = edits.mapNotNull { located ->
         when (val target = spec.resolve(located, document)) {
            is Resolved.Element -> located to target.node
            is Resolved.Failed -> {
               notApplied[located] = target.reason
               null
            }
         }
      }
      resolved.forEach { (located, node) -> annotate(node, located.edit) }
      val rewritten = if (resolved.isEmpty()) document else document.copy(content = spec.write())
      return SourceAnnotationResult(rewritten, notApplied)
   }

   private fun annotate(node: ObjectNode, edit: SourceEdit) {
      when (edit) {
         is SourceEdit.SetType -> {
            // Replaced whole, rather than merged, so nothing from a previous extension (an
            // `inherits`, say) survives a change of type.
            val extension = node.putObject(TaxiExtension.extensionKey)
            extension.put("name", edit.type.fullyQualifiedName)
            extension.put("create", edit.create)
         }

         is SourceEdit.SetDescription -> node.put("description", edit.description)
      }
   }

   private sealed interface Resolved {
      data class Element(val node: ObjectNode) : Resolved
      data class Failed(val reason: String) : Resolved
   }

   private fun OpenApiSourceDocument.resolve(located: LocatedSourceEdit, document: SourceCode): Resolved {
      val location = located.at.location
      val where = "${document.sourceName} at line ${location.line}, column ${location.char}"
      val pointer = pointerAt(location)
         ?: return Resolved.Failed("No element starts at $where, so it can't be annotated. Was the document edited since it was generated from?")
      val node = nodeAt(pointer)
      if (node !is ObjectNode) {
         return Resolved.Failed("The element at $where ($pointer) isn't a schema object, so it can't be annotated")
      }
      val ref = node.get(REF)?.asText()
      if (ref != null) {
         return Resolved.Failed("The element at $where ($pointer) is a reference to $ref, whose type is declared by the referenced component. Edit the component instead")
      }
      return Resolved.Element(node)
   }

   companion object {
      private const val REF = "\$ref"
   }
}
