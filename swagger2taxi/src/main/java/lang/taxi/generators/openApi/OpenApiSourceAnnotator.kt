package lang.taxi.generators.openApi

import com.fasterxml.jackson.databind.node.ObjectNode
import lang.taxi.generators.JsonAnnotationsProperty
import lang.taxi.generators.LocatedSourceEdit
import lang.taxi.generators.SourceAnnotationResult
import lang.taxi.generators.SourceAnnotator
import lang.taxi.generators.SourceEdit
import lang.taxi.generators.openApi.v3.OpenApiPointers
import lang.taxi.generators.openApi.v3.TaxiAnnotationsExtension
import lang.taxi.generators.openApi.v3.TaxiExtension
import lang.taxi.sources.SourceCode
import lang.taxi.sources.SourceCodeLanguages

/**
 * Writes taxi metadata into an OpenAPI spec: the counterpart of [lang.taxi.generators.openApi.v3.taxiExtension],
 * which the generator reads. A type becomes an `x-taxi-type: { name, create }` extension on
 * the schema object the member was generated from; a description becomes its `description`;
 * annotations become an `x-taxi-annotations` list.
 *
 * Members are found by the line and column the generator recorded for them
 * ([lang.taxi.types.CompilationUnit.location]), which [OpenApiSourceDocument] maps back to
 * the element - all of them against the document as given, before it's rewritten.
 *
 * Annotations go on the element the member was generated from: a property, a component
 * schema, an operation. A parameter's and a request body's go on the parameter or request
 * body object, not on its schema ([OpenApiPointers.annotationsTarget]). Edits that add or
 * remove one annotation work on what the spec declares, so annotations the generator writes
 * itself (`@HttpOperation`, say) are neither visible to them nor removable.
 *
 * This iteration rewrites the spec as a tree: parse, set the properties, serialise. That
 * keeps the document valid and the edits exact, but re-formats it - comments go, quoting and
 * key order follow Jackson's. Editing the text in place, keeping the rest of the document
 * byte-for-byte, is the follow-up; callers should expect the whole document to change
 * until then.
 *
 * An element that is a `$ref` isn't annotated: OpenAPI ignores anything written next to a
 * `$ref`, so the extension would have no effect. The type is declared by the referenced
 * component, and that is where it has to be edited. The exception is annotations in an
 * OpenAPI 3.1 document, which keeps keys next to a `$ref`; in 3.0 the user is pointed at
 * writing the reference as an `allOf`, which can carry them. A parameter used by reference to
 * `components/parameters` isn't annotated either: the annotations would apply to every
 * operation using it.
 */
class OpenApiSourceAnnotator : SourceAnnotator {
   override val language: String = SourceCodeLanguages.OAS

   override fun canApply(edit: SourceEdit): Boolean = when (edit) {
      is SourceEdit.SetType -> true
      is SourceEdit.SetDescription -> true
      is SourceEdit.SetAnnotations -> true
      is SourceEdit.AddAnnotation -> true
      is SourceEdit.RemoveAnnotation -> true
   }

   override fun apply(document: SourceCode, edits: List<LocatedSourceEdit>): SourceAnnotationResult {
      val spec = OpenApiSourceDocument.parse(document)
      val notApplied = mutableMapOf<LocatedSourceEdit, String>()
      // Resolve every location first: the tree isn't reshaped until it's serialised, but
      // keeping resolution and mutation apart makes that independence explicit.
      val resolved = edits.mapNotNull { located ->
         when (val target = spec.resolve(located, document)) {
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
      val rewritten = if (changed) document.copy(content = spec.write()) else document
      return SourceAnnotationResult(rewritten, notApplied)
   }

   /** Applies [edit] to [node]; returns why it couldn't be, or null when it was */
   private fun annotate(node: ObjectNode, edit: SourceEdit, where: String): String? {
      when (edit) {
         is SourceEdit.SetType -> {
            // Replaced whole, rather than merged, so nothing from a previous extension (an
            // `inherits`, say) survives a change of type.
            val extension = node.putObject(TaxiExtension.extensionKey)
            extension.put("name", edit.type.fullyQualifiedName)
            extension.put("create", edit.create)
         }

         is SourceEdit.SetDescription -> node.put("description", edit.description)

         // Replaced whole, as the type is.
         is SourceEdit.SetAnnotations -> annotationsProperty.set(node, edit.annotations)

         is SourceEdit.AddAnnotation -> return annotationsProperty.add(node, edit.annotation)
         is SourceEdit.RemoveAnnotation -> return removeAnnotation(node, edit.name, where)
      }
      return null
   }

   private fun removeAnnotation(node: ObjectNode, name: String, where: String): String? {
      if (!annotationsProperty.remove(node, name)) {
         return "No annotation @${name.removePrefix("@")} is declared in ${TaxiAnnotationsExtension.extensionKey} at $where, so there's nothing to remove. " +
            "If the generated Taxi has it, it's written by the generator from the rest of the spec (as @taxi.http.HttpOperation is, from the operation's method and path), and can't be removed"
      }
      return null
   }

   private sealed interface Resolved {
      data class Element(val node: ObjectNode, val where: String) : Resolved
      data class Failed(val reason: String) : Resolved
   }

   private val SourceEdit.isAnnotationEdit: Boolean
      get() = this is SourceEdit.SetAnnotations || this is SourceEdit.AddAnnotation || this is SourceEdit.RemoveAnnotation

   private fun OpenApiSourceDocument.resolve(located: LocatedSourceEdit, document: SourceCode): Resolved {
      val location = located.at.location
      val where = "${document.sourceName} at line ${location.line}, column ${location.char}"
      val memberPointer = pointerAt(location)
         ?: return Resolved.Failed("No element starts at $where, so it can't be annotated. Was the document edited since it was generated from?")
      val pointer = if (located.edit.isAnnotationEdit) OpenApiPointers.annotationsTarget(memberPointer) else memberPointer
      if (located.edit.isAnnotationEdit && OpenApiPointers.isComponentParameter(pointer)) {
         return Resolved.Failed(
            "The parameter at $where is used by reference to $pointer, so it has no declaration of its own in the operation to annotate. " +
               "Annotating $pointer would annotate it in every operation that uses it: add ${TaxiAnnotationsExtension.extensionKey} there to do that, " +
               "or declare the parameter in the operation to annotate it there alone"
         )
      }
      val node = nodeAt(pointer)
      if (node !is ObjectNode) {
         return Resolved.Failed("The element at $where ($pointer) isn't a schema object, so it can't be annotated")
      }
      val ref = node.get(REF)?.asText()
      if (ref != null) {
         return when {
            !located.edit.isAnnotationEdit ->
               Resolved.Failed("The element at $where ($pointer) is a reference to $ref, whose type is declared by the referenced component. Edit the component instead")

            keepsKeysNextToRefs() -> Resolved.Element(node, "$where ($pointer)")

            else -> Resolved.Failed(
               "The element at $where ($pointer) is a reference to $ref, and OpenAPI 3.0 ignores annotations written next to a reference. " +
                  "To annotate it, write the reference as allOf: [{ \$ref: '$ref' }], then add the annotations next to the allOf"
            )
         }
      }
      return Resolved.Element(node, "$where ($pointer)")
   }

   /** OpenAPI 3.1 keeps keys written next to a `$ref`; earlier versions ignore them */
   private fun OpenApiSourceDocument.keepsKeysNextToRefs(): Boolean =
      root.get("openapi")?.asText()?.startsWith("3.1") == true

   companion object {
      private const val REF = "\$ref"
      private val annotationsProperty = JsonAnnotationsProperty(TaxiAnnotationsExtension.extensionKey)
   }
}
