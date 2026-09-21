package lang.taxi

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import lang.taxi.expressions.ExtensionFunctionExpression

class NamespacesSpec : DescribeSpec({
   describe("namespaces") {
      it("can declare a namespace using a reserved word") {
         val schema = """
            namespace com.type {
               type Hello inherits String
            }
            namespace com.bar {
               type World inherits com.type.Hello
            }
         """.compiled()
         schema.type("com.type.Hello")
            .shouldNotBeNull()
         val world = schema.type("com.bar.World")
            .shouldNotBeNull()
         world.inheritsFrom.single().qualifiedName.shouldBe("com.type.Hello")

      }
   }

   describe("resolving unqualified names across namespaces") {
      it("resolves to the type when a function in another namespace has the same name") {
         val schema = """
            namespace foo {
               type Customer inherits String
            }
            namespace bar {
               declare function Customer(input:String):String
            }
            namespace baz {
               model Order {
                  customer : Customer
               }
            }
         """.compiled()
         schema.objectType("baz.Order")
            .field("customer")
            .type.qualifiedName.shouldBe("foo.Customer")
      }

      it("resolves to the function when a type in another namespace has the same name") {
         val expression = """
            namespace foo {
               type Customer inherits String
            }
            namespace bar {
               declare extension function Customer(input:String):String
            }
            namespace baz {
               model Order {
                  customerName : String by "a".Customer()
               }
            }
         """.compiled()
            .objectType("baz.Order")
            .field("customerName")
            .accessor.shouldBeInstanceOf<ExtensionFunctionExpression>()
         expression.functionExpression.function.qualifiedName.shouldBe("bar.Customer")
      }

      it("is ambiguous when two types in different namespaces have the same name") {
         """
            namespace foo {
               type Customer inherits String
            }
            namespace bar {
               type Customer inherits String
            }
            namespace baz {
               model Order {
                  customer : Customer
               }
            }
         """.validated()
            .errors()
            .shouldContainMessageStartingWith("Name reference Customer is ambiguous")
      }
   }
})
