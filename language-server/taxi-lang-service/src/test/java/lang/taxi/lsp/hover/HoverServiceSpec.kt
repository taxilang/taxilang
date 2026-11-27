package lang.taxi.lsp.hover

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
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
      |type EmailAddress inherits String
      |type Isin inherits String
      |
      |concept Party { EmailAddress? }
      |[[ A human being ]]
      |concept Person inherits Party { FirstName }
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
      |   primary: EmailAddress satisfies Person::EmailAddress
      |   secondary: EmailAddress?
      |   employer: HrEmployer?
      |}
      |model Confirmation { orderId: OrderId }
      |service PurchasingApi {
      |   [[ Buys it now ]]
      |   write operation buy(ProductSku): Confirmation satisfies Purchase
      |}
      |
      |concept Issuer { LegalEntityName }
      |concept BondIssuer inherits Issuer { LegalEntityName }
      |concept Security { Isin }
      |relationship hasIssuer: Security -> Issuer?
      |concept Bond inherits Security {
      |   Isin,
      |   hasIssuer -> BondIssuer
      |}
      |
      |relationship isRatedBy
      |concept CreditRating {
      |   isRatedBy
      |}
      |
      |find { HrEmployee } as {
      |   employerName: LegalEntityName? = worksFor::LegalEntityName
      |   employerTitle: LegalEntityName? = worksFor as LegalEntityName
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

      it("shows the member type in a field binding") {
         val docs = hoverAt(positionOf("satisfies Person::EmailAddress", "EmailAddress"))
         docs.shouldStartWith("## type EmailAddress")
      }

      it("shows a relationship that is followed in a query") {
         val docs = hoverAt(positionOf("= worksFor::LegalEntityName", "worksFor"))
         docs.shouldStartWith("## relationship worksFor")
      }

      it("shows the member type after a relationship that is followed in a query") {
         val docs = hoverAt(positionOf("= worksFor::LegalEntityName", "LegalEntityName"))
         docs.shouldStartWith("## type LegalEntityName")
      }

      it("shows a relationship that is projected with as in a query") {
         val docs = hoverAt(positionOf("= worksFor as LegalEntityName", "worksFor"))
         docs.shouldStartWith("## relationship worksFor")
      }

      it("shows the type a relationship is projected to") {
         val docs = hoverAt(positionOf("= worksFor as LegalEntityName", "LegalEntityName"))
         docs.shouldStartWith("## type LegalEntityName")
      }

      it("shows the relationship that a concept narrows") {
         val docs = hoverAt(positionOf("hasIssuer -> BondIssuer", "hasIssuer"))
         docs.shouldStartWith("## relationship hasIssuer")
      }

      it("lists the concepts and relationships that a model satisfies") {
         val docs = hoverAt(positionOf("model HrEmployee", "HrEmployee"))
         docs.shouldStartWith("## model HrEmployee")
         docs.shouldContain("### Satisfies\n\n * Person\n * worksFor")
      }

      it("lists a concept's members, including inherited ones, and the relationships that start from it") {
         val docs = hoverAt(positionOf("concept Person", "Person"))
         docs.shouldStartWith("## concept Person")
         docs.shouldContain("### Members\n\n * EmailAddress?\n * FirstName")
         docs.shouldContain("### Inheritance")
         docs.shouldContain("### Relationships\n\n * worksFor: Person -> LegalEntity?")
      }

      it("shows a relationship that a concept narrows with its narrowed target") {
         val docs = hoverAt(positionOf("concept Bond inherits Security", "Bond"))
         docs.shouldContain("### Relationships\n\n * hasIssuer: Security -> BondIssuer")
      }

      it("shows a relationship that a concept lists on its own") {
         val docs = hoverAt(positionOf("   isRatedBy", "isRatedBy"))
         docs.shouldStartWith("## relationship isRatedBy")
      }

      it("shows a relationship with no target without an arrow") {
         val docs = hoverAt(positionOf("concept CreditRating", "CreditRating"))
         docs.shouldContain("### Relationships\n\n * isRatedBy: CreditRating")
         docs.shouldNotContain("isRatedBy: CreditRating ->")
      }

      it("shows the intents that an operation satisfies") {
         val docs = hoverAt(positionOf("write operation buy", "buy"))
         docs.shouldStartWith("## operation buy")
         docs.shouldContain("write operation buy(ProductSku): Confirmation")
         docs.shouldContain("Buys it now")
         docs.shouldContain("### Satisfies\n\n * Purchase")
      }
   }
})
