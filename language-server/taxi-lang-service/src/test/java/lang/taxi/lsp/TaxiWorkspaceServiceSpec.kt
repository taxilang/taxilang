package lang.taxi.lsp

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.SymbolKind
import org.eclipse.lsp4j.WorkspaceSymbolParams

class TaxiWorkspaceServiceSpec : DescribeSpec({
   val source = """
      |type ProductSku inherits String
      |type OrderId inherits String
      |type FirstName inherits String
      |type LegalEntityName inherits String
      |enum Colour { Red, Blue }
      |
      |[[ A human being ]]
      |concept Person { FirstName }
      |concept LegalEntity { LegalEntityName }
      |
      |relationship worksFor: Person -> LegalEntity?
      |
      |[[ Buys a product ]]
      |write intent Purchase(sku: ProductSku): OrderId
      |
      |model Confirmation { orderId: OrderId }
      |service PurchasingApi {
      |   write operation buy(ProductSku): Confirmation satisfies Purchase
      |}
   """.trimMargin()

   fun symbols(query: String): Map<String, SymbolKind> {
      val config = LspServicesConfig()
      val (service, _) = documentServiceWithFiles(tempdir(), config, "ontology.taxi" to source)
      service.forceCompilationNow()
      val result = TaxiWorkspaceService(config.compilerService).symbol(WorkspaceSymbolParams(query)).get()
      return result.left.associate { it.name to it.kind }
   }

   describe("workspace symbols") {
      it("lists every declaration, with a kind that matches what was declared") {
         symbols("") shouldBe mapOf(
            "ProductSku" to SymbolKind.Class,
            "OrderId" to SymbolKind.Class,
            "FirstName" to SymbolKind.Class,
            "LegalEntityName" to SymbolKind.Class,
            "Colour" to SymbolKind.Enum,
            "Person" to SymbolKind.Interface,
            "LegalEntity" to SymbolKind.Interface,
            "Confirmation" to SymbolKind.Class,
            "PurchasingApi" to SymbolKind.Module,
            "Purchase" to SymbolKind.Function,
            "worksFor" to SymbolKind.Property,
         )
      }

      it("filters by the query") {
         symbols("pur").keys.shouldContainExactlyInAnyOrder("Purchase", "PurchasingApi")
      }
   }
})
