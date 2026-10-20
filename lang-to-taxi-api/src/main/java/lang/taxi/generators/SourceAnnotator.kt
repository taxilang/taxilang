package lang.taxi.generators

import lang.taxi.sources.SourceCode
import lang.taxi.types.CompilationUnit
import lang.taxi.types.QualifiedName

/**
 * Writes taxi metadata into a source in another format - the counterpart of the reader each
 * generator has for that metadata. One implementation per format, living next to its reader,
 * so that one place owns the convention: `x-taxi-type` for OpenAPI, `taxi.dataType` for
 * Avro and Protobuf, `taxi:type` attributes for XSD (and, for a member's annotations,
 * `x-taxi-annotations` for OpenAPI and `taxi.annotations` for Avro).
 *
 * An annotator receives an intent ([SourceEdit]) and the member it applies to, as the
 * [CompilationUnit] the generator recorded for that member ([SourceMap.locations]), and
 * returns the rewritten document. Not every format can carry every intent - [canApply] says
 * so, and callers fall back to editing the generated Taxi.
 */
interface SourceAnnotator {
   /** The [lang.taxi.sources.SourceCodeLanguages] value this annotator writes */
   val language: String

   fun canApply(edit: SourceEdit): Boolean

   /**
    * Applies [edits] to [document] together, and returns the rewritten document.
    *
    * A batch, not one edit at a time: every location is resolved against the document as
    * given, before anything is rewritten, so edits can't invalidate each other's positions -
    * which they would if applied one by one to a document each rewrite reshapes. Edits that
    * can't be applied (nothing at the location, an element the format can't annotate) are
    * left out and reported in [SourceAnnotationResult.notApplied]; the rest are still applied.
    * Callers check [canApply] first; an edit the format can't express at all is an error here.
    */
   fun apply(document: SourceCode, edits: List<LocatedSourceEdit>): SourceAnnotationResult
}

/** An edit and the member it applies to, as the [CompilationUnit] the generator recorded for that member */
data class LocatedSourceEdit(val at: CompilationUnit, val edit: SourceEdit)

/**
 * What applying a batch of edits produced: the rewritten [document], and the edits that
 * couldn't be applied, each with the reason worded for the user.
 */
data class SourceAnnotationResult(
   val document: SourceCode,
   val notApplied: Map<LocatedSourceEdit, String>
)

/**
 * The intents a source can carry as taxi metadata. Deliberately smaller than Taxi's own edit
 * vocabulary: only what the metadata conventions of the source formats can express. Which
 * kind of member the intent applies to (a property, a parameter, a response) is in the
 * [MemberRef] the caller located, not here.
 */
sealed interface SourceEdit {
   /**
    * The member is of taxi type [type]. [create] declares the type in the generated taxi,
    * rather than importing an existing one.
    */
   data class SetType(val type: QualifiedName, val create: Boolean) : SourceEdit

   /** Documentation for the member */
   data class SetDescription(val description: String) : SourceEdit

   /**
    * The member's annotations, each written in Taxi annotation syntax (`"@Id"`,
    * `"@Cache(ttl = 30)"`). Replaces every annotation the source declared for the member
    * before, as [SetType] replaces the type; an empty list removes them all. Annotations the
    * generator adds by itself aren't affected. The source keeps them as written, and they're
    * read back with [SchemaMetadataAnnotations].
    */
   data class SetAnnotations(val annotations: List<String>) : SourceEdit

   /**
    * Adds one annotation, written in Taxi annotation syntax (`"@Id"`), to the annotations the
    * source declares for the member, keeping the others. If one with the same name is
    * already declared, it's replaced rather than added again. Names match as described for
    * [RemoveAnnotation].
    *
    * Unlike [SetAnnotations], the caller doesn't need to know what's declared already, so
    * annotations can be added one at a time to a member whose generated Taxi also carries
    * annotations the generator wrote itself.
    */
   data class AddAnnotation(val annotation: String) : SourceEdit

   /**
    * Removes the annotation named [name] from the annotations the source declares for the
    * member. Names match when they're equal, or when one is written without a namespace and
    * matches the last part of the other: `Id` removes `@com.acme.Id`, and `com.acme.Id`
    * removes `@Id`, but `com.other.Id` doesn't remove `@com.acme.Id`
    * ([SchemaMetadataAnnotations.sameName]).
    *
    * Only declared annotations can be removed. Annotations the generator writes itself (an
    * OpenAPI operation's `@HttpOperation`, say) come from the rest of the spec, so an edit
    * naming one is reported as not applied.
    */
   data class RemoveAnnotation(val name: String) : SourceEdit
}
