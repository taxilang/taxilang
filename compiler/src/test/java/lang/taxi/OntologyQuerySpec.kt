package lang.taxi

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import lang.taxi.expressions.TypeExpression
import lang.taxi.query.TaxiQlQuery
import lang.taxi.types.ArrayType
import lang.taxi.types.Concept
import lang.taxi.types.ObjectType

/**
 * Queries over concepts and intents: `find { Concept }` and `call Intent`.
 * Test names start with the test number from the ontology primitives spec (§9), where one applies.
 */
class OntologyQuerySpec : DescribeSpec({
   // The ontology and systems from example A in the spec
   val people = """
      type PersonId inherits String
      type FirstName inherits String
      type LastName inherits String
      type EmailAddress inherits String
      type LegalEntityId inherits String
      type LegalEntityName inherits String
      type Title inherits String

      concept Person      { PersonId, FirstName, LastName }
      concept LegalEntity { LegalEntityId, LegalEntityName }

      relationship worksFor: Person -> LegalEntity?
      relationship employs: LegalEntity -> Person[]

      // HR system: employee record embeds the employer
      model HrEmployer satisfies LegalEntity { id: LegalEntityId, name: LegalEntityName }
      model HrEmployee satisfies Person, worksFor {
         id:       PersonId
         first:    FirstName
         last:     LastName
         employer: HrEmployer?
      }
      service HrApi {
         operation employee(PersonId): HrEmployee
      }

      // Payroll export: one flat CSV row per employment
      model PayrollRow satisfies worksFor {
         personId:   PersonId
         first:      FirstName
         last:       LastName
         entityId:   LegalEntityId
         entityName: LegalEntityName
      }
      service PayrollFeed {
         operation rows(): PayrollRow[]
      }

      // CRM: knows people, knows nothing about employers
      model CrmContact satisfies Person { id: PersonId, first: FirstName, last: LastName, email: EmailAddress }
      service CrmApi {
         operation contact(PersonId): CrmContact
      }

      // Nothing to do with people
      model Film { title: Title }
   """.trimIndent()

   val purchasing = """
      type ProductSku inherits String
      type OrderId inherits String
      type Price inherits Decimal

      model Confirmation { orderId: OrderId }
   """.trimIndent()

   fun String.errorsOf(): List<CompilationError> = this.validated().errors()

   fun List<CompilationError>.withCode(errorCode: ErrorCodes): List<CompilationError> {
      shouldHaveErrorCode(errorCode)
      return filter { it.errorCode == errorCode.errorCode }
   }

   fun String.query(): TaxiQlQuery {
      val (messages, queries) = Compiler(this, config = TestCompilerOptions.config).queriesWithErrorMessages()
      messages.errors().map { "${it.errorCode}: ${it.detailMessage}" }.shouldBeEmpty()
      return queries.single()
   }

   describe("find { Concept }") {
      it("compiles a concept as the target, and as a collection") {
         val single = "$people\nfind { Person }".query()
         single.returnType.shouldBeInstanceOf<Concept>().qualifiedName.shouldBe("Person")
         single.projectedObjectType.shouldBeNull()

         val many = "$people\nfind { Person[] }".query()
         many.returnType.shouldBeInstanceOf<ArrayType>().memberType.qualifiedName.shouldBe("Person")
      }

      it("compiles criteria that refer to members of the concept") {
         val query = "$people\nfind { Person( FirstName == 'Jane' ) }".query()
         val target = query.discoveryType!!.expression.shouldBeInstanceOf<TypeExpression>()
         target.type.qualifiedName.shouldBe("Person")
         target.constraints.shouldHaveSize(1)
      }

      it("reports criteria that refer to a type that isn't a member of the concept") {
         "$people\nfind { Person( EmailAddress == 'jane@acme.com' ) }".errorsOf()
            .withCode(ErrorCodes.CONCEPT_MEMBER_NOT_FOUND)
            .single().detailMessage.shouldContain("EmailAddress is not a member of Person")
         "$people\nfind { Person[]( EmailAddress == 'jane@acme.com' ) }".errorsOf()
            .shouldHaveErrorCode(ErrorCodes.CONCEPT_MEMBER_NOT_FOUND)
      }

      it("compiles a projection from a concept") {
         val query = "$people\nfind { Person } as { name: FirstName }".query()
         query.projectedObjectType!!.field("name").type.qualifiedName.shouldBe("FirstName")
      }

      it("14. a concept can't be a given fact") {
         """
            $people
            given { Person = 'p-1' }
            find { Film }
         """.trimIndent().errorsOf().shouldHaveErrorCode(ErrorCodes.CONCEPT_NOT_CONSTRUCTIBLE)
      }
   }

   describe("call Intent") {
      val onePurchaser = """
         $purchasing
         write intent Purchase(ProductSku): OrderId
         service PurchasingApi {
            write operation buy(ProductSku): Confirmation satisfies Purchase
         }
      """.trimIndent()

      it("25. calls the one operation that satisfies the intent") {
         val query = """
            $onePurchaser
            given { ProductSku = 'ABC-123' }
            call Purchase
         """.trimIndent().query()
         val mutation = query.mutation.shouldNotBeNull()
         mutation.service.qualifiedName.shouldBe("PurchasingApi")
         mutation.operation.name.shouldBe("buy")
         mutation.intent.shouldNotBeNull().qualifiedName.shouldBe("Purchase")
         query.returnType.qualifiedName.shouldBe("Confirmation")
      }

      it("25. calls an intent declared in an imported schema") {
         val (_, query) = onePurchaser.compiledWithQuery(
            """
            given { ProductSku = 'ABC-123' }
            call Purchase
            """.trimIndent()
         )
         query.mutation!!.operation.name.shouldBe("buy")
         query.mutation!!.intent!!.qualifiedName.shouldBe("Purchase")
      }

      it("25. projects the result of the operation") {
         val query = """
            $onePurchaser
            given { ProductSku = 'ABC-123' }
            call Purchase as {
               id: OrderId
            }
         """.trimIndent().query()
         val (projectedType, _) = query.mutation!!.projectedType.shouldNotBeNull()
         projectedType.shouldBeInstanceOf<ObjectType>().field("id").type.qualifiedName.shouldBe("OrderId")
      }

      it("25. calling Service::operation doesn't record an intent") {
         val query = """
            $onePurchaser
            given { ProductSku = 'ABC-123' }
            call PurchasingApi::buy
         """.trimIndent().query()
         query.mutation!!.intent.shouldBeNull()
      }

      it("25. QUERY_INTENT_NO_PROVIDER when no operation satisfies the intent") {
         """
            $purchasing
            write intent Purchase(ProductSku): OrderId
            given { ProductSku = 'ABC-123' }
            call Purchase
         """.trimIndent().errorsOf().shouldHaveErrorCode(ErrorCodes.QUERY_INTENT_NO_PROVIDER)
      }

      it("25. QUERY_INTENT_AMBIGUOUS when more than one operation satisfies the intent, listing them") {
         val error = """
            $onePurchaser
            service BackupPurchasingApi {
               write operation buyAgain(ProductSku): Confirmation satisfies Purchase
            }
            given { ProductSku = 'ABC-123' }
            call Purchase
         """.trimIndent().errorsOf().withCode(ErrorCodes.QUERY_INTENT_AMBIGUOUS).single()
         error.detailMessage.shouldContain("PurchasingApi::buy")
         error.detailMessage.shouldContain("BackupPurchasingApi::buyAgain")
      }

      it("25. QUERY_CALL_TARGET_NOT_INTENT when the name isn't an intent") {
         """
            $onePurchaser
            given { ProductSku = 'ABC-123' }
            call ProductSku
         """.trimIndent().errorsOf().shouldHaveErrorCode(ErrorCodes.QUERY_CALL_TARGET_NOT_INTENT)
         """
            $onePurchaser
            given { ProductSku = 'ABC-123' }
            call NotDeclaredAnywhere
         """.trimIndent().errorsOf().shouldHaveErrorCode(ErrorCodes.QUERY_CALL_TARGET_NOT_INTENT)
      }

      it("25. a service without an operation keeps its own error") {
         """
            $onePurchaser
            given { ProductSku = 'ABC-123' }
            call PurchasingApi
         """.trimIndent().errorsOf()
            .shouldContainMessage("Mutations require a reference to services and operations in the form of ServiceName::operationName. No operation name was provided")
      }

      it("25. a read intent can't be called, as its provider isn't a write operation") {
         """
            $purchasing
            read intent Quote(ProductSku): Price
            service PricingApi {
               read operation quote(ProductSku): Price satisfies Quote
            }
            given { ProductSku = 'ABC-123' }
            call Quote
         """.trimIndent().errorsOf()
            .shouldContainMessage("Call statements are only valid with write operations.  Operation PricingApi::quote is not a write operation")
      }

      it("26. find { Price } is unchanged by intents that return a Price") {
         val withoutIntents = """
            $purchasing
            service PricingApi {
               read operation quote(ProductSku): Price
            }
            find { Price }
         """.trimIndent().query()
         val withIntents = """
            $purchasing
            read intent Quote(ProductSku): Price
            service PricingApi {
               read operation quote(ProductSku): Price satisfies Quote
            }
            find { Price }
         """.trimIndent().query()
         withIntents.mutation.shouldBeNull()
         val target = withIntents.discoveryType!!.expression.shouldBeInstanceOf<TypeExpression>()
         val targetWithoutIntents = withoutIntents.discoveryType!!.expression.shouldBeInstanceOf<TypeExpression>()
         target.type.shouldBe(targetWithoutIntents.type)
         target.constraints.shouldBe(targetWithoutIntents.constraints)
      }
   }
})
