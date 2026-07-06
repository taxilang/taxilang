package lang.taxi

import com.winterbe.expekt.should
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import lang.taxi.messages.Severity
import lang.taxi.services.operations.constraints.ExpressionConstraint

/**
 * Parse-level tests for the qualified values grammar surface.
 * (See design-notes/taxi-qualified-values.md)
 *
 * These tests assert that the new syntax is accepted (and broken syntax rejected)
 * by the grammar. Semantic behaviour (resolution, diagnostics, bindings) is
 * covered in QualifierResolutionSpec / QualifiedValuesQuerySpec.
 */
class QualifiedValuesGrammarSpec : DescribeSpec({

   fun List<CompilationMessage>.syntaxErrors() = filter { it.severity == Severity.ERROR }

   describe("qualified by declarations") {
      it("parses a scalar type qualified by another type") {
         """
            type Language inherits String
            type ProductName inherits String qualified by Language
         """.validated().syntaxErrors().shouldBeEmpty()
      }

      it("parses multiple comma-separated qualifiers") {
         """
            type Currency inherits String
            type TaxTreatment inherits String
            type Price inherits Decimal qualified by Currency, TaxTreatment
         """.validated().syntaxErrors().shouldBeEmpty()
      }

      it("parses a model with a qualified by clause and a body") {
         """
            type Language inherits String
            type ProductName inherits String qualified by Language
            model Details qualified by Language {
               name : ProductName
            }
         """.validated().syntaxErrors().shouldBeEmpty()
      }

      it("parses qualified by with namespaced qualifier types") {
         """
            namespace acme.common {
               type Language inherits String
            }
            namespace acme.products {
               type ProductName inherits String qualified by acme.common.Language
            }
         """.validated().syntaxErrors().shouldBeEmpty()
      }

      it("parses a type declaring qualifiers without a body or inheritance") {
         """
            type Language inherits String
            type Labelled qualified by Language
         """.validated().syntaxErrors().shouldBeEmpty()
      }

      it("rejects qualified without by") {
         """
            type Language inherits String
            type ProductName inherits String qualified Language
         """.validated().syntaxErrors().should.not.be.empty
      }

      it("rejects qualified by with no type") {
         """
            type Language inherits String
            type ProductName inherits String qualified by
         """.validated().syntaxErrors().should.not.be.empty
      }
   }

   describe("qualified as a soft keyword") {
      it("still parses a field named qualified") {
         """
            model Thing {
               qualified : Boolean
            }
         """.validated().syntaxErrors().shouldBeEmpty()
      }

      it("still parses a type named qualified") {
         """
            type qualified inherits Boolean
         """.validated().syntaxErrors().shouldBeEmpty()
      }
   }

   describe("qualifier assignments in constraint blocks") {
      val taxonomy = """
         type Language inherits String
         type Region inherits String
         type ProductName inherits String qualified by Language
      """.trimIndent()

      it("parses a field-level assignment with a literal") {
         """
            $taxonomy
            model Product {
               name : ProductName(Language = 'en')
            }
         """.validated().syntaxErrors().shouldBeEmpty()
      }

      it("parses multiple assignments in one block") {
         """
            type Currency inherits String
            type TaxTreatment inherits String
            type Price inherits Decimal qualified by Currency, TaxTreatment
            model Quote {
               price : Price(Currency = 'USD', TaxTreatment = 'gross')
            }
         """.validated().syntaxErrors().shouldBeEmpty()
      }

      it("parses an assignment mixed with a constraint") {
         """
            $taxonomy
            model Product {
               region : Region
               name : ProductName(Language = 'en', Region == 'GB')
            }
         """.validated().syntaxErrors().shouldBeEmpty()
      }

      it("parses an assignment with an expression RHS") {
         """
            $taxonomy
            declare function lowerCase(String):String
            model Product {
               langCode : String
               name : ProductName(Language = lowerCase(this.langCode))
            }
         """.validated().syntaxErrors().shouldBeEmpty()
      }

      it("parses a model-level assignment at a usage site") {
         """
            $taxonomy
            model Details qualified by Language {
               name : ProductName
            }
            model Product {
               englishDetails : Details(Language = 'en')
               germanDetails : Details(Language = 'de')
            }
         """.validated().syntaxErrors().shouldBeEmpty()
      }

      it("rejects an assignment with a missing RHS") {
         """
            $taxonomy
            model Product {
               name : ProductName(Language = )
            }
         """.validated().syntaxErrors().should.not.be.empty
      }
   }

   describe("inheritance discharge") {
      it("parses a subtype discharging a qualifier in its inherits clause") {
         """
            type Language inherits String
            type ProductName inherits String qualified by Language
            type EnglishProductName inherits ProductName(Language = 'en')
         """.validated().syntaxErrors().shouldBeEmpty()
      }

      it("parses an inline inherits clause with a discharge") {
         """
            type Language inherits String
            type ProductName inherits String qualified by Language
            model Product {
               name : EnglishName inherits ProductName(Language = 'en')
            }
         """.validated().syntaxErrors().shouldBeEmpty()
      }

      it("parses a subtype that discharges one qualifier and declares another") {
         """
            type Language inherits String
            type Region inherits String
            type ProductName inherits String qualified by Language
            type RegionalEnglishName inherits ProductName(Language = 'en') qualified by Region
         """.validated().syntaxErrors().shouldBeEmpty()
      }
   }

   describe("binders in type arguments") {
      val taxonomy = """
         type Language inherits String
         type Region inherits String
         type Sku inherits String
         type ProductName inherits String qualified by Language
      """.trimIndent()

      it("parses a map with a binding against the implicit key binder") {
         """
            $taxonomy
            model Product {
               name : Map<Language, ProductName(Language = key)>
            }
         """.validated().syntaxErrors().shouldBeEmpty()
      }

      it("parses a map with an explicitly named binder") {
         """
            $taxonomy
            model Product {
               name : Map<lang: Language, ProductName(Language = lang)>
            }
         """.validated().syntaxErrors().shouldBeEmpty()
      }

      it("parses nested maps with named binders") {
         """
            $taxonomy
            type ProductLabel inherits String qualified by Language, Region
            model Product {
               name : Map<lang: Language, Map<region: Region, ProductLabel(Language = lang, Region = region)>>
            }
         """.validated().syntaxErrors().shouldBeEmpty()
      }

      it("still parses an unqualified map unchanged") {
         """
            $taxonomy
            model Product {
               skusByLanguage : Map<Language, Sku>
            }
         """.validated().syntaxErrors().shouldBeEmpty()
      }

      it("rejects a binder without a colon") {
         """
            $taxonomy
            model Product {
               name : Map<lang Language, ProductName(Language = lang)>
            }
         """.validated().syntaxErrors().should.not.be.empty
      }
   }

   describe("operation contracts") {
      val taxonomy = """
         type Language inherits String
         type Sku inherits String
         type ProductName inherits String qualified by Language
         model Product qualified by Language {
            sku : Sku
            name : ProductName
         }
      """.trimIndent()

      it("parses a return-type qualifier assertion") {
         """
            $taxonomy
            service ProductService {
               operation getProduct(sku: Sku): Product(Language = 'en')
            }
         """.validated().syntaxErrors().shouldBeEmpty()
      }

      it("parses a return contract mixing an origin expression and an assignment") {
         """
            $taxonomy
            service ProductService {
               operation getProduct(sku: Sku): Product(from sku, Language = 'en')
            }
         """.validated().syntaxErrors().shouldBeEmpty()
      }

      it("parses an operation parameter carrying an assignment") {
         """
            $taxonomy
            service ProductService {
               operation saveProduct(product: Product(Language = 'en')): Sku
            }
         """.validated().syntaxErrors().shouldBeEmpty()
      }
   }

   describe("regressions on existing constraint syntax") {
      it("still compiles equality constraints to ExpressionConstraints") {
         val doc = """
            type Currency inherits String
            model Money {
               currency : Currency
               amount : Decimal
            }
            model Request {
               money : Money(Currency == 'GBP')
            }
         """.compiled()
         val constraint = doc.objectType("Request").field("money").constraints.single()
         constraint.should.be.instanceof(ExpressionConstraint::class.java)
      }

      it("still parses constraints combined with collection options") {
         """
            type Country inherits String
            type DateOfBirth inherits Date
            model Person {
               country : Country
               dateOfBirth : DateOfBirth
            }
            model Report {
               people : Person[](Country == 'GB', limit: 10)
            }
         """.validated().syntaxErrors().shouldBeEmpty()
      }

      it("rejects two comma-separated predicate expressions") {
         // An expression-first entry list may only be followed by qualifier
         // assignments, so this doesn't parse as a constraint block. It falls
         // through to the function-call parse branch (preserving the
         // disambiguation for multi-arg calls like singleBy(a, b, c)), where
         // Person isn't a function - so it errors.
         """
            type Country inherits String
            type FirstName inherits String
            model Person {
               country : Country
               firstName : FirstName
            }
            model Report {
               person : Person(Country == 'GB', FirstName == 'Jim')
            }
         """.validated().syntaxErrors().should.not.be.empty
      }

      it("rejects a second predicate after an assignment-first entry list") {
         val messages = """
            type Language inherits String
            type Region inherits String
            type Sku inherits String
            type ProductName inherits String qualified by Language
            model Product {
               region : Region
               sku : Sku
               name : ProductName(Language = 'en', Region == 'GB', Sku == 'x')
            }
         """.validated()
         messages.syntaxErrors().should.not.be.empty
         messages.any { it.detailMessage.contains("at most one predicate expression") }.shouldBe(true)
      }

      it("still parses multi-argument function calls with a trailing projection") {
         """
            model Actor {
              actorId : ActorId inherits Int
              name : ActorName inherits String
            }
            model Film {
               title : FilmTitle inherits String
               headliner : ActorId
               cast: Actor[]
            }
         """.compiledWithQuery(
            """
            find { Film[] } as (film:Film) -> {
               title : FilmTitle
               star : singleBy(film.cast, (Actor) -> Actor::ActorId, film.headliner) as (actor:Actor) -> {
                  name : actor.name
               }
            }[]
            """.trimIndent()
         )
      }
   }
})
