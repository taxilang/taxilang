package lang.taxi

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import lang.taxi.messages.Severity
import lang.taxi.services.operations.constraints.QualifierAssignment
import lang.taxi.types.ArrayType
import lang.taxi.types.MapType
import lang.taxi.types.QualifierBinding

/**
 * Map key binders for qualified values (design-notes/taxi-qualified-values.md §3.2),
 * implemented under the sanctioned D1 simplification (no generated `key0` names -
 * see taxi-qualified-values-implementation-plan.md).
 *
 * When a map's value type is a qualified value, the key is exposed to the value's
 * constraint block as a binder - explicitly named, or the implicit `key` (only on
 * the outermost, un-nested map, and only when `key` is free in scope). Binding is
 * ordinary tier-1 assignment; there is no implicit map-entry scope.
 */
class QualifierBinderSpec : DescribeSpec({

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

   val taxonomy = """
      type Sku inherits String
      type Language inherits String
      type Region inherits String
      type ProductName inherits String qualified by Language
      type ProductDescription inherits String qualified by Language
      type ProductLabel inherits String qualified by Language, Region
   """.trimIndent()

   fun lang.taxi.types.Field.mapType() = this.type as MapType

   describe("worked example B (implicit key binder)") {
      it("binds two maps keyed by language via the implicit `key`") {
         val product = """
            $taxonomy
            model CompanyBProduct {
               sku : Sku
               name : Map<Language, ProductName(Language = key)>
               description : Map<Language, ProductDescription(Language = key)>
            }
         """.compiled().objectType("CompanyBProduct")

         // The implicit binder is declared
         product.field("name").mapType().keyBinderName.shouldBe("key")
         product.field("description").mapType().keyBinderName.shouldBe("key")

         // The value constraint compiles to a QualifierAssignment on the MapType
         val nameAssignment = product.field("name").mapType().valueConstraints
            .filterIsInstance<QualifierAssignment>().single()
         nameAssignment.qualifierType.qualifiedName.shouldBe("Language")

         // ... and the field materializes an ExplicitAssignment binding
         product.field("name").qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.ExplicitAssignment>()
            .qualifierType.qualifiedName.shouldBe("Language")

         // An unqualified field is untouched
         product.field("sku").qualifierBindings.shouldBeEmpty()
      }
   }

   describe("explicit binders") {
      it("binds against an explicitly named binder") {
         val field = """
            $taxonomy
            model Product {
               name : Map<lang: Language, ProductName(Language = lang)>
            }
         """.compiled().objectType("Product").field("name")

         field.mapType().keyBinderName.shouldBe("lang")
         field.qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.ExplicitAssignment>()
      }

      it("binds against an expression over the binder") {
         val field = """
            $taxonomy
            declare function lowerCase(String):String
            model Product {
               name : Map<lang: Language, ProductName(Language = lowerCase(lang))>
            }
         """.compiled().objectType("Product").field("name")

         field.mapType().keyBinderName.shouldBe("lang")
         field.qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.ExplicitAssignment>()
      }
   }

   describe("nested maps") {
      it("an inner value block references an outer binder") {
         val field = """
            $taxonomy
            model Product {
               name : Map<lang: Language, Map<region: Region, ProductLabel(Language = lang, Region = region)>>
            }
         """.compiled().objectType("Product").field("name")

         val outer = field.mapType()
         outer.keyBinderName.shouldBe("lang")
         val inner = outer.valueType as MapType
         inner.keyBinderName.shouldBe("region")
         inner.valueConstraints.filterIsInstance<QualifierAssignment>().shouldHaveSize(2)

         // Both qualifiers of the innermost value materialize as bindings on the field
         field.qualifierBindings.filterIsInstance<QualifierBinding.ExplicitAssignment>()
            .shouldHaveSize(2)
      }

      it("requires an explicit binder on a nested map - `key` is unavailable") {
         val messages = """
            $taxonomy
            model Product {
               name : Map<lang: Language, Map<Region, ProductLabel(Language = lang, Region = key)>>
            }
         """.validated()
         messages.shouldContainErrorContaining("`key` is unavailable here")
      }
   }

   describe("explicit-generic array form Array<Map<...>>") {
      // `Array<Map<..>>` and `Map<..>[]` describe the same type (an array of maps)
      // via different syntax. The key binder must be declared and the value
      // constraints compiled identically for both.
      it("binds the key name and value constraints exactly like Map<...>[]") {
         val field = """
            $taxonomy
            model Product {
               name : Array<Map<lang: Language, ProductName(Language = lang)>>
            }
         """.compiled().objectType("Product").field("name")

         // The field's type is Array<Map<..>>; unwrap to the map.
         val mapType = ArrayType.memberTypeIfArray(field.type) as MapType
         mapType.keyBinderName.shouldBe("lang")
         mapType.valueConstraints.filterIsInstance<QualifierAssignment>().single()
            .qualifierType.qualifiedName.shouldBe("Language")

         field.qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.ExplicitAssignment>()
            .qualifierType.qualifiedName.shouldBe("Language")
      }

      it("binds through a nested Array<Array<Map<...>>>") {
         val field = """
            $taxonomy
            model Product {
               name : Array<Array<Map<lang: Language, ProductName(Language = lang)>>>
            }
         """.compiled().objectType("Product").field("name")

         // Unwrap both array layers to reach the map.
         val innerArray = ArrayType.memberTypeIfArray(field.type)
         val mapType = ArrayType.memberTypeIfArray(innerArray) as MapType
         mapType.keyBinderName.shouldBe("lang")
         mapType.valueConstraints.filterIsInstance<QualifierAssignment>().single()
            .qualifierType.qualifiedName.shouldBe("Language")

         field.qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.ExplicitAssignment>()
      }
   }

   describe("retrofit safety") {
      it("leaves an unqualified map untouched - no binder, no bindings, no errors") {
         val doc = """
            $taxonomy
            model Product {
               skusByLanguage : Map<Language, Sku>
            }
         """.validated()
         doc.errors().shouldBeEmpty()

         val field = """
            $taxonomy
            model Product {
               skusByLanguage : Map<Language, Sku>
            }
         """.compiled().objectType("Product").field("skusByLanguage")
         field.mapType().keyBinderName.shouldBeNull()
         field.mapType().valueConstraints.shouldBeEmpty()
         field.qualifierBindings.shouldBeEmpty()
      }

      it("rejects a bare qualified map, naming the qualifier") {
         val messages = """
            $taxonomy
            model Product {
               name : Map<Language, ProductName>
            }
         """.validated()
         messages.shouldContainErrorContaining("No resolvable qualifier Language")
      }
   }

   describe("`key` availability (D1)") {
      it("is unavailable when a sibling is named `key`, requiring a named binder") {
         val messages = """
            $taxonomy
            model Product {
               key : Sku
               name : Map<Language, ProductName(Language = key)>
            }
         """.validated()
         messages.shouldContainErrorContaining("`key` is unavailable here")
      }

      it("an explicit binder coexists with a sibling named `key`") {
         val doc = """
            $taxonomy
            type TenantKey inherits String
            model Foo {
               key : TenantKey
               name : Map<lang: Language, ProductName(Language = lang)>
            }
         """.validated()
         doc.errors().shouldBeEmpty()

         val foo = """
            $taxonomy
            type TenantKey inherits String
            model Foo {
               key : TenantKey
               name : Map<lang: Language, ProductName(Language = lang)>
            }
         """.compiled().objectType("Foo")
         // The sibling `key` is untouched
         foo.field("key").type.qualifiedName.shouldBe("TenantKey")
         foo.field("name").mapType().keyBinderName.shouldBe("lang")
      }
   }

   describe("binder / position errors") {
      it("rejects a binder that clashes with a sibling field name") {
         val messages = """
            $taxonomy
            model Product {
               lang : Sku
               name : Map<lang: Language, ProductName(Language = lang)>
            }
         """.validated()
         messages.shouldContainErrorContaining("clashes with sibling field")
      }

      it("rejects a binder on the value position") {
         val messages = """
            $taxonomy
            model Product {
               name : Map<Language, pname: ProductName>
            }
         """.validated()
         messages.shouldContainErrorContaining("binder names a map's key, not its value")
      }

      it("rejects a binder on a non-map type argument") {
         val messages = """
            $taxonomy
            model Product {
               skus : Array<x: Sku>
            }
         """.validated()
         messages.shouldContainErrorContaining("is not a Map")
      }

      it("rejects a constraint block on the key position") {
         val messages = """
            $taxonomy
            model Product {
               name : Map<Language(Language == 'en'), ProductName(Language = key)>
            }
         """.validated()
         messages.shouldContainErrorContaining("not permitted on a map's key")
      }
   }

   describe("value block validation") {
      it("rejects a duplicate assignment in the value block") {
         val messages = """
            $taxonomy
            model Product {
               name : Map<Language, ProductName(Language = key, Language = key)>
            }
         """.validated()
         messages.shouldContainErrorContaining("Duplicate assignment")
      }

      it("rejects an RHS that is not assignable to the qualifier type") {
         val messages = """
            $taxonomy
            model Product {
               name : Map<Language, ProductName(Language = 123)>
            }
         """.validated()
         (messages.errors().isEmpty()) shouldBe false
      }
   }

   describe("warnings") {
      it("warns on a declared-but-unused explicit binder") {
         val messages = """
            $taxonomy
            model Product {
               name : Map<lang: Language, ProductName(Language = 'en')>
            }
         """.validated()
         messages.errors().shouldBeEmpty()
         val warning = messages.warnings().single { it.detailMessage.contains("lang") }
         warning.detailMessage.shouldContain("declared but never used")
      }
   }

   describe("coexistence with model obligations") {
      it("a map field binds via its key while sibling leaves bind via the model qualifier") {
         val model = """
            $taxonomy
            model CompanyProduct qualified by Language {
               sku : Sku
               name : ProductName
               labels : Map<Language, ProductName(Language = key)>
            }
         """.compiled().objectType("CompanyProduct")

         // The scalar leaf binds via the model's re-raised obligation
         model.field("name").qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.ModelObligation>()

         // The map value binds via the key binder
         model.field("labels").mapType().keyBinderName.shouldBe("key")
         model.field("labels").qualifierBindings.single()
            .shouldBeInstanceOf<QualifierBinding.ExplicitAssignment>()
      }
   }
})
