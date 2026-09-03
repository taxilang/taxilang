package lang.taxi

import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import org.antlr.v4.runtime.CharStreams

/**
 * Tests for error-tolerant (partial) compilation, enabled via
 * [CompilerConfig.partialCompilationEnabled].
 *
 * With the flag off, compilation is all-or-nothing: any (ERROR-severity) syntax error yields
 * an empty document - today's behaviour.  With the flag on, the compiler produces a partial
 * semantic model: clean declarations (in the same file or other files) are compiled, broken
 * ones are dropped, and no exception escapes.
 */
class PartialCompilationSpec : DescribeSpec({

   fun compilerFor(sources: List<String>, partial: Boolean) = Compiler(
      sources.mapIndexed { index, source -> CharStreams.fromString(source, "source-$index.taxi") },
      config = CompilerConfig(partialCompilationEnabled = partial)
   )

   fun partialCompile(vararg sources: String) = compilerFor(sources.toList(), partial = true).compileWithMessages()
   fun defaultCompile(vararg sources: String) = compilerFor(sources.toList(), partial = false).compileWithMessages()

   fun TaxiDocument.nonBuiltinTypeNames() =
      this.types.map { it.toQualifiedName().fullyQualifiedName }
         .filterNot { it.startsWith("taxi.") || it.startsWith("lang.taxi") }

   describe("default (all-or-nothing) mode is unchanged") {
      it("returns an empty document when an ERROR-severity syntax error is present") {
         // A dangling `inherits` is an unrecoverable syntax error - in default mode the whole
         // document is suppressed, even the clean `FirstName` declaration.
         val (messages, doc) = defaultCompile(
            """
               type FirstName inherits String
               type Bar inherits
            """.trimIndent()
         )
         doc.containsType("FirstName").shouldBe(false)
         doc.containsType("Bar").shouldBe(false)
         messages.errors().shouldNotBeEmpty()
      }
   }

   describe("partial mode - cross-file") {
      it("compiles a clean file even when a sibling file has a syntax error") {
         val clean = """
            type FirstName inherits String
            model Person {
               firstName : FirstName
            }
         """.trimIndent()
         val broken = "type Bar inherits"

         val (messages, doc) = partialCompile(clean, broken)

         doc.containsType("FirstName").shouldBe(true)
         doc.containsType("Person").shouldBe(true)
         messages.errors().shouldNotBeEmpty()

         // Sanity: the same inputs in default mode yield nothing.
         defaultCompile(clean, broken).second.containsType("Person").shouldBe(false)
      }
   }

   describe("partial mode - same file") {
      it("compiles clean declarations alongside a broken one in the same file") {
         val (messages, doc) = partialCompile(
            """
               type FirstName inherits String
               model Person {
                  firstName : FirstName
               }
               type Bar inherits
            """.trimIndent()
         )

         doc.containsType("FirstName").shouldBe(true)
         doc.containsType("Person").shouldBe(true)
         messages.errors().shouldNotBeEmpty()
      }
   }

   describe("partial mode - mid-typing shapes do not crash and stay recoverable") {
      it("tolerates a dangling field type: `model Person { name :`") {
         shouldNotThrowAny {
            val (messages, doc) = partialCompile(
               """
                  type FirstName inherits String
                  model Person {
                     name :
                  }
               """.trimIndent()
            )
            doc.containsType("FirstName").shouldBe(true)
            messages.shouldNotBeEmpty()
         }
      }

      it("tolerates a missing closing brace: `model Person { name : String`") {
         shouldNotThrowAny {
            val (messages, doc) = partialCompile(
               """
                  type FirstName inherits String
                  model Person {
                     name : FirstName
               """.trimIndent()
            )
            doc.containsType("FirstName").shouldBe(true)
            messages.shouldNotBeEmpty()
         }
      }

      it("tolerates an unclosed annotation with empty parens: `@Foo(`") {
         // Reaches an unfinished expression-compiler path that throws NotImplementedError
         // (an Error, not an Exception) - the declaration guard must contain it.
         shouldNotThrowAny {
            val (messages, doc) = partialCompile(
               """
                  type FirstName inherits String
                  @Foo(
                  model Person {
                     name : FirstName
                  }
               """.trimIndent()
            )
            doc.containsType("FirstName").shouldBe(true)
            messages.shouldNotBeEmpty()
         }
      }

      it("tolerates a broken query alongside clean types") {
         shouldNotThrowAny {
            val (messages, doc) = partialCompile(
               """
                  type FirstName inherits String
                  model Person {
                     firstName : FirstName
                  }
                  query BrokenQuery {
                     find { Person[](
                  }
               """.trimIndent()
            )
            doc.containsType("Person").shouldBe(true)
            messages.shouldNotBeEmpty()
         }
      }
   }

   describe("partial mode - hygiene") {
      it("emits no types whose names contain the ANTLR missing-token marker") {
         listOf(
            "type FirstName inherits String\ntype inherits String\ntype Sibling inherits String",
            "model Foo {}\nmodel {\n   name : String\n}\nmodel Sibling {}",
            "enum Colors { Red }\nenum { A }\nenum Other { X }"
         ).forEach { source ->
            val (_, doc) = partialCompile(source)
            doc.types.none { it.toQualifiedName().fullyQualifiedName.contains("<missing") }.shouldBe(true)
         }
         // And the clean siblings survive.
         partialCompile("model Foo {}\nmodel {\n   name : String\n}\nmodel Sibling {}")
            .second.let { doc ->
               doc.containsType("Foo").shouldBe(true)
               doc.containsType("Sibling").shouldBe(true)
            }
      }
   }

   describe("partial mode - cascade policy") {
      it("reports a semantic error for a reference to a dropped declaration, but still compiles siblings") {
         // `Pet` is declared in a broken file and is dropped; `Owner` references it (cascading
         // into an ordinary "not defined" semantic error), while the clean `Sibling` type and
         // the referencing `Owner` model are both still compiled.
         val referencing = """
            model Owner {
               pet : Pet
            }
            type Sibling inherits String
         """.trimIndent()
         val brokenDeclaringPet = "type Pet inherits"

         val (messages, doc) = partialCompile(referencing, brokenDeclaringPet)

         doc.containsType("Sibling").shouldBe(true)
         doc.containsType("Owner").shouldBe(true)
         messages.errors().shouldNotBeEmpty()
         // The cascade surfaces as a normal semantic error, not a crash.
         messages.any { it.detailMessage.contains("is not a defined type. Was expecting to see a recognized type name here") }.shouldBe(true)
      }
   }

   describe("partial mode - queries") {
      val schema = Compiler(
         """
            model Person {
               personId : PersonId inherits String
            }
         """.trimIndent()
      ).compile()

      it("reports errors without crashing for a broken query alongside a clean named query") {
         val querySource = """
            query CleanQuery {
               find { Person[] }
            }
            query BrokenQuery {
               find { Person[](
            }
         """.trimIndent()

         shouldNotThrowAny {
            val (messages, queries) = Compiler(
               source = querySource,
               importSources = listOf(schema),
               config = CompilerConfig(partialCompilationEnabled = true)
            ).queriesWithErrorMessages()

            messages.errors().shouldNotBeEmpty()
            // The clean query remains recoverable.
            queries.any { it.name.typeName == "CleanQuery" }.shouldBe(true)
         }
      }
   }
})
