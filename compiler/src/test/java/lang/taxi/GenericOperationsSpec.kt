package lang.taxi

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import lang.taxi.expressions.OperationInvocationExpression
import lang.taxi.generators.SchemaWriter
import lang.taxi.services.Operation
import lang.taxi.types.ArrayType
import lang.taxi.types.ObjectType

/**
 * A generic operation declares type arguments, and the caller supplies the types.
 * eg: `operation <T> sendToLlm(prompt: Prompt): T`, called as `LlmService::sendToLlm<Stock[]>("...")`
 */
class GenericOperationsSpec : DescribeSpec({

   describe("declaring a generic operation") {
      it("compiles an operation that returns its type argument") {
         val schema = """
            type Prompt inherits String
            service LlmService {
               operation <T> sendToLlm(prompt: Prompt): T
            }
         """.compiled()
         val operation = schema.service("LlmService").operation("sendToLlm")
         operation.typeArguments.map { it.declaredName }.shouldBe(listOf("T"))
         operation.returnType.shouldBe(operation.typeArguments.single())
         operation.parameters.single().type.qualifiedName.shouldBe("Prompt")
      }

      it("compiles an operation that uses its type arguments in parameters and as an array") {
         val schema = """
            service Transformer {
               operation <T, A> transform(input: A): T[]
            }
         """.compiled()
         val operation = schema.service("Transformer").operation("transform")
         val (t, a) = operation.typeArguments
         operation.parameters.single().type.shouldBe(a)
         operation.returnType.shouldBeInstanceOf<ArrayType>().memberType.shouldBe(t)
      }

      it("leaves the type arguments empty on an operation that declares none") {
         val schema = """
            type Prompt inherits String
            type Answer inherits String
            service LlmService {
               operation sendToLlm(prompt: Prompt): Answer
            }
         """.compiled()
         schema.service("LlmService").operation("sendToLlm").typeArguments.shouldBeEmpty()
      }

      it("writes a generic operation back out as taxi") {
         val schema = """
            type Prompt inherits String
            service LlmService {
               operation <T, A> sendToLlm(prompt: Prompt, context: A): T[]
            }
         """.compiled()
         val generated = SchemaWriter().generateSchemas(listOf(schema)).single()
         generated.shouldContain("operation <T, A> sendToLlm(  prompt : Prompt,  context : A ) : T[]")
         val operation = generated.compiled().service("LlmService").operation("sendToLlm")
         operation.typeArguments.map { it.declaredName }.shouldBe(listOf("T", "A"))
      }

      it("rejects type arguments on an intent") {
         """
         type Prompt inherits String
         type Answer inherits String
         intent <T> Ask(Prompt): Answer
         """.validated()
            .shouldContainMessage("Intents do not support type arguments")
      }
   }

   describe("calling a generic operation") {
      it("returns the named type supplied as the type argument") {
         val (schema, query) = """
            type Prompt inherits String
            model ChurnResult {
               score: RiskScore inherits Int
            }
            service LlmService {
               operation <T> sendToLlm(prompt: Prompt): T
            }
         """.compiledWithQuery(
            """
            find {
               churn: LlmService::sendToLlm<ChurnResult>("Assess the churn risk")
            }
            """.trimIndent()
         )
         val field = query.returnType.asA<ObjectType>().field("churn")
         field.type.shouldBe(schema.type("ChurnResult"))
         val expression = field.accessor.shouldBeInstanceOf<OperationInvocationExpression>()
         expression.returnType.shouldBe(schema.type("ChurnResult"))
         val operation = expression.member.shouldBeInstanceOf<Operation>()
         operation.returnType.shouldBe(schema.type("ChurnResult"))
         // The operation called is still known to be generic
         operation.typeArguments.map { it.declaredName }.shouldBe(listOf("T"))
      }

      it("returns the anonymous type supplied as the type argument") {
         val (schema, query) = """
            type Prompt inherits String
            type RiskScore inherits Int
            type Rationale inherits String
            model Customer {
               notes: CustomerNotes inherits String
            }
            service LlmService {
               operation <T> sendToLlm(prompt: Prompt, notes: CustomerNotes): T
            }
         """.compiledWithQuery(
            """
            find { Customer[] } as {
               churn: LlmService::sendToLlm<{ score: RiskScore, rationale: Rationale }>("Assess the churn risk", CustomerNotes)
            }[]
            """.trimIndent()
         )
         val projectedType = query.projectedObjectType!!
         val churnType = projectedType.field("churn").type.shouldBeInstanceOf<ObjectType>()
         churnType.anonymous.shouldBe(true)
         churnType.field("score").type.shouldBe(schema.type("RiskScore"))
         churnType.field("rationale").type.shouldBe(schema.type("Rationale"))
         projectedType.field("churn").accessor.shouldBeInstanceOf<OperationInvocationExpression>()
            .inputs.size.shouldBe(2)
      }

      it("returns an array when the type argument is an anonymous array type") {
         val (schema, query) = """
            type Prompt inherits String
            type Ticker inherits String
            type Thesis inherits String
            service LlmService {
               operation <T> sendToLlm(prompt: Prompt): T
            }
         """.compiledWithQuery(
            """
            find {
               stocks: LlmService::sendToLlm<{ ticker: Ticker, thesis: Thesis }[]>("Five stocks exposed to copper prices")
            }
            """.trimIndent()
         )
         val stockType = query.returnType.asA<ObjectType>().field("stocks").type
            .shouldBeInstanceOf<ArrayType>().memberType.shouldBeInstanceOf<ObjectType>()
         stockType.field("ticker").type.shouldBe(schema.type("Ticker"))
         stockType.field("thesis").type.shouldBe(schema.type("Thesis"))
      }

      it("can be called at the start of a query, and the result projected") {
         val (schema, query) = """
            type Prompt inherits String
            type Ticker inherits String
            type Thesis inherits String
            type LastTradedPrice inherits Decimal
            service LlmService {
               operation <T> sendToLlm(prompt: Prompt): T
            }
         """.compiledWithQuery(
            """
            find { LlmService::sendToLlm<{ ticker: Ticker, thesis: Thesis }[]>("Five stocks exposed to copper prices") } as {
               ticker: Ticker
               price: LastTradedPrice
            }[]
            """.trimIndent()
         )
         val expression = query.discoveryType!!.expression.shouldBeInstanceOf<OperationInvocationExpression>()
         val stockType = expression.returnType
            .shouldBeInstanceOf<ArrayType>().memberType.shouldBeInstanceOf<ObjectType>()
         stockType.field("ticker").type.shouldBe(schema.type("Ticker"))
         stockType.field("thesis").type.shouldBe(schema.type("Thesis"))
         query.projectedObjectType!!.field("price").type.shouldBe(schema.type("LastTradedPrice"))
      }

      it("replaces the type argument in an array return type") {
         val (schema, query) = """
            type Prompt inherits String
            type Ticker inherits String
            service LlmService {
               operation <T> listFromLlm(prompt: Prompt): T[]
            }
         """.compiledWithQuery(
            """
            find {
               tickers: LlmService::listFromLlm<Ticker>("Five stocks exposed to copper prices")
            }
            """.trimIndent()
         )
         query.returnType.asA<ObjectType>().field("tickers").type
            .shouldBeInstanceOf<ArrayType>().memberType.shouldBe(schema.type("Ticker"))
      }

      it("binds each type argument in the order declared") {
         val (schema, query) = """
            type Ticker inherits String
            type CompanyName inherits String
            service Transformer {
               operation <T, A> transform(input: A): T
            }
         """.compiledWithQuery(
            """
            find {
               ticker: Transformer::transform<Ticker, CompanyName>(CompanyName)
            }
            """.trimIndent()
         )
         val expression = query.returnType.asA<ObjectType>().field("ticker").accessor
            .shouldBeInstanceOf<OperationInvocationExpression>()
         expression.returnType.shouldBe(schema.type("Ticker"))
         expression.member.parameters.single().type.shouldBe(schema.type("CompanyName"))
      }

      it("checks arguments against parameters that use the type argument") {
         val exception = """
            service EchoService {
               operation <T> echo(input: T): T
            }
         """.compiledWithQueryProducingCompilationException(
            """
            find {
               echoed: EchoService::echo<Int>("hello")
            }
            """.trimIndent()
         )
         exception.errors.shouldContainMessage("Type mismatch. Type of lang.taxi.String is not assignable to type lang.taxi.Int")
      }

      it("requires the type arguments to be supplied") {
         val exception = """
            type Prompt inherits String
            service LlmService {
               operation <T> sendToLlm(prompt: Prompt): T
            }
         """.compiledWithQueryProducingCompilationException(
            """
            find {
               churn: LlmService::sendToLlm("Assess the churn risk")
            }
            """.trimIndent()
         )
         exception.errors.shouldContainMessage("LlmService::sendToLlm declares type arguments <T>, which must all be supplied. eg: LlmService::sendToLlm<T>(...)")
      }

      it("rejects the wrong number of type arguments") {
         val exception = """
            type Prompt inherits String
            type Answer inherits String
            service LlmService {
               operation <T> sendToLlm(prompt: Prompt): T
            }
         """.compiledWithQueryProducingCompilationException(
            """
            find {
               churn: LlmService::sendToLlm<Answer, Answer>("Assess the churn risk")
            }
            """.trimIndent()
         )
         exception.errors.shouldContainMessage("LlmService::sendToLlm declares type arguments <T>, which must all be supplied. eg: LlmService::sendToLlm<T>(...)")
      }

      it("rejects type arguments on an operation that declares none") {
         val exception = """
            type Prompt inherits String
            type Answer inherits String
            service LlmService {
               operation sendToLlm(prompt: Prompt): Answer
            }
         """.compiledWithQueryProducingCompilationException(
            """
            find {
               churn: LlmService::sendToLlm<Answer>("Assess the churn risk")
            }
            """.trimIndent()
         )
         exception.errors.shouldContainMessage("LlmService::sendToLlm does not take type arguments")
      }

      it("rejects a generic operation in a call statement, as the type arguments can't be supplied") {
         val exception = """
            type Prompt inherits String
            service LlmService {
               write operation <T> sendToLlm(prompt: Prompt): T
            }
         """.compiledWithQueryProducingCompilationException(
            """
            given { prompt: Prompt = "Assess the churn risk" }
            call LlmService::sendToLlm
            """.trimIndent()
         )
         exception.errors.shouldContainMessage("Operation LlmService::sendToLlm takes type arguments, so can't be used in a call statement")
      }
   }
})
