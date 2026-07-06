package lang.taxi

import com.winterbe.expekt.should
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import lang.taxi.expressions.LiteralExpression
import lang.taxi.messages.Severity
import lang.taxi.services.operations.constraints.ExpressionConstraint
import lang.taxi.services.operations.constraints.QualifierAssignment
import lang.taxi.types.declaredQualifiers
import lang.taxi.types.effectiveQualifiers
import lang.taxi.types.isQualifiedValue
import lang.taxi.types.qualifierDischarges

/**
 * Declaration-side semantics for qualified values:
 * 'qualified by' clauses, inheritance discharge, and qualifier assignments
 * in constraint blocks. (See design-notes/taxi-qualified-values.md §2, §4)
 */
class QualifiedValuesSpec : DescribeSpec({

   fun List<CompilationMessage>.errors() = filter { it.severity == Severity.ERROR }

   describe("qualified by declarations") {
      it("captures a single qualifier on a scalar type") {
         val productName = """
            type Language inherits String
            type ProductName inherits String qualified by Language
         """.compiled()
            .objectType("ProductName")
         productName.declaredQualifiers.map { it.qualifiedName }.shouldContainExactly("Language")
         productName.effectiveQualifiers.map { it.qualifiedName }.shouldContainExactly("Language")
         productName.isQualifiedValue.shouldBeTrue()
      }

      it("captures multiple qualifiers in declaration order") {
         val price = """
            type Currency inherits String
            type TaxTreatment inherits String
            type Price inherits Decimal qualified by Currency, TaxTreatment
         """.compiled()
            .objectType("Price")
         price.effectiveQualifiers.map { it.qualifiedName }.shouldContainExactly("Currency", "TaxTreatment")
      }

      it("captures qualifiers on a model") {
         val details = """
            type Language inherits String
            type ProductName inherits String qualified by Language
            model Details qualified by Language {
               name : ProductName
            }
         """.compiled()
            .objectType("Details")
         details.effectiveQualifiers.map { it.qualifiedName }.shouldContainExactly("Language")
      }

      it("a subtype inherits its supertype's qualifiers") {
         val subtype = """
            type Language inherits String
            type ProductName inherits String qualified by Language
            type FancyProductName inherits ProductName
         """.compiled()
            .objectType("FancyProductName")
         subtype.declaredQualifiers.shouldBeEmpty()
         subtype.effectiveQualifiers.map { it.qualifiedName }.shouldContainExactly("Language")
      }

      it("a subtype may add qualifiers to inherited ones") {
         val subtype = """
            type Language inherits String
            type Region inherits String
            type ProductName inherits String qualified by Language
            type RegionalProductName inherits ProductName qualified by Region
         """.compiled()
            .objectType("RegionalProductName")
         subtype.effectiveQualifiers.map { it.qualifiedName }.shouldContainExactly("Region", "Language")
      }

      it("is an error to declare the same qualifier type twice") {
         val messages = """
            type Currency inherits String
            type Price inherits Decimal qualified by Currency, Currency
         """.validated()
         messages.errors().shouldHaveSize(1)
         messages.first().detailMessage.should.contain("may not declare the same qualifier type twice: Currency")
         messages.first().detailMessage.should.contain("semantic subtypes")
      }

      it("supports semantic subtypes as distinct qualifiers") {
         val fxRate = """
            type Currency inherits String
            type BaseCurrency inherits Currency
            type QuoteCurrency inherits Currency
            type FxRate inherits Decimal qualified by BaseCurrency, QuoteCurrency
         """.compiled()
            .objectType("FxRate")
         fxRate.effectiveQualifiers.map { it.qualifiedName }.shouldContainExactly("BaseCurrency", "QuoteCurrency")
      }

      it("is an error when the qualifier type does not exist") {
         """
            type ProductName inherits String qualified by Language
         """.validated().errors().should.not.be.empty
      }

      it("an unqualified type reports no qualifiers") {
         val sku = """
            type Sku inherits String
         """.compiled().objectType("Sku")
         sku.effectiveQualifiers.shouldBeEmpty()
         sku.isQualifiedValue.shouldBeFalse()
      }
   }

   describe("inheritance discharge") {
      val taxonomy = """
         type Language inherits String
         type Region inherits String
         type ProductName inherits String qualified by Language
      """.trimIndent()

      it("discharges a qualifier bound in the inherits clause") {
         val englishName = """
            $taxonomy
            type EnglishProductName inherits ProductName(Language = 'en')
         """.compiled()
            .objectType("EnglishProductName")

         val discharge = englishName.qualifierDischarges.single()
         discharge.qualifierType.qualifiedName.shouldBe("Language")
         discharge.expression.shouldBeInstanceOf<LiteralExpression>().value.shouldBe("en")
         englishName.effectiveQualifiers.shouldBeEmpty()
         englishName.isQualifiedValue.shouldBeFalse()
      }

      it("a discharged subtype is still assignable to the qualified supertype") {
         val doc = """
            $taxonomy
            type EnglishProductName inherits ProductName(Language = 'en')
         """.compiled()
         val subtype = doc.objectType("EnglishProductName")
         val supertype = doc.objectType("ProductName")
         subtype.inheritsFrom.should.contain(supertype)
      }

      it("a subtype may discharge one qualifier and declare another") {
         val subtype = """
            $taxonomy
            type RegionalEnglishName inherits ProductName(Language = 'en') qualified by Region
         """.compiled()
            .objectType("RegionalEnglishName")
         subtype.effectiveQualifiers.map { it.qualifiedName }.shouldContainExactly("Region")
         subtype.qualifierDischarges.shouldHaveSize(1)
      }

      it("descendants of a discharged subtype see the discharge") {
         val grandchild = """
            $taxonomy
            type EnglishProductName inherits ProductName(Language = 'en')
            type BritishEnglishProductName inherits EnglishProductName
         """.compiled()
            .objectType("BritishEnglishProductName")
         grandchild.effectiveQualifiers.shouldBeEmpty()
      }

      it("is an error to discharge a qualifier the supertype does not declare") {
         val messages = """
            $taxonomy
            type Sku inherits String
            type WeirdSku inherits Sku(Language = 'en')
         """.validated()
         messages.errors().should.not.be.empty
         messages.any { it.detailMessage.contains("not a qualified type") }.shouldBe(true)
      }

      it("is an error to discharge with the wrong qualifier type") {
         val messages = """
            $taxonomy
            type RegionalName inherits ProductName(Region = 'GB')
         """.validated()
         messages.errors().should.not.be.empty
         messages.any { it.detailMessage.contains("not qualified by Region") && it.detailMessage.contains("Language") }
            .shouldBe(true)
      }

      it("is an error to place a predicate in an inherits clause") {
         val messages = """
            $taxonomy
            type EnglishProductName inherits ProductName(Language == 'en')
         """.validated()
         messages.errors().should.not.be.empty
         messages.any { it.detailMessage.contains("Only qualifier assignments") }.shouldBe(true)
      }

      it("is an error when the discharge RHS does not typecheck") {
         """
            $taxonomy
            type EnglishProductName inherits ProductName(Language = 123)
         """.validated().errors().should.not.be.empty
      }
   }

   describe("qualifier assignments on fields") {
      val taxonomy = """
         type Language inherits String
         type Region inherits String
         type Sku inherits String
         type ProductName inherits String qualified by Language
      """.trimIndent()

      it("compiles a literal assignment into a QualifierAssignment constraint") {
         val field = """
            $taxonomy
            model Product {
               name : ProductName(Language = 'en')
            }
         """.compiled()
            .objectType("Product")
            .field("name")

         val assignment = field.constraints.single().shouldBeInstanceOf<QualifierAssignment>()
         assignment.qualifierType.qualifiedName.shouldBe("Language")
         assignment.expression.shouldBeInstanceOf<LiteralExpression>().value.shouldBe("en")
      }

      it("compiles an assignment alongside a predicate constraint") {
         val field = """
            $taxonomy
            type ProductLabel inherits String qualified by Language, Region
            model Product {
               // Region is provided by the sibling, so the '== GB' predicate is
               // a resolvable constraint; Language is asserted via assignment.
               region : Region
               label : ProductLabel(Language = 'en', Region == 'GB')
            }
         """.compiled()
            .objectType("Product")
            .field("label")

         field.constraints.shouldHaveSize(2)
         field.constraints.filterIsInstance<QualifierAssignment>().shouldHaveSize(1)
         field.constraints.filterIsInstance<ExpressionConstraint>().shouldHaveSize(1)
      }

      it("compiles multiple assignments for multiple qualifiers") {
         val field = """
            type Currency inherits String
            type TaxTreatment inherits String
            type Price inherits Decimal qualified by Currency, TaxTreatment
            model Quote {
               price : Price(Currency = 'USD', TaxTreatment = 'gross')
            }
         """.compiled()
            .objectType("Quote")
            .field("price")

         val assignments = field.constraints.filterIsInstance<QualifierAssignment>()
         assignments.map { it.qualifierType.qualifiedName }.shouldContainExactly("Currency", "TaxTreatment")
      }

      it("compiles a model-level assignment at a usage site") {
         val field = """
            $taxonomy
            model Details qualified by Language {
               name : ProductName
            }
            model Product {
               englishDetails : Details(Language = 'en')
            }
         """.compiled()
            .objectType("Product")
            .field("englishDetails")

         field.constraints.single().shouldBeInstanceOf<QualifierAssignment>()
            .qualifierType.qualifiedName.shouldBe("Language")
      }

      it("applies assignments on a collection to the member type") {
         val field = """
            $taxonomy
            model Product {
               names : ProductName[](Language = 'en')
            }
         """.compiled()
            .objectType("Product")
            .field("names")
         field.constraints.single().shouldBeInstanceOf<QualifierAssignment>()
      }

      it("is an error to assign the same qualifier twice in one block") {
         val messages = """
            $taxonomy
            model Product {
               name : ProductName(Language = 'en', Language = 'de')
            }
         """.validated()
         messages.errors().should.not.be.empty
         messages.any { it.detailMessage.contains("Duplicate assignment for qualifier Language") }.shouldBe(true)
      }

      it("is an error to assign a qualifier the type does not declare") {
         val messages = """
            $taxonomy
            model Product {
               name : ProductName(Region = 'GB')
            }
         """.validated()
         messages.errors().should.not.be.empty
         messages.any {
            it.detailMessage.contains("ProductName is not qualified by Region") &&
               it.detailMessage.contains("Language")
         }.shouldBe(true)
      }

      it("is an error to assign a qualifier on an unqualified type") {
         val messages = """
            $taxonomy
            model Product {
               sku : Sku(Language = 'en')
            }
         """.validated()
         messages.errors().should.not.be.empty
         messages.any { it.detailMessage.contains("Sku is not a qualified type") }.shouldBe(true)
      }

      it("is an error when the assignment RHS does not typecheck") {
         """
            $taxonomy
            model Product {
               name : ProductName(Language = 123)
            }
         """.validated().errors().should.not.be.empty
      }

      it("assignments work against inherited qualifiers") {
         val field = """
            $taxonomy
            type FancyProductName inherits ProductName
            model Product {
               name : FancyProductName(Language = 'en')
            }
         """.compiled()
            .objectType("Product")
            .field("name")
         field.constraints.single().shouldBeInstanceOf<QualifierAssignment>()
      }

      it("is an error to re-assign a qualifier already discharged by the subtype") {
         val messages = """
            $taxonomy
            type EnglishProductName inherits ProductName(Language = 'en')
            model Product {
               name : EnglishProductName(Language = 'de')
            }
         """.validated()
         messages.errors().should.not.be.empty
         messages.any { it.detailMessage.contains("EnglishProductName is not a qualified type") }.shouldBe(true)
      }

      it("still compiles a plain constraint against a qualifier type") {
         val field = """
            $taxonomy
            model Product {
               // Language resolves from the sibling, so the '== en' predicate is
               // a resolvable constraint (not a never-resolvable qualifier).
               language : Language
               name : ProductName(Language == 'en')
            }
         """.compiled()
            .objectType("Product")
            .field("name")
         field.constraints.single().shouldBeInstanceOf<ExpressionConstraint>()
      }
   }
})
