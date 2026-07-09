package lang.taxi

import com.winterbe.expekt.should
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import lang.taxi.expressions.LiteralExpression
import lang.taxi.services.operations.constraints.ExpressionConstraint
import lang.taxi.services.operations.constraints.QualifierAssignment
import lang.taxi.types.ArgumentSelector

/**
 * Service + query semantics for qualified values
 * (design-notes/taxi-qualified-values.md §3.3, §4.1, §5).
 *
 * Covers:
 *  - operation return contracts discharging (=) or constraining (==) qualifiers
 *  - the remaining §4.1 legality checks in operation-contract scope
 *  - query find-block + projection assignments (with given-facts in scope)
 *  - the §5.2 static multi-variant projection check
 */
class QualifiedValuesQuerySpec : DescribeSpec({

   fun List<CompilationError>.shouldContainErrorContaining(substr: String) {
      if (errors().none { it.detailMessage.contains(substr) }) {
         throw AssertionError(
            "Expected an error containing \"$substr\", but the errors were:\n" +
               errors().joinToString("\n") { it.detailMessage }.ifEmpty { "(no errors)" }
         )
      }
   }

   // Shared taxonomy + the §8 producer models used across these tests.
   val taxonomy = """
      type Sku inherits String
      type Language inherits String
      type ProductName inherits String qualified by Language
      type ProductDescription inherits String qualified by Language

      type EnglishProductName inherits ProductName(Language = 'en')

      // A - monolingual, qualifier asserted at the boundary
      model CompanyAProduct qualified by Language {
         sku : Sku
         name : ProductName
         description : ProductDescription
      }

      // C - field-name convention, assignment at usage site
      model Details qualified by Language {
         name : ProductName
         description : ProductDescription
      }
      model CompanyCProduct {
         sku : Sku
         englishDetails : Details(Language = 'en')
         germanDetails : Details(Language = 'de')
      }
      model CompanyCProductMono {
         sku : Sku
         englishDetails : Details(Language = 'en')
      }

      // D - sibling discriminator, resolves from scope
      model LocalisedDetails {
         language : Language
         name : ProductName
         description : ProductDescription
      }
      model CompanyDProduct {
         sku : Sku
         details : LocalisedDetails[]
      }
   """.trimIndent()

   describe("operation return contracts (§3.3 termination by assertion)") {

      it("carries a qualifier assignment as a QualifierAssignment constraint (§8-A)") {
         val operation = """
            $taxonomy
            service ProductService {
               operation getProduct(sku : Sku) : CompanyAProduct(Language = 'en')
            }
         """.compiled().service("ProductService").operation("getProduct")

         val assignment = operation.contract!!.returnTypeConstraints
            .filterIsInstance<QualifierAssignment>().single()
         assignment.qualifierType.qualifiedName.shouldBe("Language")
         assignment.expression.shouldBeInstanceOf<LiteralExpression>().value.shouldBe("en")
      }

      it("supports an origin expression alongside an assignment") {
         val operation = """
            $taxonomy
            service ProductService {
               operation getProduct(sku : Sku) : CompanyAProduct(from sku, Language = 'en')
            }
         """.compiled().service("ProductService").operation("getProduct")

         val constraints = operation.contract!!.returnTypeConstraints
         constraints.filterIsInstance<QualifierAssignment>().single()
            .qualifierType.qualifiedName.shouldBe("Language")
         // The 'from sku' origin constraint is still present
         constraints.any { it !is QualifierAssignment }.shouldBe(true)
      }

      it("supports a predicate alongside an assignment") {
         val operation = """
            $taxonomy
            service ProductService {
               operation getProduct(sku : Sku) : CompanyAProduct(Language = 'en', Sku == sku)
            }
         """.compiled().service("ProductService").operation("getProduct")

         val constraints = operation.contract!!.returnTypeConstraints
         constraints.filterIsInstance<QualifierAssignment>().shouldHaveSize(1)
         constraints.filterIsInstance<ExpressionConstraint>().shouldHaveSize(1)
      }

      it("is an error to assign a qualifier the return type does not declare") {
         """
            $taxonomy
            service ProductService {
               operation getSku() : Sku(Language = 'en')
            }
         """.validated().shouldContainErrorContaining("Sku is not a qualified type")
      }

      it("is an error to assign the same qualifier twice in one contract") {
         """
            $taxonomy
            service ProductService {
               operation getProduct(sku : Sku) : CompanyAProduct(Language = 'en', Language = 'de')
            }
         """.validated().shouldContainErrorContaining("Duplicate assignment for qualifier Language")
      }

      it("is an error when the assignment RHS does not typecheck") {
         """
            $taxonomy
            service ProductService {
               operation getProduct(sku : Sku) : CompanyAProduct(Language = 123)
            }
         """.validated().errors().should.not.be.empty
      }

      it("is an error to re-assert a qualifier already discharged by the subtype") {
         """
            $taxonomy
            service ProductService {
               operation getName() : EnglishProductName(Language = 'de')
            }
         """.validated().shouldContainErrorContaining("EnglishProductName is not a qualified type")
      }
   }

   describe("== on qualifiers in return contracts (§4.1)") {

      it("is an error to constrain (==) a never-resolvable qualifier, suggesting =") {
         val messages = """
            $taxonomy
            service ProductService {
               operation getProduct(sku : Sku) : CompanyAProduct(Language == 'en')
            }
         """.validated()
         val error = messages.errors().single { it.detailMessage.contains("Language == ...") }
         error.detailMessage.shouldContain("can never be satisfied")
         error.detailMessage.shouldContain("Use an assignment (Language = ...)")
      }

      it("still compiles a == constraint against a field-based type (regression)") {
         val operation = """
            type Amount inherits Decimal
            type Currency inherits String
            model Money {
               amount : Amount
               currency : Currency
            }
            service MoneyService {
               operation getMoney() : Money(Currency == 'GBP')
            }
         """.compiled().service("MoneyService").operation("getMoney")
         operation.contract!!.returnTypeConstraints
            .filterIsInstance<ExpressionConstraint>().shouldHaveSize(1)
      }
   }

   describe("assigning and testing the same qualifier in one block (§4.1)") {

      it("is an error in an operation return contract") {
         """
            $taxonomy
            service ProductService {
               operation getName() : ProductName(Language = 'en', Language == 'en')
            }
         """.validated().shouldContainErrorContaining("which is assigned (=) in the same block")
      }

      it("is an error in a model field") {
         """
            $taxonomy
            model Product {
               name : ProductName(Language = 'en', Language == 'en')
            }
         """.validated().shouldContainErrorContaining("which is assigned (=) in the same block")
      }

      it("catches the assigned qualifier when it is referenced inside a function call") {
         // The reference to the assigned qualifier is nested inside a function
         // call (`lowerCase(Language)`), not at the top of the predicate. The
         // check must walk into the function's arguments to find it.
         """
            $taxonomy
            declare function lowerCase(String):String
            model Product {
               name : ProductName(Language = 'en', lowerCase(Language) == 'en')
            }
         """.validated().shouldContainErrorContaining("which is assigned (=) in the same block")
      }
   }

   describe("map value qualifiers in operation signatures (Phase 5, item 6)") {
      it("reports a clear error rather than silently dropping the qualifier") {
         """
            $taxonomy
            service ProductService {
               operation getNames() : Map<Language, ProductName>
            }
         """.validated().shouldContainErrorContaining("is not supported in an operation signature yet")
      }
   }

   describe("query find-block assignments (query-scope termination)") {
      it("compiles an assignment in the find-block constraint") {
         val (_, query) = taxonomy.compiledWithQuery("find { CompanyAProduct[](Language = 'en') }")
         val assignment = query.typesToFind.single().constraints
            .filterIsInstance<QualifierAssignment>().single()
         assignment.qualifierType.qualifiedName.shouldBe("Language")
         assignment.expression.shouldBeInstanceOf<LiteralExpression>().value.shouldBe("en")
      }
   }

   describe("query projection assignments (§5.4)") {

      it("resolves a given-fact referenced in an assignment RHS (case 4)") {
         val (_, query) = taxonomy.compiledWithQuery(
            """
            given { lang : Language = 'de' }
            find { CompanyAProduct[] } as {
               name : ProductName(Language = lang)
            }
            """.trimIndent()
         )
         val assignment = query.projectedObjectType!!.field("name")
            .constraints.filterIsInstance<QualifierAssignment>().single()
         // The RHS resolves to the given-fact, exposed as an argument in scope.
         assignment.expression.shouldBeInstanceOf<ArgumentSelector>()
            .scope.name.shouldBe("lang")
      }

      it("compiles §5.1 constraints in a projection (regression)") {
         val (_, query) = taxonomy.compiledWithQuery(
            """
            find { CompanyDProduct[] } as {
               name : ProductName(Language == 'en')
               germanName : ProductName(Language == 'de')
            }
            """.trimIndent()
         )
         query.projectedObjectType!!.field("name")
            .constraints.filterIsInstance<ExpressionConstraint>().shouldHaveSize(1)
         query.projectedObjectType!!.field("germanName")
            .constraints.filterIsInstance<ExpressionConstraint>().shouldHaveSize(1)
      }

      it("compiles an unconstrained qualified leaf against a single-variant source (no tier-4)") {
         val (_, query) = taxonomy.compiledWithQuery(
            """
            find { CompanyAProduct[] } as {
               name : ProductName
            }
            """.trimIndent()
         )
         // Undischarged qualified leaves are legal in projections - the qualifier
         // rides as a runtime fact.
         query.projectedObjectType!!.field("name").constraints.shouldBeEmpty()
      }

      it("is an error to re-assign a qualifier that resolves from a sibling in the body") {
         val exception = taxonomy.compiledWithQueryProducingCompilationException(
            """
            find { CompanyDProduct[] } as {
               language : Language
               name : ProductName(Language = 'en')
            }
            """.trimIndent()
         )
         exception.errors.shouldContainErrorContaining(
            "already resolves from sibling field 'language'"
         )
      }

      it("compiles the §8 normalizing query (minus §5.3 grouping)") {
         val (_, query) = taxonomy.compiledWithQuery(
            """
            find { CompanyDProduct[] } as {
               sku : Sku
               names : ProductName[]
               englishDescription : ProductDescription(Language == 'en')
            }
            """.trimIndent()
         )
         query.projectedObjectType!!.field("names")
         query.projectedObjectType!!.field("englishDescription")
      }
   }

   describe("static multi-variant projection check (§5.2)") {

      it("is an error to project a singular target from a statically multi-variant source") {
         val exception = taxonomy.compiledWithQueryProducingCompilationException(
            """
            find { CompanyCProduct[] } as {
               name : ProductName
            }
            """.trimIndent()
         )
         val error = exception.errors.errors().single { it.detailMessage.contains("Ambiguous projection") }
         error.detailMessage.shouldContain("distinct Language values")
         error.detailMessage.shouldContain("en")
         error.detailMessage.shouldContain("de")
      }

      it("also fires for two discharged subtypes") {
         val exception = """
            $taxonomy
            type GermanProductName inherits ProductName(Language = 'de')
            model TwoVariants {
               sku : Sku
               englishName : EnglishProductName
               germanName : GermanProductName
            }
         """.trimIndent().compiledWithQueryProducingCompilationException(
            """
            find { TwoVariants[] } as {
               name : ProductName
            }
            """.trimIndent()
         )
         exception.errors.shouldContainErrorContaining("Ambiguous projection")
      }

      it("compiles when the target is a collection (gathers all variants)") {
         taxonomy.compiledWithQuery(
            """
            find { CompanyCProduct[] } as {
               name : ProductName[]
            }
            """.trimIndent()
         )
      }

      it("compiles when the target is constrained") {
         taxonomy.compiledWithQuery(
            """
            find { CompanyCProduct[] } as {
               name : ProductName(Language == 'en')
            }
            """.trimIndent()
         )
      }

      it("compiles when the source holds only one static variant") {
         taxonomy.compiledWithQuery(
            """
            find { CompanyCProductMono[] } as {
               name : ProductName
            }
            """.trimIndent()
         )
      }

      it("compiles a singular target from a sibling-discriminated (runtime-variant) source") {
         // CompanyDProduct's variants are data-driven, not static literals, so §5.2
         // does not fire - runtime handles multiplicity.
         taxonomy.compiledWithQuery(
            """
            find { CompanyDProduct[] } as {
               name : ProductName
            }
            """.trimIndent()
         )
      }
   }
})
