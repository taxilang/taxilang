package lang.taxi.lsp.completion

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import lang.taxi.lsp.document
import lang.taxi.lsp.documentServiceFor
import org.eclipse.lsp4j.CompletionContext
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.CompletionParams
import org.eclipse.lsp4j.CompletionTriggerKind
import org.eclipse.lsp4j.DidChangeTextDocumentParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.TextDocumentContentChangeEvent
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier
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

   describe("call completion straight after an edit") {
      // Edits are compiled in the background after a short delay. Editors ask for completions the
      // moment a key is pressed, so completion must use the text as it is now, not as it was before
      // the keystroke.
      it("offers the service's write operations right after `::` is typed") {
         val schema = """
            namespace com.acme
            type DebtorCode inherits String
            type InvoiceNumber inherits String
            model Invoice {
               invoiceNumber : InvoiceNumber
            }
            service InvoiceService {
               operation getInvoices(DebtorCode) : Invoice[]
            }
            service ParquetReportsBucket {
               operation readInvoiceReports() : Invoice[]
               write operation writeInvoiceReport(Invoice[]) : Invoice[]
            }
         """.trimIndent()
         val query = """
            given { debtorCode : DebtorCode = 'D001922' }
            find { Invoice[] } as {
               invoiceNumber : InvoiceNumber
            }[]
            call ParquetReportsBucket
         """.trimIndent()
         val dir = Files.createTempDirectory("query-edit").toFile()
         dir.deleteOnExit()
         File(dir, "schema.taxi").writeText(schema)
         File(dir, "query.taxi").writeText(query)
         val (service, root) = documentServiceFor(dir.toURI().toURL())
         service.forceCompilationNow()
         val uri = root.resolve("query.taxi").toUri().toString()

         listOf("::", "::wri").forEachIndexed { index, typed ->
            val text = query + typed
            // Deliberately no forced compilation between the edit and the completion request.
            service.didChange(
               DidChangeTextDocumentParams(
                  VersionedTextDocumentIdentifier(uri, index + 1),
                  listOf(TextDocumentContentChangeEvent(text))
               )
            )
            val lines = text.lines()
            val params = CompletionParams(root.document("query.taxi"), Position(lines.size - 1, lines.last().length))
            if (typed == "::") {
               // As sent by an editor when the user types the second `:`
               params.context = CompletionContext(CompletionTriggerKind.TriggerCharacter, ":")
            }
            val items = service.completion(params).get().left
            items.map { it.label }.shouldContainExactly("writeInvoiceReport")
         }
      }
   }

   describe("`:` trigger character") {
      it("does not pop up completions for a single `:`") {
         val dir = Files.createTempDirectory("query-colon").toFile()
         dir.deleteOnExit()
         val text = "type Name inherits String\nmodel Person {\n   name :\n}"
         File(dir, "source.taxi").writeText(text)
         val (service, root) = documentServiceFor(dir.toURI().toURL())
         service.forceCompilationNow()
         val position = Position(2, "   name :".length)

         val triggered = CompletionParams(root.document("source.taxi"), position).apply {
            context = CompletionContext(CompletionTriggerKind.TriggerCharacter, ":")
         }
         service.completion(triggered).get().left.shouldBeEmpty()

         // Asking explicitly (eg., ctrl+space) still offers the types
         val invoked = CompletionParams(root.document("source.taxi"), position).apply {
            context = CompletionContext(CompletionTriggerKind.Invoked)
         }
         service.completion(invoked).get().left.map { it.label } shouldContain "Name"
      }
   }

   describe("call member signature + documentation (ticket 3)") {
      it("labels members by name and carries the signature + typedoc") {
         val items = complete(
            """
            model Film { title : String }
            service FilmService {
               [[ Saves the films for a studio ]]
               write operation saveFilms(studio: String) : Film[]
            }
            find { Film } call FilmService::<caret>
            """.trimIndent()
         )
         val saveFilms = items.first { it.label == "saveFilms" }
         saveFilms.detail shouldBe "saveFilms(studio: String): Film[]"
         saveFilms.docText()!! shouldContain "saveFilms(studio: String): Film[]"
         saveFilms.docText()!! shouldContain "Saves the films for a studio"
      }
   }
})
