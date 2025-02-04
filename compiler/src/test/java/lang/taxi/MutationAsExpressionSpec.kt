package lang.taxi

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import lang.taxi.expressions.MutationExpression
import lang.taxi.types.InlineAssignmentExpression
import lang.taxi.types.ObjectType
import lang.taxi.types.WhenExpression

class MutationAsExpressionSpec : DescribeSpec({

   describe("Mutation expressions") {
      it("can use a mutation as an expression") {
         val (schema,query) = """
            model Foo {
               id : FooId inherits Int
            }
            model Baz
            model Bar
            service FooApi {
               write operation writeOperationA(Foo):Baz
               write operation writeOperationB(Foo):Bar
            }
         """.compiledWithQuery("""
            find { Foo[] } as {
               writeResult : Any = when {
                  FooId % 2 == 0 -> call FooApi::writeOperationA
                  else -> call FooApi::writeOperationB
                }
            }[]
         """.trimIndent())
         val resultField = query.unwrappedReturnType
            .shouldBeInstanceOf<ObjectType>()
            .field("writeResult")

         val whenExpression = resultField.accessor.shouldBeInstanceOf<WhenExpression>()
         whenExpression.cases[0]
            .assignments.single().shouldBeInstanceOf<InlineAssignmentExpression>()
            .assignment.shouldBeInstanceOf<MutationExpression>()
            .mutation.operation.qualifiedName.shouldBe("writeOperationA")

         whenExpression.cases[1]
            .assignments.single().shouldBeInstanceOf<InlineAssignmentExpression>()
            .assignment.shouldBeInstanceOf<MutationExpression>()
            .mutation.operation.qualifiedName.shouldBe("writeOperationB")

      }

      it("errors when mutation expression is not a mutation") {
         val compilationException = """
            model Foo {
               id : FooId inherits Int
            }
            model Baz
            model Bar
            service FooApi {
                // These aren't write operations.
               operation writeOperationA(Foo):Baz
               operation writeOperationB(Foo):Bar
            }
         """.compiledWithQueryProducingCompilationException("""
            find { Foo[] } as {
               result : Any = when {
                  FooId % 2 == 0 -> call FooApi::writeOperationA
                  else -> call FooApi::writeOperationB
                }
            }[]
         """.trimIndent())
         compilationException.errors.shouldContainMessage("Call statements are only valid with write operations.  Operation FooApi::writeOperationA is not a write operation")
         compilationException.errors.shouldContainMessage("Call statements are only valid with write operations.  Operation FooApi::writeOperationB is not a write operation")
      }

      it("errors when mutation expression references service that doesn't exist") {
         val compilationException = """
            model Foo {
               id : FooId inherits Int
            }
            model Baz
            model Bar
         """.compiledWithQueryProducingCompilationException("""
            find { Foo[] } as {
               result : Any = when {
                   // FooApi doesn't exist
                  FooId % 2 == 0 -> call FooApi::writeOperationA
                  else -> call FooApi::writeOperationB
                }
            }[]
         """.trimIndent())
         compilationException.errors.shouldContainMessage("FooApi is not defined")
      }

      it("errors when mutation expression references operation that doesn't exist") {
         val compilationException = """
            model Foo {
               id : FooId inherits Int
            }
            model Baz
            model Bar

            service FooApi {
            }
         """.compiledWithQueryProducingCompilationException("""
            find { Foo[] } as {
               result : Any = when {
                   // FooApi doesn't exist
                  FooId % 2 == 0 -> call FooApi::writeOperationA
                  else -> call FooApi::writeOperationB
                }
            }[]
         """.trimIndent())
         compilationException.errors.shouldContainMessage("Service FooApi does not declare an operation writeOperationA")
         compilationException.errors.shouldContainMessage("Service FooApi does not declare an operation writeOperationB")
      }
   }
})
