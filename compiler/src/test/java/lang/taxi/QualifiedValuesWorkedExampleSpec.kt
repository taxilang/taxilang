package lang.taxi

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import lang.taxi.generators.SchemaWriter
import lang.taxi.services.operations.constraints.QualifierAssignment
import lang.taxi.testing.shouldCompileTheSameAs

/**
 * End-to-end round-trip of the design's §8 worked example (five producer
 * variations, one taxonomy) through the SchemaWriter
 * (design-notes/taxi-qualified-values.md §8; Phase 6 of the implementation plan).
 *
 * Case E (design §8-E) relies on a generic container model (`LocalisedValue<T>`),
 * which Taxi does not support (see the plan's "Known limitations"). It is replaced
 * here by a concrete `LocalisedProductName` model that exercises the same
 * sibling-scoping pattern (a `language` sibling discharges the `ProductName`
 * qualifier - identical resolution to case D).
 */
class QualifiedValuesWorkedExampleSpec : DescribeSpec({

   // The §8 taxonomy + producer variations A-D, and the non-generic case-E stand-in,
   // as one document (verbatim from the design where the type system permits).
   val workedExample = """
      type Sku inherits String
      type Language inherits String
      type ProductName inherits String qualified by Language
      type ProductDescription inherits String qualified by Language

      // A - monolingual, implicit (qualifier asserted at the boundary)
      model CompanyAProduct qualified by Language {
         sku : Sku
         name : ProductName
         description : ProductDescription
      }

      // B - map keyed by language (implicit `key` binder, explicit binding)
      model CompanyBProduct {
         sku : Sku
         name : Map<Language, ProductName(Language = key)>
         description : Map<Language, ProductDescription(Language = key)>
      }

      // C - field-name convention (assignment at usage site)
      model Details qualified by Language {
         name : ProductName
         description : ProductDescription
      }
      model CompanyCProduct {
         sku : Sku
         englishDetails : Details(Language = 'en')
         germanDetails : Details(Language = 'de')
      }

      // D - sibling discriminator (scoping resolves; zero syntax)
      model LocalisedDetails {
         language : Language
         name : ProductName
         description : ProductDescription
      }
      model CompanyDProduct {
         sku : Sku
         details : LocalisedDetails[]
      }

      // E (non-generic stand-in - see class doc): generic models are unsupported,
      // so a concrete LocalisedProductName replaces LocalisedValue<ProductName>.
      // Same sibling-scoping as case D.
      model LocalisedProductName {
         language : Language
         value : ProductName
      }
      model CompanyEProduct {
         sku : Sku
         names : LocalisedProductName[]
      }

      service ProductService {
         operation getProduct(sku : Sku) : CompanyAProduct(Language = 'en')
      }
   """.trimIndent()

   fun regenerate(source: String): String =
      SchemaWriter().generateSchemas(listOf(source.compiled())).joinToString("\n")

   describe("§8 worked example round-trip") {

      it("compiles the worked example as one document") {
         // Sanity: the source itself compiles cleanly (no qualifier-resolution errors).
         workedExample.compiled()
      }

      it("round-trips the whole document through the SchemaWriter") {
         val generated = regenerate(workedExample)
         generated.shouldCompileTheSameAs(workedExample)
      }

      it("preserves the operation return-contract assertion (§8-A)") {
         // The structural diff used by shouldCompileTheSameAs does not compare
         // operation contracts, so assert the assignment survived explicitly.
         val regenerated = regenerate(workedExample)
         val operation = Compiler.forStrings(regenerated).compile()
            .service("ProductService").operation("getProduct")
         val assignment = operation.contract!!.returnTypeConstraints
            .filterIsInstance<QualifierAssignment>().single()
         assignment.qualifierType.qualifiedName.shouldBe("Language")
      }
   }

   describe("§5.1 normalizing query against the worked example") {

      it("compiles the normalizing query fragment (minus the §5.3 map-grouping line)") {
         // §5.3's `name : Map<Language, ProductName> = ...` grouping expression is
         // deferred to the query engine by design, so it is omitted here.
         val (_, query) = workedExample.compiledWithQuery(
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

      it("compiles the same query against the regenerated document") {
         // The regenerated schema must still support the normalizing query.
         val regenerated = regenerate(workedExample)
         val (_, query) = regenerated.compiledWithQuery(
            """
            find { CompanyDProduct[] } as {
               sku : Sku
               names : ProductName[]
               englishDescription : ProductDescription(Language == 'en')
            }
            """.trimIndent()
         )
         query.projectedObjectType!!.field("names")
      }
   }
})
