package lang.taxi.lsp.completion

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import lang.taxi.lsp.document
import lang.taxi.lsp.documentServiceFor
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.CompletionParams
import org.eclipse.lsp4j.Position
import java.io.File
import java.nio.file.Files

/**
 * Assertions on completion-item *detail* and *documentation* - the parts the label-only golden corpus
 * (CompletionGoldenSpec) cannot check. Covers the tech-debt tickets that are about item content:
 *
 *  - Ticket 2: annotation field-name items carry the field's typedoc as documentation.
 *  - Ticket 3: `call Svc::` member items carry a signature detail + the operation's typedoc.
 */
class QueryCompletionDetailSpec : DescribeSpec({

   fun complete(source: String): List<CompletionItem> {
      val idx = source.indexOf("<caret>")
      require(idx >= 0) { "source needs a <caret>" }
      val before = source.substring(0, idx)
      val line = before.count { it == '\n' }
      val lastNl = before.lastIndexOf('\n')
      val ch = if (lastNl < 0) before.length else before.length - lastNl - 1
      val text = before + source.substring(idx + "<caret>".length)

      val dir = Files.createTempDirectory("query-detail").toFile()
      dir.deleteOnExit()
      File(dir, "source.taxi").writeText(text)
      val (service, root) = documentServiceFor(dir.toURI().toURL())
      service.forceCompilationNow()
      return service.completion(CompletionParams(root.document("source.taxi"), Position(line, ch))).get().left
   }

   fun CompletionItem.docText(): String? =
      documentation?.let { if (it.isRight) it.right.value else it.left }

   describe("annotation field-name documentation (ticket 2)") {
      it("sets documentation from the field's typedoc") {
         val items = complete(
            """
            annotation Foo {
               [[ The country of residence ]]
               country : String
               [[ Year moved in ]]
               since : Int
            }
            @Foo(<caret>)
            model Person {}
            """.trimIndent()
         )
         val country = items.first { it.label == "country = " }
         country.docText() shouldBe "The country of residence"
         val since = items.first { it.label == "since = " }
         since.docText() shouldBe "Year moved in"
      }
   }

   describe("call member signature + documentation (ticket 3)") {
      it("labels members by name and carries the signature + typedoc") {
         val items = complete(
            """
            model Film { title : String }
            service FilmService {
               [[ Returns the films for a studio ]]
               operation getFilms(studio: String) : Film[]
            }
            find { Film } call FilmService::<caret>
            """.trimIndent()
         )
         val getFilms = items.first { it.label == "getFilms" }
         getFilms.detail shouldBe "getFilms(studio: String): Film[]"
         getFilms.docText()!! shouldContain "getFilms(studio: String): Film[]"
         getFilms.docText()!! shouldContain "Returns the films for a studio"
      }
   }

   describe("relationships in a concept body") {
      it("offers every relationship, with the ones the concept takes part in first") {
         val items = complete(
            """
            type Isin inherits String
            concept Issuer {}
            concept Security { Isin }
            relationship aboutSomethingElse
            relationship isIssuedBy
            relationship hasHolder: Security -> Issuer
            concept Bond inherits Security {
               isIssuedBy
               <caret>
            }
            """.trimIndent()
         )
         val relationships = items.filter { it.label in setOf("aboutSomethingElse", "isIssuedBy", "hasHolder") }
            .sortedBy { it.sortText }
            .map { it.label }
         relationships.take(2).toSet() shouldBe setOf("isIssuedBy", "hasHolder")
         relationships.last() shouldBe "aboutSomethingElse"
      }
   }
})
