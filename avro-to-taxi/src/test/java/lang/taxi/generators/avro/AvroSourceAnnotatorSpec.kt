package lang.taxi.generators.avro

import com.fasterxml.jackson.core.json.JsonReadFeature
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.json.JsonMapper
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import lang.taxi.TaxiDocument
import lang.taxi.compiled
import lang.taxi.generators.GeneratedTaxiCode
import lang.taxi.generators.LocatedSourceEdit
import lang.taxi.generators.MemberRef
import lang.taxi.generators.SourceEdit
import lang.taxi.generators.avro.AvroTypeMapper.Companion.TAXI_ANNOTATIONS
import lang.taxi.sources.SourceCode
import lang.taxi.sources.SourceCodeLanguages
import lang.taxi.sources.SourceLocation
import lang.taxi.types.CompilationUnit
import lang.taxi.types.QualifiedName
import org.intellij.lang.annotations.Language

/** The element at [pointer] in the schema [avsc] */
private fun jsonAt(avsc: String, pointer: String): JsonNode =
   JsonMapper.builder().enable(JsonReadFeature.ALLOW_JAVA_COMMENTS).build().readTree(avsc).at(pointer)

/**
 * Round trips: generate to find where a field is, annotate the schema there, regenerate,
 * and check the edit reached the taxi. The generator is the oracle for what the annotator
 * writes.
 */
class AvroSourceAnnotatorSpec : DescribeSpec({
   val fileName = "film.avsc"
   val film = avroResource(fileName)
   val annotator = AvroSourceAnnotator()

   val filmModel = "com.example.media.Film"
   val title = MemberRef.FieldRef(filmModel, "title")

   /** Declares the types film.avsc imports, plus any [more] that an edit with `create = false` imports */
   fun existingTaxi(@Language("taxi") more: String = ""): String = """
      namespace com.example {
         model LeadActor { name : String age : Int }
         model Actor { name : String age : Int }
      }
      $more
   """.trimIndent()

   fun generate(avsc: String): GeneratedTaxiCode = TaxiGenerator().generate(avsc, fileName)

   fun locationOf(avsc: String, member: MemberRef): CompilationUnit =
      generate(avsc).sourceMap.locationOf(member) ?: error("$member has no location")

   fun document(avsc: String) = SourceCode(fileName, avsc, language = SourceCodeLanguages.AVRO)

   /** Applies [edit] to [member] in [avsc], returning the rewritten schema and the edits that weren't applied */
   fun annotate(avsc: String, member: MemberRef, edit: SourceEdit): Pair<String, Map<LocatedSourceEdit, String>> {
      val result = annotator.apply(document(avsc), listOf(LocatedSourceEdit(locationOf(avsc, member), edit)))
      return result.document.content to result.notApplied
   }

   /**
    * Annotates and regenerates, failing if the edit wasn't applied. [existingTaxi] declares
    * the types an edit with `create = false` imports.
    */
   fun annotateAndRegenerate(
      avsc: String,
      member: MemberRef,
      edit: SourceEdit,
      existingTaxi: String = existingTaxi()
   ): Triple<String, GeneratedTaxiCode, TaxiDocument> {
      val (annotated, notApplied) = annotate(avsc, member, edit)
      notApplied.shouldBeEmpty()
      val regenerated = generate(annotated)
      return Triple(annotated, regenerated, (regenerated.taxi + existingTaxi).compiled())
   }

   it("annotates avro schemas") {
      annotator.language.shouldBe(SourceCodeLanguages.AVRO)
      annotator.canApply(SourceEdit.SetType(QualifiedName.from("com.acme.Foo"), create = true)).shouldBe(true)
      annotator.canApply(SourceEdit.SetDescription("Foo")).shouldBe(true)
      annotator.canApply(SourceEdit.SetAnnotations(listOf("@Id"))).shouldBe(true)
      annotator.canApply(SourceEdit.AddAnnotation("@Id")).shouldBe(true)
      annotator.canApply(SourceEdit.RemoveAnnotation("Id")).shouldBe(true)
   }

   describe("setting a field's type") {
      it("writes taxi.dataType in its object form, and the generator creates the type when asked to") {
         val (annotated, regenerated, compiled) = annotateAndRegenerate(
            film,
            title,
            SourceEdit.SetType(QualifiedName.from("com.acme.FilmTitle"), create = true)
         )
         compiled.objectType(filmModel).field("title").type.qualifiedName.shouldBe("com.acme.FilmTitle")
         compiled.objectType("com.acme.FilmTitle").inheritsFrom.single().qualifiedName.shouldBe("lang.taxi.String")
         regenerated.concatenatedSource.shouldContain("type FilmTitle inherits String")
         annotated.shouldContain(""""taxi.dataType" : {""")
         annotated.shouldContain(""""create" : true""")
      }

      it("imports the type rather than creating it when create is false") {
         val (annotated, regenerated, compiled) = annotateAndRegenerate(
            film,
            title,
            SourceEdit.SetType(QualifiedName.from("com.acme.FilmTitle"), create = false),
            existingTaxi = existingTaxi("namespace com.acme { type FilmTitle inherits String }")
         )
         compiled.objectType(filmModel).field("title").type.qualifiedName.shouldBe("com.acme.FilmTitle")
         regenerated.concatenatedSource.shouldNotContain("FilmTitle inherits")
         annotated.shouldContain(""""create" : false""")
      }

      it("annotates a field of a record declared inline as another field's type") {
         val directorName = MemberRef.FieldRef("com.example.media.film.Director", "name")
         val (_, _, compiled) = annotateAndRegenerate(
            film,
            directorName,
            SourceEdit.SetType(QualifiedName.from("com.acme.PersonName"), create = true)
         )
         compiled.objectType("com.example.media.film.Director").field("name").type.qualifiedName
            .shouldBe("com.acme.PersonName")
         // The field is declared once, by the `Person` record, so every model generated from
         // that record - `producer` references it by name - picks the type up
         compiled.objectType("com.example.media.film.Producer").field("name").type.qualifiedName
            .shouldBe("com.acme.PersonName")
      }

      it("replaces an earlier taxi.dataType outright") {
         // `leadActor` declares `"taxi.dataType": "com.example.LeadActor"` in the string form
         val leadActor = MemberRef.FieldRef(filmModel, "leadActor")
         val (_, _, compiled) = annotateAndRegenerate(
            film,
            leadActor,
            SourceEdit.SetType(QualifiedName.from("com.acme.Star"), create = true)
         )
         compiled.objectType(filmModel).field("leadActor").type.qualifiedName.shouldBe("com.acme.Star")
         compiled.objectType("com.acme.Star").field("name").type.qualifiedName.shouldBe("com.acme.star.Name")

         val (first, _) = annotate(film, title, SourceEdit.SetType(QualifiedName.from("com.acme.First"), create = true))
         val (_, _, replaced) = annotateAndRegenerate(
            first,
            title,
            SourceEdit.SetType(QualifiedName.from("com.acme.Second"), create = false),
            existingTaxi = existingTaxi("namespace com.acme { type Second inherits String }")
         )
         replaced.objectType(filmModel).field("title").type.qualifiedName.shouldBe("com.acme.Second")
         replaced.containsType("com.acme.First").shouldBe(false)
      }
   }

   describe("setting a field's description") {
      it("writes the field's doc") {
         val (_, _, compiled) = annotateAndRegenerate(film, title, SourceEdit.SetDescription("The title, as released"))
         compiled.objectType(filmModel).field("title").typeDoc.shouldBe("The title, as released")
      }
   }

   describe("the annotated schema") {
      it("is rewritten whole, so comments are lost (a known limitation, until edits are made in place)") {
         film.shouldContain("//")
         val (annotated, _) = annotate(film, title, SourceEdit.SetDescription("x"))
         annotated.shouldNotContain("//")
      }
   }

   describe("several edits") {
      it("are applied together, each at its position in the document as given") {
         // Rewriting reshapes the document, so positions recorded before the first edit would be
         // wrong for the second if edits were applied one at a time.
         val edits = listOf(
            LocatedSourceEdit(locationOf(film, title), SourceEdit.SetType(QualifiedName.from("com.acme.FilmTitle"), create = true)),
            LocatedSourceEdit(
               locationOf(film, MemberRef.FieldRef("com.example.media.film.Director", "age")),
               SourceEdit.SetType(QualifiedName.from("com.acme.Age"), create = true)
            ),
            LocatedSourceEdit(locationOf(film, MemberRef.FieldRef(filmModel, "crew")), SourceEdit.SetDescription("Everyone behind the camera")),
         )
         val result = annotator.apply(document(film), edits)
         result.notApplied.shouldBeEmpty()

         val compiled = (generate(result.document.content).taxi + existingTaxi()).compiled()
         compiled.objectType(filmModel).field("title").type.qualifiedName.shouldBe("com.acme.FilmTitle")
         compiled.objectType("com.example.media.film.Director").field("age").type.qualifiedName.shouldBe("com.acme.Age")
         compiled.objectType(filmModel).field("crew").typeDoc.shouldBe("Everyone behind the camera")
      }
   }

   describe("edits that can't be applied") {
      it("reports a location where no element starts, and doesn't write") {
         val nowhere = LocatedSourceEdit(
            CompilationUnit(document(film), SourceLocation(line = 2, char = 2)),
            SourceEdit.SetDescription("x")
         )
         val result = annotator.apply(document(film), listOf(nowhere))
         result.document.content.shouldBe(film)
         result.notApplied.keys.single().shouldBe(nowhere)
         result.notApplied.values.single().shouldContain("line 2, column 2")
      }

      it("reports an element that isn't a field, record or enum") {
         val titleType = AvroSourceDocument.parse(film, fileName).compilationUnitAt("/fields/0/type")!!
         val result = annotator.apply(document(film), listOf(LocatedSourceEdit(titleType, SourceEdit.SetDescription("x"))))
         result.document.content.shouldBe(film)
         result.notApplied.values.single().shouldContain("isn't a field, record or enum")
      }

      it("reports setting the type of a record, which is set on the fields that use it") {
         val (annotated, notApplied) = annotate(
            film,
            MemberRef.TypeRef(filmModel),
            SourceEdit.SetType(QualifiedName.from("com.acme.Film"), create = true)
         )
         annotated.shouldBe(film)
         notApplied.values.single().shouldContain("the declaration of the record Film")
         notApplied.values.single().shouldContain("set the type on the field instead")
      }

      it("still applies the rest of the batch") {
         val nowhere = LocatedSourceEdit(
            CompilationUnit(document(film), SourceLocation(line = 2, char = 2)),
            SourceEdit.SetDescription("x")
         )
         val describeTitle = LocatedSourceEdit(locationOf(film, title), SourceEdit.SetDescription("The title"))
         val result = annotator.apply(document(film), listOf(nowhere, describeTitle))
         result.notApplied.keys.single().shouldBe(nowhere)
         val compiled = (generate(result.document.content).taxi + existingTaxi()).compiled()
         compiled.objectType(filmModel).field("title").typeDoc.shouldBe("The title")
      }
   }

   describe("setting a model's description") {
      it("writes the record's doc") {
         val (_, _, compiled) = annotateAndRegenerate(film, MemberRef.TypeRef(filmModel), SourceEdit.SetDescription("A film, as released"))
         compiled.objectType(filmModel).typeDoc.shouldBe("A film, as released")
      }
   }

   describe("setting annotations") {
      val avroField = AvroFieldAnnotation.NAME
      val avroMessage = AvroMessageAnnotation.NAME

      fun TaxiDocument.fieldAnnotations(model: String, field: String) = objectType(model).field(field).annotations.map { it.qualifiedName }
      fun TaxiDocument.modelAnnotations(model: String) = objectType(model).annotations.map { it.qualifiedName }

      it("writes taxi.annotations on a field, which the generator reads back") {
         val (annotated, regenerated, compiled) = annotateAndRegenerate(film, title, SourceEdit.SetAnnotations(listOf("@Id", "@Cache(ttl = 30)")))
         annotated.shouldContain(""""taxi.annotations" : [ "@Id", "@Cache(ttl = 30)" ]""")
         compiled.fieldAnnotations(filmModel, "title").shouldContainExactly(avroField, "Id", "Cache")
         compiled.objectType(filmModel).field("title").annotations.last().parameters.shouldBe(mapOf("ttl" to 30))
         regenerated.concatenatedSource.shouldContain(Regex("""@lang\.taxi\.formats\.AvroField\(ordinal = 0\)\s+@Id\s+@Cache\(ttl = 30\)\s+title :"""))
      }

      it("writes taxi.annotations on a record, for the model") {
         val (annotated, regenerated, compiled) = annotateAndRegenerate(film, MemberRef.TypeRef(filmModel), SourceEdit.SetAnnotations(listOf("@Entity")))
         jsonAt(annotated, "").get(TAXI_ANNOTATIONS).map { it.asText() }.shouldContainExactly("@Entity")
         compiled.modelAnnotations(filmModel).shouldContainExactly(avroMessage, "Entity")
         regenerated.concatenatedSource.shouldContain(Regex("""@lang\.taxi\.formats\.AvroMessage\s+@Entity\s+closed model Film"""))
      }

      it("writes a model's annotations on the record it was generated from, for every model generated from it") {
         // `Producer` is generated from `Person`, which `producer` references by name and
         // `director` declares
         val (annotated, _, compiled) = annotateAndRegenerate(
            film,
            MemberRef.TypeRef("com.example.media.film.Producer"),
            SourceEdit.SetAnnotations(listOf("@Audited"))
         )
         jsonAt(annotated, "/fields/1/type").get(TAXI_ANNOTATIONS).map { it.asText() }.shouldContainExactly("@Audited")
         jsonAt(annotated, "/fields/2").has(TAXI_ANNOTATIONS).shouldBe(false)
         compiled.modelAnnotations("com.example.media.film.Producer").shouldContainExactly(avroMessage, "Audited")
         compiled.modelAnnotations("com.example.media.film.Director").shouldContainExactly(avroMessage, "Audited")
         compiled.modelAnnotations("com.example.StageHand").shouldContainExactly(avroMessage, "Audited")
      }

      it("writes a field's annotations on the field when its type is a record referenced by name") {
         val (annotated, _, compiled) = annotateAndRegenerate(
            film,
            MemberRef.FieldRef(filmModel, "producer"),
            SourceEdit.SetAnnotations(listOf("@Credited"))
         )
         jsonAt(annotated, "/fields/2").get(TAXI_ANNOTATIONS).map { it.asText() }.shouldContainExactly("@Credited")
         jsonAt(annotated, "/fields/1/type").has(TAXI_ANNOTATIONS).shouldBe(false)
         compiled.fieldAnnotations(filmModel, "producer").shouldContainExactly(avroField, "Credited")
         compiled.modelAnnotations("com.example.media.film.Producer").shouldContainExactly(avroMessage)
      }

      it("writes a field's annotations on the field, not in its union") {
         val crew = MemberRef.FieldRef(filmModel, "crew")
         val (annotated, _, compiled) = annotateAndRegenerate(film, crew, SourceEdit.SetAnnotations(listOf("@Sensitive")))
         jsonAt(annotated, "/fields/5").get(TAXI_ANNOTATIONS).map { it.asText() }.shouldContainExactly("@Sensitive")
         compiled.fieldAnnotations(filmModel, "crew").shouldContainExactly(avroField, "Sensitive")
         compiled.objectType(filmModel).field("crew").nullable.shouldBe(true)
      }

      it("writes taxi.annotations on an enum") {
         val addressBook = avroResource("addressBook.avsc")
         val phoneType = "simple.addressbook.people.phones.Type"
         val (annotated, notApplied) = annotate(addressBook, MemberRef.TypeRef(phoneType), SourceEdit.SetAnnotations(listOf("@Sensitive")))
         notApplied.shouldBeEmpty()
         generate(annotated).taxi.compiled().enumType(phoneType).annotations.map { it.qualifiedName }.shouldContainExactly("Sensitive")
      }

      it("replaces the earlier annotations outright, and an empty list removes them") {
         val (first, _) = annotate(film, title, SourceEdit.SetAnnotations(listOf("@First", "@Second")))
         val (second, _, replaced) = annotateAndRegenerate(first, title, SourceEdit.SetAnnotations(listOf("@Third")))
         replaced.fieldAnnotations(filmModel, "title").shouldContainExactly(avroField, "Third")

         val (removed, _, compiled) = annotateAndRegenerate(second, title, SourceEdit.SetAnnotations(emptyList()))
         compiled.fieldAnnotations(filmModel, "title").shouldContainExactly(avroField)
         removed.shouldNotContain(TAXI_ANNOTATIONS)
      }
   }

   describe("adding and removing annotations") {
      val avroField = AvroFieldAnnotation.NAME
      val avroMessage = AvroMessageAnnotation.NAME

      /** Applies [edits] together, each at the location of its member, failing if any wasn't applied */
      fun applyAll(avsc: String, vararg edits: Pair<MemberRef, SourceEdit>): String {
         val result = annotator.apply(document(avsc), edits.map { (member, edit) -> LocatedSourceEdit(locationOf(avsc, member), edit) })
         result.notApplied.shouldBeEmpty()
         return result.document.content
      }

      fun compile(avsc: String): TaxiDocument = (generate(avsc).taxi + existingTaxi()).compiled()
      fun TaxiDocument.titleAnnotations() = objectType(filmModel).field("title").annotations.map { it.qualifiedName }

      it("adds annotations one at a time, to fields and models") {
         val annotated = applyAll(
            film,
            title to SourceEdit.AddAnnotation("@Id"),
            title to SourceEdit.AddAnnotation("@Cache(ttl = 30)"),
            MemberRef.TypeRef(filmModel) to SourceEdit.AddAnnotation("@Entity"),
         )
         val compiled = compile(annotated)
         compiled.titleAnnotations().shouldContainExactly(avroField, "Id", "Cache")
         compiled.objectType(filmModel).annotations.map { it.qualifiedName }.shouldContainExactly(avroMessage, "Entity")
      }

      it("replaces an annotation that's already declared, in place") {
         val first = applyAll(film, title to SourceEdit.SetAnnotations(listOf("@Cache(ttl = 5)", "@Id")))
         val annotated = applyAll(first, title to SourceEdit.AddAnnotation("@Cache(ttl = 30)"))
         val field = compile(annotated).objectType(filmModel).field("title")
         field.annotations.map { it.qualifiedName }.shouldContainExactly(avroField, "Cache", "Id")
         field.annotations[1].parameters.shouldBe(mapOf("ttl" to 30))
      }

      it("reports adding something that isn't a single annotation") {
         val (_, notApplied) = annotate(film, title, SourceEdit.AddAnnotation("Id"))
         notApplied.values.single().shouldContain("isn't a valid annotation")
         val (_, twoAtOnce) = annotate(film, title, SourceEdit.AddAnnotation("@Id @Cache"))
         twoAtOnce.values.single().shouldContain("should be a single annotation")
      }

      it("removes annotations one at a time, by name") {
         val declared = applyAll(
            film,
            title to SourceEdit.SetAnnotations(listOf("@com.acme.Id @Cache(ttl = 30)", "@Indexed")),
            MemberRef.TypeRef(filmModel) to SourceEdit.SetAnnotations(listOf("@Entity")),
         )
         val removed = applyAll(
            declared,
            // A name without a namespace matches the qualified one declared
            title to SourceEdit.RemoveAnnotation("Id"),
            title to SourceEdit.RemoveAnnotation("@Indexed"),
            MemberRef.TypeRef(filmModel) to SourceEdit.RemoveAnnotation("Entity"),
         )
         val compiled = compile(removed)
         // Taken out of an entry that held two, keeping the other
         compiled.titleAnnotations().shouldContainExactly(avroField, "Cache")
         compiled.objectType(filmModel).annotations.map { it.qualifiedName }.shouldContainExactly(avroMessage)
         // The record's last one went, and the key with it
         jsonAt(removed, "").has(TAXI_ANNOTATIONS).shouldBe(false)
      }

      it("reports removing an annotation that isn't declared, including one the generator writes") {
         val (annotated, notApplied) = annotate(film, title, SourceEdit.RemoveAnnotation(AvroFieldAnnotation.NAME))
         annotated.shouldBe(film)
         notApplied.values.single().shouldContain("No annotation @lang.taxi.formats.AvroField is declared in taxi.annotations")
         notApplied.values.single().shouldContain("written by the generator from the rest of the schema")

         val declared = applyAll(film, title to SourceEdit.AddAnnotation("@com.acme.Id"))
         val (_, otherNamespace) = annotate(declared, title, SourceEdit.RemoveAnnotation("com.other.Id"))
         otherNamespace.values.single().shouldContain("No annotation @com.other.Id is declared")
      }

      it("mix with setting the type and description in one batch") {
         val annotated = applyAll(
            film,
            title to SourceEdit.AddAnnotation("@Id"),
            title to SourceEdit.SetType(QualifiedName.from("com.acme.FilmTitle"), create = true),
            title to SourceEdit.AddAnnotation("@Cache"),
            title to SourceEdit.RemoveAnnotation("Id"),
            title to SourceEdit.AddAnnotation("@Indexed"),
            title to SourceEdit.SetDescription("The title, as released"),
            MemberRef.TypeRef(filmModel) to SourceEdit.SetDescription("A film"),
            MemberRef.TypeRef(filmModel) to SourceEdit.AddAnnotation("@Entity"),
         )
         val compiled = compile(annotated)
         val field = compiled.objectType(filmModel).field("title")
         field.type.qualifiedName.shouldBe("com.acme.FilmTitle")
         field.typeDoc.shouldBe("The title, as released")
         field.annotations.map { it.qualifiedName }.shouldContainExactly(avroField, "Cache", "Indexed")
         compiled.objectType(filmModel).typeDoc.shouldBe("A film")
         compiled.objectType(filmModel).annotations.map { it.qualifiedName }.shouldContainExactly(avroMessage, "Entity")
      }

      it("applies the edits it can in a batch, and reports the rest") {
         val removeMissing = LocatedSourceEdit(locationOf(film, title), SourceEdit.RemoveAnnotation("Missing"))
         val result = annotator.apply(
            document(film),
            listOf(LocatedSourceEdit(locationOf(film, title), SourceEdit.AddAnnotation("@Id")), removeMissing)
         )
         result.notApplied.keys.single().shouldBe(removeMissing)
         compile(result.document.content).titleAnnotations().shouldContainExactly(avroField, "Id")
      }
   }
})
