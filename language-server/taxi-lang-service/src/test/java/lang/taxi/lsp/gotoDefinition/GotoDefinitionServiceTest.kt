package lang.taxi.lsp.gotoDefinition

import com.winterbe.expekt.should
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import lang.taxi.lsp.LspServicesConfig
import lang.taxi.lsp.document
import lang.taxi.lsp.documentServiceFor
import lang.taxi.lsp.documentServiceWithFiles
import lang.taxi.lsp.positionOf
import org.eclipse.lsp4j.DefinitionParams
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.spekframework.spek2.Spek
import org.spekframework.spek2.style.specification.describe

class GotoDefinitionServiceSpec : DescribeSpec({
   describe("goto definition") {
      it("should provide the correct link for a type") {
         val (service, workspaceRoot) = documentServiceFor("test-scenarios/simple-workspace")
         val locations = service.definition(
            DefinitionParams(
               workspaceRoot.document("trade.taxi"),
               Position(3, 22) // This is the term CurrencySymbol
            )
         ).get().left

         locations.should.have.size(1)
         val location = locations.first()
         location.uri.should.endWith("financial-terms.taxi")
         location.range.start.line.should.equal(14)
         location.range.start.character.should.equal(11)
      }
   }

   describe("goto definition for concepts, intents and relationships") {
      val source = """
         |type ProductSku inherits String
         |type OrderId inherits String
         |type FirstName inherits String
         |type EmailAddress inherits String
         |type LegalEntityName inherits String
         |concept Person { FirstName, EmailAddress }
         |concept LegalEntity { LegalEntityName }
         |relationship worksFor: Person -> LegalEntity?
         |write intent Purchase(ProductSku): OrderId
         |type Isin inherits String
         |concept Issuer { LegalEntityName }
         |concept BondIssuer inherits Issuer { LegalEntityName }
         |concept Security { Isin }
         |relationship hasIssuer: Security -> Issuer?
         |concept Bond inherits Security {
         |   Isin,
         |   hasIssuer -> BondIssuer
         |}
         |model HrEmployer satisfies LegalEntity { name: LegalEntityName }
         |model HrEmployee satisfies Person, worksFor {
         |   first: FirstName
         |   email: EmailAddress satisfies Person::EmailAddress
         |   employer: HrEmployer?
         |}
         |model Confirmation { orderId: OrderId }
         |service PurchasingApi {
         |   write operation buy(ProductSku): Confirmation satisfies Purchase
         |}
         |
         |find { HrEmployee } as {
         |   employer: LegalEntityName? = worksFor::LegalEntityName
         |}
         |
         |given { ProductSku = 'ABC-123' }
         |call Purchase
      """.trimMargin()

      /**
       * The line that [name] goes to, when goto-definition is used on it where it appears in [match].
       * The cursor is placed inside the name, as it would be in an editor.
       */
      fun definitionLineOf(match: String, name: String): Int {
         val (service, workspacePath) = documentServiceWithFiles(tempdir(), LspServicesConfig(), "ontology.taxi" to source)
         service.forceCompilationNow()
         val (line, char) = source.positionOf(match)
         val locations = service.definition(
            DefinitionParams(workspacePath.document("ontology.taxi"), Position(line, char + match.indexOf(name) + 1))
         ).get().left
         locations.shouldHaveSize(1)
         return locations.single().range.start.line
      }

      val personLine = source.positionOf("concept Person").first
      val worksForLine = source.positionOf("relationship worksFor").first
      val purchaseLine = source.positionOf("write intent Purchase").first
      val emailAddressLine = source.positionOf("type EmailAddress").first
      val legalEntityNameLine = source.positionOf("type LegalEntityName").first
      val hasIssuerLine = source.positionOf("relationship hasIssuer").first
      val bondIssuerLine = source.positionOf("concept BondIssuer").first

      it("goes to a concept named in a satisfies list") {
         definitionLineOf("satisfies Person, worksFor", "Person").shouldBe(personLine)
      }

      it("goes to a relationship named in a satisfies list") {
         definitionLineOf("satisfies Person, worksFor", "worksFor").shouldBe(worksForLine)
      }

      it("goes to an intent named in an operation's satisfies list") {
         definitionLineOf("satisfies Purchase", "Purchase").shouldBe(purchaseLine)
      }

      it("goes to the concept in a field binding") {
         definitionLineOf("satisfies Person::EmailAddress", "Person").shouldBe(personLine)
      }

      it("goes to an intent that is called in a query") {
         definitionLineOf("call Purchase", "Purchase").shouldBe(purchaseLine)
      }

      it("goes to a relationship that is followed in a query") {
         definitionLineOf("= worksFor::LegalEntityName", "worksFor").shouldBe(worksForLine)
      }

      it("goes to the member type in a field binding") {
         definitionLineOf("satisfies Person::EmailAddress", "EmailAddress").shouldBe(emailAddressLine)
      }

      it("goes to the member type after a relationship that is followed in a query") {
         definitionLineOf("= worksFor::LegalEntityName", "LegalEntityName").shouldBe(legalEntityNameLine)
      }

      it("goes to the relationship that a concept narrows") {
         definitionLineOf("hasIssuer -> BondIssuer", "hasIssuer").shouldBe(hasIssuerLine)
      }

      it("goes to the concept that a relationship is narrowed to") {
         definitionLineOf("hasIssuer -> BondIssuer", "BondIssuer").shouldBe(bondIssuerLine)
      }
   }
})
