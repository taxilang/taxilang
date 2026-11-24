package lang.taxi

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import lang.taxi.expressions.OperatorExpression
import lang.taxi.expressions.TypeExpression
import lang.taxi.types.ObjectType

class ReservedWordsSpec :  DescribeSpec({
   describe("using reserved words") {
      it("can use a reserved word as a field name") {
         """
            model Foo {
               `table` : String
            }
         """.compiled()
            .model("Foo").field("table").shouldNotBeNull()

      }
   }

   describe("ontology keywords remain usable as identifiers") {
      listOf("concept", "intent", "relationship", "satisfies").forEach { word ->
         it("can use '$word' as a field name") {
            """
               model Foo {
                  $word : String
               }
            """.compiled()
               .model("Foo").field(word).shouldNotBeNull()
         }

         it("can use '$word' as a type name") {
            val doc = """
               type $word inherits String
               model Foo {
                  value : $word
               }
            """.compiled()
            doc.type(word).qualifiedName.shouldBe(word)
            doc.model("Foo").field("value").type.qualifiedName.shouldBe(word)
         }

         it("can use '$word' as a namespace segment") {
            """
               namespace com.$word.test

               model Foo {
                  $word : String
               }
            """.compiled()
               .model("com.$word.test.Foo").field(word).shouldNotBeNull()
         }

         it("can use '$word' as a :: member reference target") {
            val (_, query) = """
               model Person {
                  name : Name inherits String
               }
               service PersonService {
                  operation $word(String):Person
               }
            """.compiledWithQuery(
               """
               find {
                  person : Person = PersonService::$word("jimmy")
               }
               """.trimIndent()
            )
            (query.returnType as ObjectType).field("person").shouldNotBeNull()
         }

         it("can use '$word' as a call target") {
            val query = """
               model Person {
                  name : Name inherits String
               }
               service PersonService {
                  write operation $word(Person):Person
               }
               query UpdatePeople {
                  find { Person }
                  call PersonService::$word
               }
            """.compiled()
               .query("UpdatePeople")
            query.mutation!!.operation.name.shouldBe(word)
         }

         it("can use '$word' as a projection field name") {
            val (_, query) = """
               model Person {
                  name : Name inherits String
               }
            """.compiledWithQuery(
               """
               find { Person[] } as {
                  $word : Name
               }[]
               """.trimIndent()
            )
            query.projectedObjectType!!.field(word).shouldNotBeNull()
         }
      }

      // Existing schemas can use these words as identifiers next to
      // declarations and top-level expressions. They must keep parsing
      // the same way now that the words are lexed as keywords.
      it("parses a model whose field is named satisfies, followed by another model") {
         val doc = """
            model Human {
               satisfies : Boolean
            }
            model Person {
               name : String
            }
         """.compiled()
         doc.model("Human").fields.map { it.name }.shouldBe(listOf("satisfies"))
         doc.model("Person").fields.map { it.name }.shouldBe(listOf("name"))
         doc.expressions.shouldBeEmpty()
      }

      it("parses fields named after the keywords that are typed with types of the same name") {
         val doc = """
            type intent inherits String
            type relationship inherits String
            model Person {
               intent : intent
               relationship : relationship
               concept : String
               satisfies : Boolean
            }
         """.compiled()
         doc.model("Person").fields.map { it.name }
            .shouldBe(listOf("intent", "relationship", "concept", "satisfies"))
         doc.model("Person").field("intent").type.qualifiedName.shouldBe("intent")
         doc.expressions.shouldBeEmpty()
      }

      it("parses a top-level expression that uses a keyword as an identifier the same way as any other identifier") {
         fun compileWithTypeNamed(typeName: String) = """
            type $typeName inherits Int
            model Foo {
               a : Int
            }

            $typeName + 1
         """.compiled()

         val doc = compileWithTypeNamed("intent")
         val control = compileWithTypeNamed("Amount")
         doc.model("Foo").fields.shouldHaveSize(1)
         doc.expressions.shouldNotBeEmpty()
         doc.expressions.map { it::class }.shouldBe(control.expressions.map { it::class })
         doc.expressions.filterIsInstance<OperatorExpression>().single().lhs
            .shouldBeInstanceOf<TypeExpression>().type.qualifiedName.shouldBe("intent")
      }

      it("parses a query that uses the keywords as types, fields and projection fields") {
         val (_, query) = """
            type relationship inherits String
            model Person {
               intent : String
               relationship : relationship
            }
         """.compiledWithQuery(
            """
            find { Person[] } as {
               satisfies : relationship
               concept : Person::relationship
            }[]
            """.trimIndent()
         )
         query.projectedObjectType!!.fields.map { it.name }.shouldBe(listOf("satisfies", "concept"))
      }
   }
})
