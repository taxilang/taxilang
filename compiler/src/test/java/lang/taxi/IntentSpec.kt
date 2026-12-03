package lang.taxi

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import lang.taxi.services.OperationScope
import lang.taxi.types.ArrayType

/**
 * Compiling `intent` declarations.
 * Test names start with the rule (eg: I1) or test number from the ontology primitives spec, where one applies.
 */
class IntentSpec : DescribeSpec({
   val schema = """
      type ProductSku inherits String
      type CustomerId inherits String
      type Quantity inherits Int
      type OrderId inherits String
      type PersonId inherits String
      type EmployeeId inherits PersonId
      enum Currency { GBP, USD }

      concept ProductRequest { ProductSku, CustomerId, Quantity }
      concept PurchaseConfirmation { OrderId, ProductSku, Quantity }
      model Order { orderId : OrderId }
   """.trimIndent()

   describe("compiling intents") {
      it("compiles an intent's scope, parameters, return type and docs") {
         val doc = """
            $schema
            [[ Purchase a product on behalf of a customer. ]]
            write intent Purchase(request: ProductRequest, CustomerId): PurchaseConfirmation
         """.compiled()
         val intent = doc.intent("Purchase")
         intent.scope.shouldBe(OperationScope.MUTATION)
         intent.typeDoc.shouldBe("Purchase a product on behalf of a customer.")
         intent.parameters.map { it.name }.shouldContainExactly("request", "p1")
         intent.parameters.map { it.type }.shouldContainExactly(doc.concept("ProductRequest"), doc.type("CustomerId"))
         intent.returnType.shouldBe(doc.concept("PurchaseConfirmation"))
         intent.contract.shouldBeNull()
      }

      it("an intent is not a type") {
         val doc = """
            $schema
            read intent FindOrder(OrderId): PurchaseConfirmation
         """.compiled()
         doc.containsType("FindOrder").shouldBe(false)
         doc.intent("FindOrder").scope.shouldBe(OperationScope.READ_ONLY)
      }

      it("the scope is absent when not declared") {
         """
            $schema
            intent Quote(ProductSku): Quantity
         """.compiled().intent("Quote").scope.shouldBeNull()
      }

      it("I4. permits intents without parameters or a return type") {
         val intent = """
            $schema
            write intent ResetBasket()
         """.compiled().intent("ResetBasket")
         intent.parameters.shouldBeEmpty()
         intent.returnType.shouldBeNull()
      }

      it("records optional and collection parameters the same way as operations do") {
         val intent = """
            $schema
            intent Quote(ProductSku[], CustomerId?): Quantity
         """.compiled().intent("Quote")
         intent.parameters[0].type.shouldBeInstanceOf<ArrayType>()
         intent.parameters[1].nullable.shouldBe(true)
      }
   }

   describe("I1. parameters must be scalar types, enums or concepts") {
      it("I1. accepts scalar, enum and concept parameters") {
         """
            $schema
            intent Quote(ProductSku, Currency, ProductRequest): Quantity
         """.validated().errors().shouldBeEmpty()
      }

      it("I1. rejects a model parameter") {
         """
            $schema
            write intent Purchase(Order): PurchaseConfirmation
         """.validated().shouldHaveErrorCode(ErrorCodes.INTENT_INPUT_INVALID_TYPE)
      }

      it("I1. rejects a union parameter") {
         """
            $schema
            intent Quote(ProductSku | CustomerId): Quantity
         """.validated().shouldHaveErrorCode(ErrorCodes.INTENT_INPUT_INVALID_TYPE)
      }
   }

   describe("I2. the return type must be a scalar type, enum or concept") {
      it("I2. accepts a scalar return type") {
         """
            $schema
            intent Quote(ProductSku): Quantity
         """.validated().errors().shouldBeEmpty()
      }

      it("I2. rejects a model return type") {
         """
            $schema
            write intent Purchase(ProductRequest): Order
         """.validated().shouldHaveErrorCode(ErrorCodes.INTENT_OUTPUT_INVALID_TYPE)
      }
   }

   describe("I3, 23. parameters must have distinct, unrelated types") {
      it("23. accepts parameters with distinct types") {
         """
            $schema
            intent Quote(ProductSku, CustomerId): Quantity
         """.validated().errors().shouldBeEmpty()
      }

      it("23. rejects two parameters of the same type, even when they're named") {
         """
            $schema
            intent Transfer(buyer: CustomerId, seller: CustomerId): OrderId
         """.validated().shouldHaveErrorCode(ErrorCodes.INTENT_DUPLICATE_INPUT_TYPE)
      }

      it("I3. rejects a parameter whose type inherits from another parameter's type") {
         """
            $schema
            intent Assign(PersonId, EmployeeId): OrderId
         """.validated().shouldHaveErrorCode(ErrorCodes.INTENT_DUPLICATE_INPUT_TYPE)
      }
   }

   describe("I5. only plain parameters are supported") {
      it("I5. rejects a lambda parameter") {
         """
            $schema
            intent Quote((ProductSku) -> Quantity): Quantity
         """.validated().shouldHaveErrorCode(ErrorCodes.INTENT_UNSUPPORTED_PARAMETER_FORM)
      }

      it("I5. rejects varargs") {
         """
            $schema
            intent Quote(ProductSku...): Quantity
         """.validated().shouldHaveErrorCode(ErrorCodes.INTENT_UNSUPPORTED_PARAMETER_FORM)
      }

      it("I5. rejects default values") {
         """
            $schema
            intent Quote(sku: ProductSku = "ABC"): Quantity
         """.validated().shouldHaveErrorCode(ErrorCodes.INTENT_UNSUPPORTED_PARAMETER_FORM)
      }

      it("I5. rejects parameter constraints") {
         """
            $schema
            intent Buy(Quantity(Quantity > 0)): OrderId
         """.validated().shouldHaveErrorCode(ErrorCodes.INTENT_UNSUPPORTED_PARAMETER_FORM)
      }
   }

   describe("I6. return contracts are compiled as they are for operations") {
      it("23. accepts a contract that refers to a named parameter") {
         val intent = """
            $schema
            intent Quote(sku: ProductSku): PurchaseConfirmation(ProductSku == sku)
         """.compiled().intent("Quote")
         intent.contract.shouldNotBeNull()
            .returnTypeConstraints.shouldNotBeEmpty()
      }

      it("renders a contract that refers to a parameter back as taxi, without a trailing dot") {
         val intent = """
            $schema
            intent Quote(sku: ProductSku): PurchaseConfirmation(ProductSku == sku)
         """.compiled().intent("Quote")
         intent.contract.shouldNotBeNull()
            .returnTypeConstraints.single().asTaxi().shouldBe("ProductSku == sku")
      }

      it("I6. reports a contract that refers to a parameter that doesn't exist") {
         """
            $schema
            intent Quote(sku: ProductSku): PurchaseConfirmation(ProductSku == somethingElse)
         """.validated().shouldNotBeEmpty()
      }
   }

   // I8 uses the existing duplicate declaration check, which reports errors without an error code.
   describe("I8. intent names must not collide") {
      it("I8. rejects an intent with the same name as a type") {
         """
            $schema
            intent Quantity(ProductSku): OrderId
         """.validated().shouldContainMessageStartingWith("Symbol Quantity is already declared")
      }

      it("I8. rejects two intents with the same name") {
         """
            $schema
            intent Quote(ProductSku): Quantity
            intent Quote(CustomerId): Quantity
         """.validated().shouldContainMessageStartingWith("Symbol Quote is already declared")
      }
   }
})
