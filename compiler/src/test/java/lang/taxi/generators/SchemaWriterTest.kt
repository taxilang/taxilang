package lang.taxi.generators

import io.kotest.assertions.withClue

import com.winterbe.expekt.should
import lang.taxi.Compiler
import lang.taxi.messages.Severity
import lang.taxi.testing.TestHelpers
import lang.taxi.testing.shouldCompileTheSameAs
import org.junit.jupiter.api.Test
import kotlin.test.fail

// Note - this is also more heavily tested via the Kotlin to Taxi projects.
class SchemaWriterTest {
   @Test
   fun generatesAnnotationsOnFields() {
      val src = Compiler(
         """
         model Person {
            @Id
            firstName : String
         }
      """.trimIndent()
      ).compile()
      val generated = SchemaWriter().generateSchemas(listOf(src))[0]
      val expected = """model Person {
      @Id firstName : String
   }"""
      generated.trimNewLines().should.equal(expected.trimNewLines())
   }

   @Test
   fun `types without namespace do not generate namespace declaration`() {
      val src = Compiler("""type Person""".trimIndent()).compile()
      val generated = SchemaWriter().generateSchemas(listOf(src))[0]
      val expected = """type Person"""
      generated.trimNewLines().should.equal(expected.trimNewLines())
   }

   @Test
   fun `types with namespace generate namespace declaration`() {
      val src = Compiler(
         """namespace foo {
type Person
}""".trimIndent()
      ).compile()
      val generated = SchemaWriter().generateSchemas(listOf(src))[0]
      val expected = """namespace foo {
type Person
}"""
      generated.trimNewLines().should.equal(expected.trimNewLines())
   }

   @Test
   fun outputsFormatsOnTypes() {
      val src = Compiler(
         """
         type DateOfBirth inherits Date
         type TimeOfBirth inherits Time
         type BirthTimestamp inherits Instant
         type WeightInGrams inherits Decimal
         type WeightInOunces inherits Decimal
         type OuncesToGramsMultiplier inherits Decimal
         model Person {
            @Format( "dd-mm-yyyy" )
            birthDate : DateOfBirth
            @Format( "hh:mm:ss" )
            timeOfBirth : TimeOfBirth
            startupTime : BirthTimestamp by this.birthDate + this.timeOfBirth
            weightInGrams : WeightInGrams by xpath("/foo")
            weightInOunces : WeightInOunces by WeightInGrams * OuncesToGramsMultiplier
         }
      """.trimIndent()
      ).compile()
      val generated = SchemaWriter().generateSchemas(listOf(src))[0]
      val expected = """type DateOfBirth inherits Date
type TimeOfBirth inherits Time
type BirthTimestamp inherits Instant
type WeightInGrams inherits Decimal
type WeightInOunces inherits Decimal
type OuncesToGramsMultiplier inherits Decimal

model Person {
   @Format( "dd-mm-yyyy" )
   birthDate : DateOfBirth
   @Format( "hh:mm:ss" )
   timeOfBirth : TimeOfBirth
   startupTime : BirthTimestamp  by this.birthDate + this.timeOfBirth
   weightInGrams : WeightInGrams  by xpath("/foo")
   weightInOunces : WeightInOunces  by WeightInGrams * OuncesToGramsMultiplier
}
"""
      generated.shouldCompileTheSameAs(expected)
   }

//   @Test
//   fun `outputs default values`() {
//      val src = Compiler(
//         """
//         type StringField inherits String
//         type NumberField inherits Int
//         model Thing {
//            stringThing : StringField  = "foo"
//            numberThing : NumberField = 2
//         }
//      """.trimIndent()
//      ).compile()
//      val generated = SchemaWriter().generateSchemas(listOf(src))[0]
//      val expected = """
//         type StringField inherits String
//
//         type NumberField inherits Int
//
//         model Thing {
//            stringThing : StringField  by default("foo")
//            numberThing : NumberField  by default(2)
//         }
//      """
//      generated.trimNewLines().should.equal(expected.trimNewLines())
//      generated.shouldCompile()
//   }


   @Test
   fun `outputs multiple formats`() {
      val src = """type TransactionEventDateTime inherits Instant
            model Order {
                @Format( "yyyy-MM-dd'T'HH:mm:ss.SSSSSSS")
                @Format("yyyy-MM-dd'T'HH:mm:ss.SSS")
                orderDateTime : TransactionEventDateTime
            }"""
      val schema = Compiler(src).compile()
      val generated = SchemaWriter().generateSchemas(listOf(schema))[0]
      val expected = """
         type TransactionEventDateTime inherits Instant

         model Order {
            @Format( "yyyy-MM-dd'T'HH:mm:ss.SSSSSSS")
            @Format( "yyyy-MM-dd'T'HH:mm:ss.SSS" )
            orderDateTime : TransactionEventDateTime
         }
      """.trimIndent()
      generated.shouldCompileTheSameAs(expected)
   }

   @Test
   fun `outputs multiple formats with offset`() {
      val src = """type TransactionEventDateTime inherits Instant
            model Order {
                @Format("yyyy-MM-dd'T'HH:mm:ss.SSSSSSS")
                 @Format( value = "yyyy-MM-dd'T'HH:mm:ss.SSS", offset = 60)
                orderDateTime : TransactionEventDateTime
            }"""
      val schema = Compiler(src).compile()
      val generated = SchemaWriter().generateSchemas(listOf(schema))[0]
      val expected = """type TransactionEventDateTime inherits Instant
      model Order {
         @Format( "yyyy-MM-dd'T'HH:mm:ss.SSSSSSS")
          @Format(value = "yyyy-MM-dd'T'HH:mm:ss.SSS", offset = 60 )
         orderDateTime : TransactionEventDateTime
      }""".trimIndent()
      generated.shouldCompileTheSameAs(expected)
   }

   @Test
   fun `outputs coalesce statements`() {
      val generated = """

               type Qty inherits Decimal
               type QtyHit inherits Decimal
               type QtyFill inherits Decimal
               type SomeQty inherits Decimal
               type SomeAnotherQty inherits SomeQty

               model Foo {
                  qty1: Qty
                  qty2: QtyHit
                  field1: SomeAnotherQty by coalesce(this.qty1, this.qty2)
               }

            """.trimIndent()
         .compileAndRegenerateSource()

      val expected = """
        type Qty inherits Decimal

type QtyHit inherits Decimal

type QtyFill inherits Decimal

type SomeQty inherits Decimal

type SomeAnotherQty inherits SomeQty

model Foo {
   qty1 : Qty
   qty2 : QtyHit
   field1 : SomeAnotherQty  by coalesce(this.qty1, this.qty2)
}

      """.trimIndent()
      generated.trimNewLines().should.equal(expected.trimNewLines())
      generated.shouldCompile()
   }

   @Test
   fun `outputs complex when statements statements`() {
      val generated = """
               model ComplexWhen {
            trader: String
            status: String
            initialQuantity: Decimal
            leavesQuantity: Decimal
            quantityStatus: String by when {
                this.initialQuantity == this.leavesQuantity -> "ZeroFill"
                this.trader == "Marty" || this.status == "Pending" -> "ZeroFill"
                this.leavesQuantity > 0 && this.leavesQuantity < this.initialQuantity -> "PartialFill"
                this.leavesQuantity > 0 && this.leavesQuantity < this.initialQuantity || this.trader == "Marty" || this.status == "Pending"  -> "FullyFilled"
                this.leavesQuantity == null && this.initialQuantity != null -> this.trader
                else -> "CompleteFill"
            }
         }
            """.trimIndent()
         .compileAndRegenerateSource()

      val expected = """
        model ComplexWhen {
            trader : String
            status : String
            initialQuantity : Decimal
            leavesQuantity : Decimal
            quantityStatus : String  by when {
                this.initialQuantity == this.leavesQuantity -> "ZeroFill"
                this.trader == "Marty" || this.status == "Pending" -> "ZeroFill"
                this.leavesQuantity > 0 && this.leavesQuantity < this.initialQuantity -> "PartialFill"
                this.leavesQuantity > 0 && this.leavesQuantity < this.initialQuantity || this.trader == "Marty" || this.status == "Pending" -> "FullyFilled"
                this.leavesQuantity == null && this.initialQuantity != null -> this.trader
                else -> "CompleteFill"
            }
         }
      """.trimIndent()
      generated.shouldCompileTheSameAs(expected)
   }

   @Test
   fun outputsFormatsOnNullableTypes() {
      val src = Compiler(
         """
         type DateOfBirth inherits Date
         type TimeOfBirth inherits Time
         type BirthTimestamp inherits Instant
         type WeightInGrams inherits Decimal
         type WeightInOunces inherits Decimal
         type OuncesToGramsMultiplier inherits Decimal
         model Person {
            @Format ("dd-mm-yyyy")
            birthDate : DateOfBirth?

            @Format("hh:mm:ss" )
            timeOfBirth : TimeOfBirth?

            startupTime : BirthTimestamp? by (this.birthDate + this.timeOfBirth)
            weightInGrams : WeightInGrams? by xpath("/foo")
            weightInOunces : WeightInOunces? by (WeightInGrams * OuncesToGramsMultiplier)
         }
      """.trimIndent()
      ).compile()
      val generated = SchemaWriter().generateSchemas(listOf(src))[0]
      val expected = """type DateOfBirth inherits Date
type TimeOfBirth inherits Time
type BirthTimestamp inherits Instant
type WeightInGrams inherits Decimal
type WeightInOunces inherits Decimal
type OuncesToGramsMultiplier inherits Decimal

model Person {
   @taxi.stdlib.Format(value = "dd-mm-yyyy" )
   birthDate : DateOfBirth?

   @taxi.stdlib.Format(value = "hh:mm:ss" )
   timeOfBirth : TimeOfBirth?
   startupTime : BirthTimestamp?  by this.birthDate + this.timeOfBirth
   weightInGrams : WeightInGrams?  by xpath("/foo")
   weightInOunces : WeightInOunces?  by WeightInGrams * OuncesToGramsMultiplier
}
"""
      generated.shouldCompileTheSameAs(expected)
//      generated.trimNewLines().should.equal(expected.trimNewLines())
//      generated.shouldCompile()
   }

   @Test
   fun `outputs annotation on model`() {
      val src = Compiler(
         """
         annotation Generated {
            name : String
         }

         @Generated(name = "Compiler")
         model Person {
            firstName : String
         }
      """.trimIndent()
      ).compile()
      val generated = SchemaWriter().generateSchemas(listOf(src))[0]
      val expected = """
annotation Generated {
   name : lang.taxi.String
}

@Generated(name = "Compiler")
model Person {
   firstName : String
}
"""
      generated.shouldCompileTheSameAs(expected)
   }

   @Test
   fun `outputs annotation types`() {
      val source = Compiler("""
         @MyAnnotation
         annotation GeneratedSource {
            @MyFieldAnnotation
            generatorName : String
            anotherField : String?
         }
      """).compile()
      val generated = SchemaWriter().generateSchemas(listOf(source))[0]
      generated.shouldCompile()
      val expected = """
@MyAnnotation
annotation GeneratedSource {
   @MyFieldAnnotation
   generatorName : lang.taxi.String
   anotherField : lang.taxi.String?
}
""".trimIndent()
      generated.trimNewLines().should.equal(expected.trimNewLines())
   }

   @Test
   fun `outputs complex when statements statements under a namespace`() {
      val generated = """
            namespace test {
               model ComplexWhen {
               trader: String
               status: String
               initialQuantity: Decimal
               leavesQuantity: Decimal
               quantityStatus: String by when {
                   this.initialQuantity == this.leavesQuantity -> "ZeroFill"
                   this.trader == "Marty" || this.status == "Pending" -> "ZeroFill"
                   this.leavesQuantity > 0 && this.leavesQuantity < this.initialQuantity -> "PartialFill"
                   this.leavesQuantity > 0 && this.leavesQuantity < this.initialQuantity || this.trader == "Marty" || this.status == "Pending"  -> "FullyFilled"
                   this.leavesQuantity == null && this.initialQuantity != null -> this.trader
                   else -> "CompleteFill"
               }
            }
         }
            """.trimIndent()
         .compileAndRegenerateSource()

      val expected = """
         namespace test {
           model ComplexWhen {
               trader : String
               status : String
               initialQuantity : Decimal
               leavesQuantity : Decimal
               quantityStatus : String  by when {
                   this.initialQuantity == this.leavesQuantity -> "ZeroFill"
                   this.trader == "Marty" || this.status == "Pending" -> "ZeroFill"
                   this.leavesQuantity > 0 && this.leavesQuantity < this.initialQuantity -> "PartialFill"
                   this.leavesQuantity > 0 && this.leavesQuantity < this.initialQuantity || this.trader == "Marty" || this.status == "Pending" -> "FullyFilled"
                   this.leavesQuantity == null && this.initialQuantity != null -> this.trader
                   else -> "CompleteFill"
               }
            }
         }
      """.trimIndent()
      generated.shouldCompileTheSameAs(expected)
   }

   @Test
   fun `outputs concepts, relationships and restrictions`() {
      val upstream = """
         namespace fbc {
            type Isin inherits String
            type SecurityName inherits String
            type LegalEntityId inherits String
            type LegalEntityName inherits String

            concept Security { Isin, SecurityName }
            concept Issuer   { LegalEntityId, LegalEntityName }
            [[ The issuer of a security ]]
            relationship hasIssuer: Security -> Issuer?
         }
      """.trimIndent()
      val downstream = """
         import fbc.Security
         import fbc.Issuer
         import fbc.hasIssuer
         namespace sec {
            type CreditRating inherits String
            type CouponRate inherits Decimal
            type MaturityDate inherits Date
            type Price inherits Decimal
            type PhoneNumber inherits String

            [[ An issuer with a credit rating ]]
            @Rated
            concept BondIssuer inherits Issuer { CreditRating }
            concept Bond inherits Security {
               [[ The annual coupon ]]
               CouponRate,
               MaturityDate?,
               PhoneNumber[],
               hasIssuer -> BondIssuer
            }

            model RefDataIssuer satisfies BondIssuer { id: fbc.LegalEntityId, name: fbc.LegalEntityName, rating: CreditRating }
            model RefDataBond satisfies Bond, hasIssuer {
               isin:     fbc.Isin
               name:     fbc.SecurityName
               coupon:   CouponRate
               maturity: MaturityDate
               phones:   PhoneNumber[]
               issuer:   RefDataIssuer
            }
            model PricedBond satisfies Bond {
               isin: fbc.Isin, name: fbc.SecurityName, coupon: CouponRate, maturity: MaturityDate, phones: PhoneNumber[], price: Price
            }
            model LegacyIssuance satisfies hasIssuer {
               isin: fbc.Isin, name: fbc.SecurityName, issuerId: fbc.LegalEntityId, issuerName: fbc.LegalEntityName
            }
         }
      """.trimIndent()
      val schema = Compiler.forStrings(upstream, downstream).compile()
      // A relationship from another namespace is written with its qualified name, so needs no import
      val generated = SchemaWriter().generateSchemas(listOf(schema), SchemaWriter.ImportLocation.WriteImportsInline)
      generated.single { it.contains("namespace sec") }.should.contain("fbc.hasIssuer -> BondIssuer")
      TestHelpers.expectToCompileTheSame(generated, listOf(upstream, downstream))
   }

   @Test
   fun `outputs field bindings`() {
      val source = """
         type FirstName inherits String
         type LastName inherits String
         type DateOfBirth inherits Date
         type EmailAddress inherits String
         type PhoneNumber inherits String
         type LegalEntityName inherits String

         concept Person { FirstName, LastName, DateOfBirth, EmailAddress?, PhoneNumber[] }
         concept LegalEntity { LegalEntityName }
         relationship worksFor: Person -> LegalEntity?
         relationship banksWith: Person -> LegalEntity[]

         model Employer satisfies LegalEntity { name: LegalEntityName }

         model Contact satisfies Person, worksFor, banksWith {
            first: FirstName
            last: LastName
            dob: DateOfBirth
            primary: EmailAddress satisfies Person::EmailAddress
            secondary: EmailAddress
            phones: PhoneNumber[]
            employer: Employer? satisfies worksFor
            banks: Employer[] satisfies banksWith
         }
      """.trimIndent()
      val generated = source.compileAndRegenerateSource()
      generated.shouldCompileTheSameAs(source)
      generated.should.contain("satisfies Person::EmailAddress")
   }

   @Test
   fun `outputs intents and the operations that satisfy them`() {
      val source = """
         type ProductSku inherits String
         type CustomerId inherits String
         type Quantity inherits Int
         type OrderId inherits String

         concept ProductRequest { ProductSku, CustomerId, Quantity }
         concept PurchaseConfirmation { OrderId, ProductSku, Quantity }

         [[ Purchase a product on behalf of a customer. ]]
         write intent Purchase(request: ProductRequest): PurchaseConfirmation( ProductSku == request::ProductSku )
         intent LookupOrder(OrderId): PurchaseConfirmation
         intent Ping()

         parameter model PurchaseOrder { sku: ProductSku, customer: CustomerId }
         model PurchaseResponse satisfies PurchaseConfirmation { id: OrderId, sku: ProductSku, quantity: Quantity }

         service PurchasingApi {
            write operation doPurchase(PurchaseOrder, Quantity): PurchaseResponse satisfies Purchase
            @UncheckedContract(reason = "Looked up by id")
            operation lookup(OrderId): PurchaseResponse satisfies LookupOrder
         }
      """.trimIndent()
      val generated = source.compileAndRegenerateSource()
      generated.shouldCompileTheSameAs(source)
   }

   @Test
   fun `keeps blank lines inside docs that span several lines`() {
      val source = """
         namespace acme {
            [[
            bond

            A tradable debt instrument.

            Also known as: fixed income security
            ]]
            concept Bond {
               [[
               The coupon.

               Paid annually.
               ]]
               CouponRate
            }

            [[
            A rate.

            As a decimal.
            ]]
            type CouponRate inherits Decimal

            [[
            Currencies.

            ISO 4217.
            ]]
            enum Currency {
               [[
               Pound sterling.

               The UK's currency.
               ]]
               GBP
            }

            [[
            The issuer.

            Optional.
            ]]
            relationship hasIssuer: Bond -> Bond?
         }
      """.trimIndent()
      val schema = Compiler(source).compile()
      schema.concept("acme.Bond").typeDoc.should.equal("bond\n\nA tradable debt instrument.\n\nAlso known as: fixed income security")

      val generated = SchemaWriter().generateSchemas(listOf(schema))[0]
      val regenerated = Compiler(generated).compile()
      regenerated.concept("acme.Bond").typeDoc.should.equal(schema.concept("acme.Bond").typeDoc)
      regenerated.concept("acme.Bond").members.single().typeDoc.should.equal("The coupon.\n\nPaid annually.")
      regenerated.objectType("acme.CouponRate").typeDoc.should.equal("A rate.\n\nAs a decimal.")
      regenerated.enumType("acme.Currency").ofName("GBP").typeDoc.should.equal("Pound sterling.\n\nThe UK's currency.")
      regenerated.relationship("acme.hasIssuer").typeDoc.should.equal("The issuer.\n\nOptional.")
      generated.shouldCompileTheSameAs(source)
   }

   @Test
   fun `keeps indentation inside docs, so Markdown code blocks survive`() {
      val docs = "Builds a bond.\n\nFor example:\n\n    val bond = Bond()\n      .withCoupon(5)\n\nThat's all."
      val source = """
         namespace acme {
            [[
            Builds a bond.

            For example:

                val bond = Bond()
                  .withCoupon(5)

            That's all.
            ]]
            concept Bond {
               [[
               The coupon.

                   coupon = 5
               ]]
               CouponRate
            }

            type CouponRate inherits Decimal
         }
      """.trimIndent()
      val schema = Compiler(source).compile()
      schema.concept("acme.Bond").typeDoc.should.equal(docs)

      SchemaWriter().generateTaxi(schema.concept("acme.Bond")).should.contain("\n    val bond = Bond()\n      .withCoupon(5)\n")
      val regenerated = Compiler(SchemaWriter().generateSchemas(listOf(schema))[0]).compile()
      regenerated.concept("acme.Bond").typeDoc.should.equal(docs)
      regenerated.concept("acme.Bond").members.single().typeDoc.should.equal("The coupon.\n\n    coupon = 5")
   }

   @Test
   fun `keeps lenient on enums`() {
      val source = """
         namespace acme {
            lenient enum Country { US, GB }
            lenient enum CountryName {
               UnitedKingdom("United Kingdom") synonym of Country.GB
            }
            enum Strict { A }
         }
      """.trimIndent()
      val regenerated = Compiler(source.compileAndRegenerateSource()).compile()
      regenerated.enumType("acme.Country").isLenient.should.be.`true`
      regenerated.enumType("acme.CountryName").isLenient.should.be.`true`
      regenerated.enumType("acme.Strict").isLenient.should.be.`false`
   }

   @Test
   fun `keeps lenient on an enum that inherits another`() {
      val source = """
         namespace acme {
            enum Country { US, GB }
            lenient enum CountryCode inherits Country
         }
      """.trimIndent()
      val regenerated = Compiler(source.compileAndRegenerateSource()).compile()
      regenerated.enumType("acme.CountryCode").isLenient.should.be.`true`
   }

   @Test
   fun `quotes annotation strings so that quotes, line breaks and backslashes inside them survive`() {
      // Taxi strings don't process backslash escapes, so the writer chooses the quotes from the content.
      // Each source holds the value written the only way Taxi can read it back.
      val q3 = "\"\"\""
      val sourcesByValue = mapOf(
         "no quotes" to "\"no quotes\"",
         "has \"double\" quotes" to "'has \"double\" quotes'",
         "has 'single' quotes" to "\"has 'single' quotes\"",
         "FROM \"Billing\".invoices WHERE status = 'P'" to "${q3}FROM \"Billing\".invoices WHERE status = 'P'$q3",
         "SELECT *\nFROM invoices" to "${q3}SELECT *\nFROM invoices$q3",
         "C:\\data\\" to "${q3}C:\\data\\$q3",
      )
      sourcesByValue.forEach { (value, literal) ->
         val source = """
            annotation Sql { sql : String }
            @Sql(sql = $literal)
            type Query inherits String
         """.trimIndent()
         Compiler(source).compile().type("Query").annotations.single().parameters["sql"].should.equal(value)
         val regenerated = Compiler(source.compileAndRegenerateSource()).compile()
         regenerated.type("Query").annotations.single().parameters["sql"].should.equal(value)
      }
   }

   @Test
   fun `keeps multi-line strings exactly as they were, wherever they're written`() {
      // A line break puts the rest of the value on lines of its own, which neither indentation nor margin trimming
      // may touch: here, a leading `|`, leading spaces and a trailing space
      val q3 = "\"\"\""
      val value = "SELECT *\n|  FROM invoices\n    WHERE status = 'P' "
      val source = """
         namespace acme {
            annotation Sql { sql : String }
            @Sql(sql = $q3$value$q3)
            type Query inherits String
            @Sql(sql = $q3$value$q3)
            model Invoice {
               @Sql(sql = $q3$value$q3)
               id : Query
            }
            enum Status {
               @Sql(sql = $q3$value$q3)
               Paid
            }
            service Billing {
               @Sql(sql = $q3$value$q3)
               operation invoices() : Invoice[]
            }
         }
      """.trimIndent()
      val original = Compiler(source).compile()
      original.type("acme.Query").annotations.single().parameters["sql"].should.equal(value)

      val regenerated = Compiler(SchemaWriter().generateSchemas(listOf(original)).single()).compile()
      mapOf(
         "type" to regenerated.type("acme.Query").annotations,
         "model" to regenerated.objectType("acme.Invoice").annotations,
         "field" to regenerated.objectType("acme.Invoice").field("id").annotations,
         "enum value" to regenerated.enumType("acme.Status").ofName("Paid").annotations,
         "operation" to regenerated.service("acme.Billing").operation("invoices").annotations,
      ).forEach { (on, annotations) ->
         withClue("on a $on") { annotations.single().parameters["sql"].should.equal(value) }
      }
   }

   @Test
   fun `quotes enum values so that any quotes inside them survive`() {
      val source = """
         enum Country {
            CotedIvoire("Côte d'Ivoire"),
            Quoted('a "quoted" value')
         }
      """.trimIndent()
      val regenerated = Compiler(source.compileAndRegenerateSource()).compile()
      regenerated.enumType("Country").ofName("CotedIvoire").value.should.equal("Côte d'Ivoire")
      regenerated.enumType("Country").ofName("Quoted").value.should.equal("a \"quoted\" value")
   }

}


private fun String.shouldCompile() {
   val errors = Compiler(this).validate()
      .filter { it.severity == Severity.ERROR }
   if (errors.isNotEmpty()) {
      fail("Expected source to compile, but found ${errors.size} compilation errors: \n ${errors.joinToString("\n") { it.detailMessage }}")
   }
}

private fun String.compileAndRegenerateSource(): String {
   val schema = Compiler(this).compile()
   return SchemaWriter().generateSchemas(listOf(schema))[0]
}


fun String.trimNewLines(): String {
   return this
      .lines()
      .map { it.trim() }
      .filter { it.isNotEmpty() }
      .joinToString("")
}
