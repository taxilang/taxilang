package lang.taxi.lsp.hover

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import lang.taxi.lsp.document
import lang.taxi.lsp.documentServiceFor
import org.eclipse.lsp4j.HoverParams
import org.eclipse.lsp4j.Position
import java.io.File
import java.nio.file.Files

class HoverServiceSpec : DescribeSpec({

   val schema = """
      namespace com.acme

      type DebtorCode inherits String
      type InvoiceNumber inherits String
      model Invoice {
         invoiceNumber : InvoiceNumber
      }

      [[ Stores invoice reports as parquet files ]]
      service ParquetReportsBucket {
         operation readInvoiceReports() : Invoice[]

         [[ Writes the invoice report to the bucket ]]
         write operation writeInvoiceReport(reports: Invoice[]) : Invoice[]
      }
   """.trimIndent()

   val query = """
      import com.acme.ParquetReportsBucket
      import com.acme.Invoice
      import com.acme.DebtorCode
      import com.acme.InvoiceNumber

      given { debtorCode : DebtorCode = 'D001922' }
      find { Invoice[] } as {
         invoiceNumber : InvoiceNumber
      }[]
      call ParquetReportsBucket::writeInvoiceReport
   """.trimIndent()

   /** Hovers over the first occurrence of [word] in the query, a couple of characters into it. */
   fun hoverText(word: String, occurrence: String = word): String {
      val dir = Files.createTempDirectory("hover").toFile()
      dir.deleteOnExit()
      File(dir, "schema.taxi").writeText(schema)
      File(dir, "query.taxi").writeText(query)
      val (service, root) = documentServiceFor(dir.toURI().toURL())
      service.forceCompilationNow()

      val offset = query.indexOf(occurrence) + occurrence.indexOf(word) + 2
      val before = query.substring(0, offset)
      val line = before.count { it == '\n' }
      val char = offset - (before.lastIndexOf('\n') + 1)
      val hover = service.hover(HoverParams(root.document("query.taxi"), Position(line, char))).get()
      return hover.contents.right.value
   }

   describe("hovering in a call statement") {
      it("shows the operation's signature, docs and source when hovering the operation name") {
         val text = hoverText("writeInvoiceReport", "::writeInvoiceReport")
         text shouldContain "## operation writeInvoiceReport"
         text shouldContain "com.acme.ParquetReportsBucket::writeInvoiceReport"
         text shouldContain "write operation writeInvoiceReport(reports: Invoice[]): Invoice[]"
         text shouldContain "Writes the invoice report to the bucket"
         text shouldContain "### Source"
         text shouldContain "write operation writeInvoiceReport(reports: Invoice[]) : Invoice[]"
         // Only this operation's source, not the rest of the service
         text shouldNotContain "readInvoiceReports"
      }

      it("shows the service's docs and source when hovering the service name") {
         val text = hoverText("ParquetReportsBucket", "call ParquetReportsBucket")
         text shouldContain "## service ParquetReportsBucket"
         text shouldContain "`com.acme.ParquetReportsBucket`"
         text shouldContain "Stores invoice reports as parquet files"
         text shouldContain "### Source"
         text shouldContain "readInvoiceReports"
      }

      it("still shows type docs when hovering a type in the query") {
         val text = hoverText("Invoice", "find { Invoice")
         text shouldContain "## model Invoice"
         text shouldContain "invoiceNumber : InvoiceNumber"
      }
   }
})
