package lang.taxi

import com.winterbe.expekt.should
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import lang.taxi.messages.Severity
import lang.taxi.types.QualifierBinding

/**
 * The qualifier resolution pass (design-notes/taxi-qualified-values.md §3).
 *
 * For each qualified leaf in a model body, resolution proceeds through ordered
 * tiers and produces exactly one binding, or a diagnostic:
 *  1. explicit assignment on the field
 *  2. exactly one in-scope sibling provider
 *  3. a matching 'qualified by' on the enclosing model
 *  4. nothing resolvable -> error
 *
 * These tests exercise the tiers, the ambiguity / shadowing / re-assignment
 * diagnostics, the warnings, the materialized [QualifierBinding]s and the §8
 * worked examples.
 */
class QualifierResolutionSpec : DescribeSpec({

   fun List<CompilationMessage>.errors() = filter { it.severity == Severity.ERROR }
   fun List<CompilationMessage>.warnings() = filter { it.severity == Severity.WARNING }
   fun List<CompilationMessage>.shouldContainErrorContaining(substr: String) {
      if (errors().none { it.detailMessage.contains(substr) }) {
         throw AssertionError(
            "Expected an error containing \"$substr\", but the errors were:\n" +
               errors().joinToString("\n") { it.detailMessage }.ifEmpty { "(no errors)" }
         )
      }
   }

   // Shared taxonomy used by most cases.
   val taxonomy = """
      type Sku inherits String
      type Language inherits String
      type Region inherits String
      type ProductName inherits String qualified by Language
      type ProductDescription inherits String qualified by Language
   """.trimIndent()

   describe("worked examples (design §8)") {

      it("A - a model 'qualified by' binds its leaves via ModelObligation") {
         val product = """
            $taxonomy
            model CompanyAProduct qualified by Language {
               sku : Sku
               name : ProductName
               description : ProductDescription
            }
         """.compiled().objectType("CompanyAProduct")

         product.field("name").qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.ModelObligation>()
            .qualifierType.qualifiedName.shouldBe("Language")
         product.field("description").qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.ModelObligation>()
         // An unqualified field carries no bindings
         product.field("sku").qualifierBindings.shouldBeEmpty()
      }

      it("C - a re-raising model binds internally, usage sites assign") {
         val doc = """
            $taxonomy
            model Details qualified by Language {
               name : ProductName
               description : ProductDescription
            }
            model CompanyCProduct {
               sku : Sku
               englishDetails : Details(Language = 'en')
               germanDetails : Details(Language = 'de')
            }
         """.compiled()

         // Leaves inside Details bind via ModelObligation (re-raised)
         val details = doc.objectType("Details")
         details.field("name").qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.ModelObligation>()

         // At the usage site, the obligation is discharged by explicit assignment
         val product = doc.objectType("CompanyCProduct")
         product.field("englishDetails").qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.ExplicitAssignment>()
            .qualifierType.qualifiedName.shouldBe("Language")
         product.field("germanDetails").qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.ExplicitAssignment>()
      }

      it("D - a sibling discriminator resolves leaves via SiblingProvider") {
         val doc = """
            $taxonomy
            model LocalisedDetails {
               language : Language
               name : ProductName
               description : ProductDescription
            }
            model CompanyDProduct {
               sku : Sku
               details : LocalisedDetails[]
            }
         """.compiled()

         // Inside the element model, leaves resolve from the 'language' sibling
         val details = doc.objectType("LocalisedDetails")
         details.field("name").qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.SiblingProvider>()
            .providerFieldName.shouldBe("language")
         details.field("description").qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.SiblingProvider>()
            .providerFieldName.shouldBe("language")

         // The enclosing model has nothing to resolve - LocalisedDetails discharges
         // its own qualifiers internally and does not re-raise.
         doc.objectType("CompanyDProduct").field("details").qualifierBindings.shouldBeEmpty()
      }
   }

   describe("binding materialization") {
      it("materializes InheritedResolution for a discharged subtype leaf") {
         val field = """
            $taxonomy
            type EnglishProductName inherits ProductName(Language = 'en')
            model Product {
               name : EnglishProductName
            }
         """.compiled().objectType("Product").field("name")

         val binding = field.qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.InheritedResolution>()
         binding.qualifierType.qualifiedName.shouldBe("Language")
      }

      it("materializes an ExplicitAssignment for a field-level assignment") {
         """
            $taxonomy
            model Product {
               name : ProductName(Language = 'en')
            }
         """.compiled().objectType("Product").field("name")
            .qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.ExplicitAssignment>()
      }

      it("discharges a qualifier on an inline inherited type") {
         // name : EnglishName inherits ProductName(Language = 'en')
         // The discharge lives on the inline type, so the leaf needs no other
         // binding - it materializes as an InheritedResolution.
         val field = """
            $taxonomy
            model Product {
               name : EnglishName inherits ProductName(Language = 'en')
            }
         """.compiled().objectType("Product").field("name")

         field.qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.InheritedResolution>()
            .qualifierType.qualifiedName.shouldBe("Language")
      }
   }

   describe("sibling matching (tier 2)") {
      it("resolves from a sibling whose type is a subtype of the qualifier") {
         val field = """
            $taxonomy
            type BritishLanguage inherits Language
            model Product {
               lang : BritishLanguage
               name : ProductName
            }
         """.compiled().objectType("Product").field("name")

         field.qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.SiblingProvider>()
            .providerFieldName.shouldBe("lang")
      }

      it("does not treat an array-typed sibling as a provider") {
         val messages = """
            $taxonomy
            model Product {
               languages : Language[]
               name : ProductName
            }
         """.validated()
         messages.shouldContainErrorContaining("No resolvable qualifier Language for field 'name'")
      }

      it("does not treat the leaf itself as its own provider") {
         // WeirdName both inherits Language (so it 'is a' Language) and requires a
         // Language qualifier. It must not satisfy its own requirement.
         val messages = """
            $taxonomy
            type WeirdName inherits Language qualified by Language
            model Product {
               name : WeirdName
            }
         """.validated()
         messages.shouldContainErrorContaining("No resolvable qualifier Language for field 'name'")
      }

      it("reports ambiguity when two siblings provide the same qualifier, naming both") {
         val messages = """
            $taxonomy
            model Product {
               lang1 : Language
               lang2 : Language
               name : ProductName
            }
         """.validated()
         val error = messages.errors().single { it.detailMessage.contains("Ambiguous providers") }
         error.detailMessage.shouldContain("'lang1'")
         error.detailMessage.shouldContain("'lang2'")
         error.detailMessage.shouldContain("Language")
      }
   }

   describe("shadowing (tier 2 vs tier 3)") {
      val shadowingSchema = """
         $taxonomy
         model Product qualified by Language {
            language : Language
            name : ProductName
         }
      """.trimIndent()

      it("is an error for a sibling provider to shadow a model-level qualifier") {
         val messages = shadowingSchema.validated()
         val error = messages.errors().single { it.detailMessage.contains("shadowed by sibling field") }
         error.detailMessage.shouldContain("'language'")
         error.detailMessage.shouldContain("Language")
      }

      it("compiles when every shadowed leaf is explicitly bound") {
         val field = """
            $taxonomy
            model Product qualified by Language {
               language : Language
               name : ProductName(Language = 'en')
            }
         """.compiled().objectType("Product").field("name")
         field.qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.ExplicitAssignment>()
      }
   }

   describe("re-assigning a resolved qualifier (design §4.1)") {
      it("is an error to assign when a single sibling already resolves it") {
         val messages = """
            $taxonomy
            model Product {
               language : Language
               name : ProductName(Language = 'en')
            }
         """.validated()
         messages.shouldContainErrorContaining(
            "Qualifier Language on field 'name' already resolves from sibling field 'language'"
         )
      }

      it("is an error to assign when the model-level qualifier already resolves it") {
         val messages = """
            $taxonomy
            model Details qualified by Language {
               name : ProductName(Language = 'en')
            }
         """.validated()
         messages.shouldContainErrorContaining(
            "already resolves from the model's 'qualified by Language' clause"
         )
      }

      it("permits an assignment when two ambiguous siblings would otherwise conflict") {
         // The assignment is the prescribed fix for ambiguity, so it stays legal.
         val field = """
            $taxonomy
            model Product {
               lang1 : Language
               lang2 : Language
               name : ProductName(Language = 'en')
            }
         """.compiled().objectType("Product").field("name")
         field.qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.ExplicitAssignment>()
      }

      it("permits an assignment when nothing else resolves the qualifier") {
         """
            $taxonomy
            model Product {
               name : ProductName(Language = 'en')
            }
         """.compiled().objectType("Product").field("name")
            .qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.ExplicitAssignment>()
      }
   }

   describe("no resolvable qualifier (tier 4)") {
      it("is an error, suggesting both fixes") {
         val messages = """
            $taxonomy
            model Product {
               sku : Sku
               name : ProductName
            }
         """.validated()
         val error = messages.errors().single { it.detailMessage.contains("No resolvable qualifier Language") }
         error.detailMessage.shouldContain("Declare 'qualified by Language' on Product")
         error.detailMessage.shouldContain("add an explicit assignment")
      }
   }

   describe("unused model qualifier") {
      it("is a warning, and compilation still succeeds") {
         val messages = """
            $taxonomy
            model Details qualified by Language, Region {
               name : ProductName
            }
         """.validated()

         // Language is required by 'name'; Region is declared but unused
         messages.errors().shouldBeEmpty()
         val warning = messages.warnings().single { it.detailMessage.contains("Region") }
         warning.severity.shouldBe(Severity.WARNING)
         warning.detailMessage.shouldContain("is declared on Details but is not required by any field")
      }
   }

   describe("nested re-raise") {
      // Details re-raises Language; each usage discharges it differently.
      val reRaising = """
         $taxonomy
         model Details qualified by Language {
            name : ProductName
         }
      """.trimIndent()

      it("binds a re-raised model from an enclosing sibling") {
         val field = """
            $reRaising
            model Outer {
               language : Language
               details : Details
            }
         """.compiled().objectType("Outer").field("details")
         field.qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.SiblingProvider>()
            .providerFieldName.shouldBe("language")
      }

      it("binds a re-raised model from an enclosing model qualifier") {
         val field = """
            $reRaising
            model Outer qualified by Language {
               details : Details
            }
         """.compiled().objectType("Outer").field("details")
         field.qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.ModelObligation>()
      }

      it("binds a re-raised model from an explicit assignment") {
         val field = """
            $reRaising
            model Outer {
               details : Details(Language = 'en')
            }
         """.compiled().objectType("Outer").field("details")
         field.qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.ExplicitAssignment>()
      }

      it("is an error when a re-raised model's obligation is not discharged") {
         """
            $reRaising
            model Outer {
               details : Details
            }
         """.validated()
            .shouldContainErrorContaining("No resolvable qualifier Language for field 'details'")
      }
   }

   describe("self-referencing model") {
      it("compiles without a stack overflow") {
         val details = """
            $taxonomy
            model Details qualified by Language {
               child : Details
               name : ProductName
            }
         """.compiled().objectType("Details")

         // Both the recursive field and the qualified leaf bind to the obligation
         details.field("child").qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.ModelObligation>()
         details.field("name").qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.ModelObligation>()
      }
   }

   describe("array leaves") {
      it("resolves an array-typed qualified leaf like a scalar leaf") {
         val field = """
            $taxonomy
            model Product qualified by Language {
               names : ProductName[]
            }
         """.compiled().objectType("Product").field("names")
         field.qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.ModelObligation>()
      }

      it("resolves an array leaf from a scalar sibling provider") {
         val field = """
            $taxonomy
            model Product {
               language : Language
               names : ProductName[]
            }
         """.compiled().objectType("Product").field("names")
         field.qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.SiblingProvider>()
            .providerFieldName.shouldBe("language")
      }
   }

   describe("anonymous type bodies nested in a model") {
      // An inline anonymous body inside a model (eg `address : { ... }`) is a plain
      // data definition, not a projection. It gets the same full qualifier
      // resolution a named model body does: each anonymous body is its own flat
      // scope, and an unresolvable qualifier is a compile error.

      it("resolves an explicit assignment on a leaf in a nested anonymous body") {
         val doc = """
            $taxonomy
            model Person {
               address : {
                  name : ProductName(Language = 'en')
               }
            }
         """.compiled()

         doc.objectType("Person\$Address").field("name")
            .qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.ExplicitAssignment>()
            .qualifierType.qualifiedName.shouldBe("Language")
      }

      it("resolves a leaf from a sibling in the same anonymous body") {
         val doc = """
            $taxonomy
            model Person {
               address : {
                  language : Language
                  name : ProductName
               }
            }
         """.compiled()

         doc.objectType("Person\$Address").field("name")
            .qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.SiblingProvider>()
            .providerFieldName.shouldBe("language")
      }

      it("is a compile error when a leaf in an anonymous body cannot be resolved") {
         val messages = """
            $taxonomy
            model Person {
               address : {
                  name : ProductName
               }
            }
         """.validated()
         messages.shouldContainErrorContaining("No resolvable qualifier Language for field 'name'")
      }

      it("treats each nested body as its own scope - an outer sibling does not resolve an inner leaf") {
         // 'language' sits in the OUTER body; 'name' is a leaf in the INNER body.
         // Because each anonymous body is its own flat scope, the outer sibling is
         // not visible to the inner leaf, so it cannot resolve.
         val messages = """
            $taxonomy
            model Person {
               outer : {
                  language : Language
                  inner : {
                     name : ProductName
                  }
               }
            }
         """.validated()
         messages.shouldContainErrorContaining("No resolvable qualifier Language for field 'name'")
      }

      it("resolves doubly-nested bodies when each level provides its own qualifier") {
         val doc = """
            $taxonomy
            model Person {
               outer : {
                  language : Language
                  outerName : ProductName
                  inner : {
                     innerLanguage : Language
                     innerName : ProductName
                  }
               }
            }
         """.compiled()

         doc.objectType("Person\$Outer").field("outerName")
            .qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.SiblingProvider>()
            .providerFieldName.shouldBe("language")

         doc.objectType("Person\$Outer\$Inner").field("innerName")
            .qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.SiblingProvider>()
            .providerFieldName.shouldBe("innerLanguage")
      }
   }

   describe("case E - generic containers (design §8-E)") {
      // Generic type parameters on models are not supported by the compiler today
      // (independent of qualified values): 'model Foo<T>' reports 'T is not defined'.
      // Static resolution through generic instantiation is therefore not achievable.
      // These tests pin the *actual* behaviour: the qualifier pass adds no error of
      // its own on the declaration, and the parameterized usage fails cleanly (no
      // crash / stack overflow). See the 'Known limitations' note in the impl plan.
      it("does not raise a qualifier error on the generic declaration itself") {
         val messages = """
            type Language inherits String
            model LocalisedValue<T> {
               language : Language
               value : T
            }
         """.validated()
         // The only error is the pre-existing 'generics unsupported' one, not a
         // qualifier-resolution diagnostic.
         messages.errors().none { it.detailMessage.contains("qualifier") }.shouldBe(true)
      }

      it("fails cleanly (no crash) at a parameterized usage site") {
         val messages = """
            type Sku inherits String
            type Language inherits String
            type ProductName inherits String qualified by Language
            model LocalisedValue<T> {
               language : Language
               value : T
            }
            model CompanyEProduct {
               sku : Sku
               name : LocalisedValue<ProductName>[]
            }
         """.validated()
         // We reach a diagnostic rather than throwing/looping forever.
         messages.errors().should.not.be.empty
      }
   }
})
