package lang.taxi.lsp.gotoDefinition

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import lang.taxi.lsp.CursorPosition
import lang.taxi.lsp.document
import lang.taxi.lsp.documentServiceWithFiles
import lang.taxi.lsp.positionOf
import lang.taxi.lsp.toPosition
import org.eclipse.lsp4j.DefinitionParams
import org.eclipse.lsp4j.HoverParams
import org.eclipse.lsp4j.Location

class PolicyTargetDefinitionSpec : DescribeSpec({
   val schema = """
model Trade {}
service PaymentService {
   operation getBalance():Trade
   write operation transfer():Trade
}
"""

   /** The definition found with the cursor just after [textBeforeCursor] */
   fun definitionAt(source: String, textBeforeCursor: String): List<Location> {
      val (service, workspaceRoot) = documentServiceWithFiles(tempdir(), files = arrayOf("source.taxi" to source))
      service.forceCompilationNow()
      return service.definition(
         DefinitionParams(
            workspaceRoot.document("source.taxi"),
            source.positionOf(textBeforeCursor, CursorPosition.EndOfText).toPosition()
         )
      ).get().left
   }

   describe("go to definition on a policy target") {
      it("goes to the type") {
         val source = "$schema\npolicy TradePolicy against Trade { read { Trade } }"
         val location = definitionAt(source, "against Tra").shouldHaveSize(1).single()
         location.range.start.line.shouldBe(source.positionOf("model Trade").first)
      }

      it("goes to the service") {
         val source = "$schema\npolicy PaymentAccess against PaymentService { read { true } }"
         val location = definitionAt(source, "against Pay").shouldHaveSize(1).single()
         location.range.start.line.shouldBe(source.positionOf("service PaymentService").first)
      }

      it("goes to the intent") {
         val source = "$schema\nwrite intent MoveMoney()\npolicy MoveMoneyAccess against MoveMoney { true }"
         val location = definitionAt(source, "against Mov").shouldHaveSize(1).single()
         location.range.start.line.shouldBe(source.positionOf("write intent MoveMoney").first)
      }

      it("goes to the service in Service::member") {
         val source = "$schema\npolicy TransferAccess against PaymentService::transfer { true }"
         val location = definitionAt(source, "against Pay").shouldHaveSize(1).single()
         location.range.start.line.shouldBe(source.positionOf("service PaymentService").first)
      }

      it("goes to the member in Service::member") {
         val source = "$schema\npolicy TransferAccess against PaymentService::transfer { true }"
         val location = definitionAt(source, "PaymentService::tra").shouldHaveSize(1).single()
         location.range.start.line.shouldBe(source.positionOf("write operation transfer").first)
      }

      it("returns nothing for an unknown member") {
         val source = "$schema\npolicy TransferAccess against PaymentService::refund { true }"
         definitionAt(source, "PaymentService::ref").shouldBeEmpty()
      }
   }

   describe("hover on a policy target") {
      it("shows the docs for a type") {
         val source = "$schema\npolicy TradePolicy against Trade { read { Trade } }"
         val (service, workspaceRoot) = documentServiceWithFiles(tempdir(), files = arrayOf("source.taxi" to source))
         service.forceCompilationNow()
         val hover = service.hover(
            HoverParams(workspaceRoot.document("source.taxi"), source.positionOf("against Tra", CursorPosition.EndOfText).toPosition())
         ).get()
         hover.contents.right.value.shouldContain("Trade")
      }
   }
})
