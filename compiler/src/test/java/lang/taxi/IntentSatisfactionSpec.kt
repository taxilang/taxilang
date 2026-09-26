package lang.taxi

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import lang.taxi.messages.Severity

/**
 * Operations satisfying intents, and `@UncheckedContract`.
 * Test names start with the rule (eg: I7, U2) or test number from the ontology primitives spec, where one applies.
 */
class IntentSatisfactionSpec : DescribeSpec({
   val schema = """
      type ProductSku inherits String
      type CustomerId inherits String
      type Quantity inherits Int
      type OrderId inherits String
      type TotalPrice inherits Decimal
      type ShippingAddress inherits String
      type Street inherits String
      type PostCode inherits String
      type Note inherits String
      type PersonId inherits String
      type EmployeeId inherits PersonId
      type EmailAddress inherits String

      concept ProductRequest       { ProductSku, CustomerId, Quantity }
      concept PurchaseConfirmation { OrderId, ProductSku, Quantity, TotalPrice }

      model PurchaseResponse satisfies PurchaseConfirmation {
         orderId: OrderId
         sku: ProductSku
         quantity: Quantity
         total: TotalPrice
      }
   """.trimIndent()

   val purchase = """
      $schema
      write intent Purchase(request: ProductRequest): PurchaseConfirmation
   """.trimIndent()

   fun List<CompilationError>.withCode(errorCode: ErrorCodes): List<CompilationError> {
      shouldHaveErrorCode(errorCode)
      return filter { it.errorCode == errorCode.errorCode }
   }

   fun TaxiDocument.providers(intent: String): List<String> =
      satisfaction.providers(intent(intent)).map { (service, operation) -> "${service.qualifiedName}::${operation.name}" }

   describe("resolving satisfies on operations") {
      it("records the intents an operation declares") {
         val doc = """
            $purchase
            read intent Quote(ProductSku): TotalPrice
            parameter model Order { sku: ProductSku, customer: CustomerId }
            service PurchasingApi {
               write operation doPurchase(Order, Quantity): PurchaseResponse satisfies Purchase
               read operation quote(ProductSku): TotalPrice satisfies Quote
               read operation plain(ProductSku): TotalPrice
            }
         """.compiled()
         val service = doc.service("PurchasingApi")
         service.operation("doPurchase").satisfiedIntents.map { it.qualifiedName }.shouldContainExactly("Purchase")
         service.operation("quote").satisfiedIntents.map { it.qualifiedName }.shouldContainExactly("Quote")
         service.operation("plain").satisfiedIntents.shouldBeEmpty()
      }

      it("SATISFIES_NON_INTENT: an operation can only satisfy intents") {
         val errors = """
            $purchase
            service PurchasingApi {
               read operation quote(ProductSku): TotalPrice satisfies ProductRequest
               read operation price(ProductSku): TotalPrice satisfies TotalPrice
            }
         """.validated().errors()
         errors.withCode(ErrorCodes.SATISFIES_NON_INTENT).shouldHaveSize(2)
      }

      it("reports an intent that isn't defined as an unresolved name") {
         """
            $purchase
            service PurchasingApi {
               read operation quote(ProductSku): TotalPrice satisfies NotDeclared
            }
         """.validated().errors().shouldHaveErrorCode(ErrorCodes.UNRESOLVED_TYPE)
      }
   }

   describe("input satisfaction") {
      it("18. parameters spread across a parameter model and a scalar satisfy a one-concept intent") {
         val doc = """
            $purchase
            parameter model Order {
               sku: ProductSku
               customer: CustomerId
               note: Note?
            }
            service PurchasingApi {
               write operation doPurchase(Order, Quantity): PurchaseResponse satisfies Purchase
            }
         """.compiled()
         doc.providers("Purchase").shouldContainExactly("PurchasingApi::doPurchase")
      }

      it("19. a parameter model with a required field missing from the inputs fails, naming the field (spec 2.4 example)") {
         val errors = """
            $purchase
            parameter model CustomerPurchaseOrder {
               sku: ProductSku
               customer: CustomerId
               shipTo: ShippingAddress
            }
            service PurchasingApi {
               write operation doPurchase(CustomerPurchaseOrder, Quantity): PurchaseResponse satisfies Purchase
            }
         """.validated().errors()
         errors.withCode(ErrorCodes.INTENT_NOT_SATISFIED).single().detailMessage.shouldBe(
            "Operation PurchasingApi::doPurchase does not satisfy intent Purchase: parameter CustomerPurchaseOrder requires ShippingAddress (field shipTo), not present in Purchase's inputs (ProductRequest: ProductSku, CustomerId, Quantity)"
         )
      }

      it("19. a scalar parameter missing from the inputs fails") {
         """
            $purchase
            service PurchasingApi {
               write operation doPurchase(ProductSku, CustomerId, Quantity, Note): PurchaseResponse satisfies Purchase
            }
         """.validated().errors().withCode(ErrorCodes.INTENT_NOT_SATISFIED).single().detailMessage
            .shouldContain("parameter Note, not present in Purchase's inputs")
      }

      it("20. a model parameter that isn't a parameter model can't be satisfied") {
         """
            $purchase
            model Order { sku: ProductSku, customer: CustomerId }
            service PurchasingApi {
               write operation doPurchase(Order, Quantity): PurchaseResponse satisfies Purchase
            }
         """.validated().errors().withCode(ErrorCodes.INTENT_NOT_SATISFIED).single().detailMessage
            .shouldContain("parameter Order is a model that isn't a parameter model")
      }

      it("recurses into nested models that aren't closed") {
         """
            $schema
            write intent Ship(OrderId, Street, PostCode)
            model Address { street: Street, postCode: PostCode }
            closed parameter model Destination { street: Street, postCode: PostCode }
            parameter model Shipment {
               orderId: OrderId
               address: Address
               destination: Destination
            }
            service Shipping {
               write operation ship(Shipment) satisfies Ship
            }
         """.validated().errors().shouldBeEmpty()
      }

      it("a nested closed model that isn't a parameter model can't be satisfied") {
         """
            $schema
            write intent Ship(OrderId, Street, PostCode)
            closed model Address { street: Street, postCode: PostCode }
            parameter model Shipment {
               orderId: OrderId
               address: Address
            }
            service Shipping {
               write operation ship(Shipment) satisfies Ship
            }
         """.validated().errors().withCode(ErrorCodes.INTENT_NOT_SATISFIED).single().detailMessage
            .shouldContain("parameter Shipment requires Address (field address), which is a closed model")
      }

      it("a collection field in a parameter model needs a collection input") {
         val source = { skus: String ->
            """
               $schema
               write intent Reserve($skus, CustomerId)
               parameter model Reservation { skus: ProductSku[], customer: CustomerId }
               service Stock {
                  write operation reserve(Reservation) satisfies Reserve
               }
            """
         }
         source("ProductSku[]").validated().errors().shouldBeEmpty()
         source("ProductSku").validated().errors().withCode(ErrorCodes.INTENT_NOT_SATISFIED).single().detailMessage
            .shouldContain("parameter Reservation requires ProductSku[] (field skus), but Reserve's inputs (ProductSku; CustomerId) only provide ProductSku, which isn't a collection")
      }

      it("an optional input doesn't fill a required parameter") {
         """
            $schema
            concept Contact { CustomerId, EmailAddress? }
            write intent Notify(Contact)
            service Mailer {
               write operation notify(CustomerId, EmailAddress) satisfies Notify
            }
         """.validated().errors().withCode(ErrorCodes.INTENT_NOT_SATISFIED).single().detailMessage
            .shouldContain("parameter EmailAddress, but Notify's inputs (Contact: CustomerId, EmailAddress?) only provide EmailAddress?, which is optional")
      }

      it("more than one input that could fill a parameter is ambiguous") {
         """
            $schema
            concept Hire { EmployeeId }
            concept Manager { PersonId }
            write intent Appoint(Hire, Manager)
            service Hr {
               write operation appoint(PersonId) satisfies Appoint
            }
         """.validated().errors().withCode(ErrorCodes.INTENT_NOT_SATISFIED).single().detailMessage
            .shouldContain("parameter PersonId, which is ambiguous, as it could come from any of EmployeeId, PersonId")
      }
   }

   describe("output satisfaction") {
      val quote = { returnType: String ->
         """
            $schema
            read intent Quote(ProductSku): TotalPrice
            service Pricing {
               read operation quote(ProductSku): $returnType satisfies Quote
            }
         """
      }

      it("21. a scalar output is satisfied by the same type, or a model holding it unambiguously") {
         quote("TotalPrice").validated().errors().shouldBeEmpty()
         """
            ${quote("PriceQuote")}
            model PriceQuote { sku: ProductSku, price: TotalPrice, discount: TotalPrice? }
         """.validated().errors().shouldBeEmpty()
      }

      it("21. a scalar output held more than once by the returned model fails") {
         """
            ${quote("PriceQuote")}
            model PriceQuote { price: TotalPrice, listPrice: TotalPrice }
         """.validated().errors().withCode(ErrorCodes.INTENT_NOT_SATISFIED).single().detailMessage
            .shouldContain("it returns PriceQuote, which doesn't provide Quote's output TotalPrice (exactly one). It could come from any of price: TotalPrice, listPrice: TotalPrice")
      }

      it("22. a concept output needs a returned model that satisfies it") {
         """
            $purchase
            model Receipt { orderId: OrderId }
            parameter model Order { sku: ProductSku, customer: CustomerId, quantity: Quantity }
            service PurchasingApi {
               write operation doPurchase(Order): Receipt satisfies Purchase
            }
         """.validated().errors().withCode(ErrorCodes.INTENT_NOT_SATISFIED).single().detailMessage
            .shouldContain("it returns Receipt, which doesn't provide Purchase's output PurchaseConfirmation (exactly one). Receipt doesn't declare that it satisfies PurchaseConfirmation")
      }

      it("an O[] output is satisfied by a collection, or gathered from a model") {
         val source = { returnType: String ->
            """
               $schema
               read intent ListOrders(CustomerId): OrderId[]
               model OrderHistory { orders: OrderSummary[] }
               model OrderSummary { orderId: OrderId }
               service Orders {
                  read operation list(CustomerId): $returnType satisfies ListOrders
               }
            """
         }
         source("OrderId[]").validated().errors().shouldBeEmpty()
         source("OrderHistory").validated().errors().shouldBeEmpty()
         source("OrderId").validated().errors().shouldHaveErrorCode(ErrorCodes.INTENT_NOT_SATISFIED)
      }

      it("an intent without a return type leaves the operation's return unconstrained") {
         """
            $schema
            write intent Cancel(OrderId)
            service Orders {
               write operation cancel(OrderId): PurchaseResponse satisfies Cancel
               write operation cancelQuietly(OrderId) satisfies Cancel
            }
         """.validated().errors().shouldBeEmpty()
      }
   }

   describe("23. intent parameters") {
      it("23. duplicate input types are rejected") {
         """
            $schema
            write intent Pay(CustomerId, CustomerId)
         """.validated().errors().shouldHaveErrorCode(ErrorCodes.INTENT_DUPLICATE_INPUT_TYPE)
      }

      it("23. named parameters used in a contract pass, and names are ignored for satisfaction") {
         val doc = """
            $schema
            write intent Purchase(request: ProductRequest): PurchaseConfirmation( ProductSku == request::ProductSku )
            parameter model Order { sku: ProductSku, customer: CustomerId }
            service PurchasingApi {
               write operation doPurchase(order: Order, count: Quantity): PurchaseResponse satisfies Purchase
            }
         """.compiled()
         doc.providers("Purchase").shouldContainExactly("PurchasingApi::doPurchase")
      }
   }

   describe("24. scope") {
      val scoped = { intentScope: String, operationScope: String ->
         """
            $schema
            $intentScope intent Quote(ProductSku): TotalPrice
            service Pricing {
               $operationScope operation quote(ProductSku): TotalPrice satisfies Quote
            }
         """
      }

      it("24. a write intent satisfied by a read operation is a scope mismatch") {
         scoped("write", "read").validated().errors().withCode(ErrorCodes.INTENT_SCOPE_MISMATCH).single().detailMessage
            .shouldBe("Operation Pricing::quote does not satisfy intent Quote: Quote is a write intent, so the operation must be declared write, but it is read")
      }

      it("I7. a read intent needs a read operation, or one that declares no scope") {
         scoped("read", "write").validated().errors().shouldHaveErrorCode(ErrorCodes.INTENT_SCOPE_MISMATCH)
         scoped("read", "read").validated().errors().shouldBeEmpty()
         scoped("read", "").validated().errors().shouldBeEmpty()
      }

      it("I7. an intent without a scope accepts any operation scope") {
         scoped("", "write").validated().errors().shouldBeEmpty()
         scoped("", "read").validated().errors().shouldBeEmpty()
      }
   }

   describe("@UncheckedContract") {
      val legacy = { annotation: String ->
         """
            $purchase
            parameter model CustomerPurchaseOrder {
               sku: ProductSku
               customer: CustomerId
               shipTo: ShippingAddress
            }
            service PurchasingApi {
               $annotation
               write operation doPurchase(CustomerPurchaseOrder, Quantity): PurchaseResponse satisfies Purchase
            }
         """
      }

      it("20. U1. U3. skips the input and output checks, with a warning (spec 2.5 example)") {
         val messages = legacy("@UncheckedContract(reason = \"Legacy API; ShippingAddress is defaulted server-side\")").validated()
         messages.errors().shouldBeEmpty()
         val warning = messages.withCode(ErrorCodes.UNCHECKED_CONTRACT_WARNING).single()
         warning.severity.shouldBe(Severity.WARNING)
         warning.detailMessage.shouldBe(
            "Operation PurchasingApi::doPurchase is not checked against the inputs and output of intent Purchase, as it is annotated @UncheckedContract (reason: Legacy API; ShippingAddress is defaulted server-side)"
         )
      }

      it("U1. an unchecked operation is still a provider") {
         legacy("@UncheckedContract(reason = \"Legacy API\")").compiled().providers("Purchase")
            .shouldContainExactly("PurchasingApi::doPurchase")
      }

      it("20. a non-parameter model parameter passes with @UncheckedContract") {
         val messages = """
            $purchase
            model Order { sku: ProductSku, customer: CustomerId }
            service PurchasingApi {
               @UncheckedContract(reason = "Orders are looked up by the planner")
               write operation doPurchase(Order, Quantity): PurchaseResponse satisfies Purchase
            }
         """.validated()
         messages.errors().shouldBeEmpty()
         messages.shouldHaveErrorCode(ErrorCodes.UNCHECKED_CONTRACT_WARNING)
      }

      it("20. U2. a reason is required, and must not be empty") {
         legacy("@UncheckedContract").validated().errors().shouldHaveErrorCode(ErrorCodes.UNCHECKED_CONTRACT_REASON_REQUIRED)
         legacy("@UncheckedContract(reason = \"  \")").validated().errors()
            .shouldHaveErrorCode(ErrorCodes.UNCHECKED_CONTRACT_REASON_REQUIRED)
      }

      it("U1. the scope is still checked") {
         val messages = """
            $schema
            write intent Quote(ProductSku): TotalPrice
            service Pricing {
               @UncheckedContract(reason = "Legacy API")
               read operation quote(ProductSku): TotalPrice satisfies Quote
            }
         """.validated()
         messages.errors().withCode(ErrorCodes.INTENT_SCOPE_MISMATCH).shouldHaveSize(1)
         messages.errors().filter { it.errorCode == ErrorCodes.INTENT_NOT_SATISFIED.errorCode }.shouldBeEmpty()
      }

      it("U3. warns once for each intent whose check is skipped") {
         """
            $schema
            write intent Purchase(ProductSku): OrderId
            write intent Order(ProductSku): OrderId
            service PurchasingApi {
               @UncheckedContract(reason = "Legacy API")
               write operation buy(ProductSku): OrderId satisfies Purchase, Order
            }
         """.validated().withCode(ErrorCodes.UNCHECKED_CONTRACT_WARNING).shouldHaveSize(2)
      }

      it("U4. is only valid on an operation that declares satisfies") {
         """
            $schema
            service Pricing {
               @UncheckedContract(reason = "Legacy API")
               read operation quote(ProductSku): TotalPrice
            }
         """.validated().errors().shouldHaveErrorCode(ErrorCodes.UNCHECKED_CONTRACT_WITHOUT_SATISFIES)
      }
   }

   describe("providers") {
      it("returns only the operations that declare they satisfy the intent") {
         val doc = """
            $schema
            read intent Quote(ProductSku): TotalPrice
            read intent Stock(ProductSku): Quantity
            service Pricing {
               read operation quote(ProductSku): TotalPrice satisfies Quote
               read operation undeclared(ProductSku): TotalPrice
            }
            service Catalogue {
               read operation price(sku: ProductSku): TotalPrice satisfies Quote
            }
         """.compiled()
         doc.providers("Quote").shouldContainExactly("Pricing::quote", "Catalogue::price")
         doc.providers("Stock").shouldBeEmpty()
      }
   }
})
