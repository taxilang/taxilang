package lang.taxi.generators.avro

import io.kotest.core.spec.style.DescribeSpec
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
import lang.taxi.sources.SourceCode
import lang.taxi.sources.SourceCodeLanguages
import lang.taxi.sources.SourceLocation
import lang.taxi.types.CompilationUnit
import lang.taxi.types.QualifiedName
import org.intellij.lang.annotations.Language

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

      it("reports an element that isn't a field") {
         val record = LocatedSourceEdit(
            CompilationUnit(document(film), SourceLocation(line = 1, char = 1)),
            SourceEdit.SetType(QualifiedName.from("com.acme.Film"), create = true)
         )
         val result = annotator.apply(document(film), listOf(record))
         result.document.content.shouldBe(film)
         result.notApplied.values.single().shouldContain("isn't a field of a record")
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
})
