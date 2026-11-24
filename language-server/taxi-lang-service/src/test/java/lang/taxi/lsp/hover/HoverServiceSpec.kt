package lang.taxi.lsp.hover

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import lang.taxi.lsp.LspServicesConfig
import lang.taxi.lsp.document
import lang.taxi.lsp.documentServiceWithFiles
import lang.taxi.lsp.positionOf
import org.eclipse.lsp4j.HoverParams
import org.eclipse.lsp4j.Position

class HoverServiceSpec : DescribeSpec({
   val source = """
      |type ProductSku inherits String
      |type OrderId inherits String
      |type FirstName inherits String
      |type LegalEntityName inherits String
      |
      |[[ A human being ]]
      |concept Person { FirstName }
      |concept LegalEntity { LegalEntityName }
      |
      |[[ The organisation that a person works for ]]
      |relationship worksFor: Person -> LegalEntity?
      |
      |[[ Buys a product ]]
      |write intent Purchase(sku: ProductSku): OrderId
      |
      |model HrEmployer satisfies LegalEntity { name: LegalEntityName }
      |model HrEmployee satisfies Person, worksFor {
      |   first: FirstName
      |   employer: HrEmployer?
      |}
      |model Confirmation { orderId: OrderId }
      |service PurchasingApi {
      |   write operation buy(ProductSku): Confirmation satisfies Purchase
      |}
      |
      |given { ProductSku = 'ABC-123' }
      |call Purchase
   """.trimMargin()

   fun hoverAt(position: Position): String {
      val (service, workspacePath) = documentServiceWithFiles(tempdir(), LspServicesConfig(), "ontology.taxi" to source)
      service.forceCompilationNow()
      val hover = service.hover(HoverParams(workspacePath.document("ontology.taxi"), position)).get()
      return hover.contents.right.value
   }

   /** A position inside [name], where it appears in [match] */
   fun positionOf(match: String, name: String): Position {
      val (line, char) = source.positionOf(match)
      return Position(line, char + match.indexOf(name) + 1)
   }

   describe("hover for concepts, intents and relationships") {
      it("labels a concept as a concept") {
         val docs = hoverAt(positionOf("satisfies Person, worksFor", "Person"))
         docs.shouldStartWith("## concept Person")
         docs.shouldContain("A human being")
      }

      it("shows an intent's signature and docs where it is called") {
         val docs = hoverAt(positionOf("call Purchase", "Purchase"))
         docs.shouldStartWith("## intent Purchase")
         docs.shouldContain("write intent Purchase(sku: ProductSku): OrderId")
         docs.shouldContain("Buys a product")
      }

      it("shows an intent's signature where an operation satisfies it") {
         val docs = hoverAt(positionOf("satisfies Purchase", "Purchase"))
         docs.shouldStartWith("## intent Purchase")
      }

      it("shows a relationship's source, target and docs where a model satisfies it") {
         val docs = hoverAt(positionOf("satisfies Person, worksFor", "worksFor"))
         docs.shouldStartWith("## relationship worksFor")
         docs.shouldContain("relationship worksFor: Person -> LegalEntity?")
         docs.shouldContain("The organisation that a person works for")
      }

      it("shows a relationship where it is declared") {
         val docs = hoverAt(positionOf("worksFor: Person", "worksFor"))
         docs.shouldStartWith("## relationship worksFor")
      }
   }
})
