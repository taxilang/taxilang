package lang.taxi

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.types.shouldBeInstanceOf
import lang.taxi.expressions.ExtensionFunctionExpression
import lang.taxi.expressions.LambdaExpression
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.string.shouldContain

/**
 * A lambda's inputs are checked against the values the function passes it,
 * and each input records which of those values it takes (LambdaExpression.argumentIndexes).
 */
class LambdaInputRulesSpec : DescribeSpec({
   val schema = """
      type Price inherits Decimal
      type StockLevel inherits Int
      type ProductName inherits String
      type TotalValue inherits Decimal
      closed model InventoryReport {
         ProductTitle : ProductName
         Stock_Level : StockLevel
         UnitCost : Price
      }
      service WarehouseData {
         operation getInventory():InventoryReport[]
      }
   """.trimIndent()

   fun errorsFor(query: String): List<CompilationError> {
      val (messages, _) = Compiler(source = query, importSources = listOf(schema.compiled())).queriesWithErrorMessages()
      return messages.filter { it.severity == lang.taxi.messages.Severity.ERROR }
   }

   fun String.shouldCompile() {
      errorsFor(this).map { it.detailMessage }.shouldBeEmpty()
   }

   fun lambdaIn(field: String): LambdaExpression {
      val (_, query) = schema.compiledWithQuery("find { InventoryReport[] } as { $field }")
      val expression = query.projectedObjectType!!.field("result").accessor.shouldBeInstanceOf<ExtensionFunctionExpression>()
      return expression.functionExpression.function.inputs.filterIsInstance<LambdaExpression>().single()
   }

   fun String.shouldFailWith(vararg fragments: String) {
      val errors = errorsFor(this)
      errors.shouldHaveSize(1)
      fragments.forEach { errors.single().detailMessage.shouldContain(it) }
   }

   describe("which value each input takes") {
      it("every input takes the one value sum passes") {
         lambdaIn("result: TotalValue = InventoryReport[].sum((Price, StockLevel) -> Price * StockLevel)")
            .argumentIndexes.shouldContainExactly(0, 0)
      }
      it("each input takes the value in its position when fold passes several") {
         lambdaIn("result: Int = InventoryReport[].fold(0, (item: InventoryReport, count: Int) -> count + 1)")
            .argumentIndexes.shouldContainExactly(0, 1)
      }
   }

   describe("functions that pass one value") {
      it("sum with two inputs into a typed field") {
         "find { total: TotalValue = InventoryReport[].sum((Price, StockLevel) -> Price * StockLevel) }".shouldCompile()
      }
      it("sum with two inputs, no typed field") {
         "find { InventoryReport[].sum((Price, StockLevel) -> Price * StockLevel) }".shouldCompile()
      }
      it("map with two inputs") {
         "find { InventoryReport[].map((Price, StockLevel) -> Price * StockLevel) }".shouldCompile()
      }
      it("an input the element holds") {
         "find { InventoryReport[].filter((StockLevel) -> StockLevel > 20) }".shouldCompile()
      }
      it("an input that may be found from the element") {
         "find { InventoryReport[].filter((TotalValue) -> TotalValue > 20) }".shouldCompile()
      }
      it("an input of the primitive element's type") {
         "find { Int[].filter((Int) -> Int > 2) }".shouldCompile()
      }
      it("an input a primitive element is assignable to") {
         "find { Int[].filter((StockLevel) -> StockLevel > 2) }".shouldCompile()
      }
      it("an input a primitive element isn't assignable to is an error") {
         "find { Int[].filter((ProductName) -> ProductName == 'a') }"
            .shouldFailWith("Input ProductName can never have a value: filter passes Int, which isn't assignable to ProductName and holds no other values")
      }
   }

   describe("functions that pass several values") {
      it("one input per value") {
         "find { InventoryReport[].fold(0, (InventoryReport, Int) -> Int + 1) }".shouldCompile()
      }
      it("named inputs") {
         "find { InventoryReport[].fold(0, (item: InventoryReport, count: Int) -> count + 1) }".shouldCompile()
      }
      it("too few inputs is an error") {
         "find { InventoryReport[].fold(0, (InventoryReport) -> StockLevel + 1) }".shouldFailWith("fold passes 2 values", "needs 2 inputs, but it has 1")
      }
      it("too many inputs is an error") {
         "find { InventoryReport[].fold(0, (InventoryReport, Int, Price) -> Int + 1) }".shouldFailWith("fold passes 2 values", "needs 2 inputs, but it has 3")
      }
      it("an accumulator that's assignable to the input") {
         "find { InventoryReport[].fold(0, (item: InventoryReport, count: StockLevel) -> count + 1) }".shouldCompile()
      }
      it("an accumulator that isn't assignable to the input is an error") {
         "find { InventoryReport[].fold(0, (item: InventoryReport, name: ProductName) -> name) }"
            .shouldFailWith("Input ProductName can never have a value: fold passes Int as value 2, which isn't assignable to ProductName")
      }
      it("an Int accumulator isn't assignable to a Decimal") {
         "find { InventoryReport[].fold(0, (item: InventoryReport, total: Decimal) -> total + item.UnitCost) }"
            .shouldFailWith("Input Decimal can never have a value: fold passes Int as value 2")
      }
      it("a Decimal accumulator with a Decimal initial value") {
         "find { InventoryReport[].fold(0.0, (item: InventoryReport, total: Decimal) -> total + item.UnitCost) }".shouldCompile()
      }
      it("an input that may be found from a model value") {
         "find { InventoryReport[].fold(0, (ProductName, Int) -> Int + 1) }".shouldCompile()
      }
   }

   describe("inputs of the same type") {
      it("two unnamed inputs of the same type is an error") {
         "find { Int[].reduce((Int, Int) -> Int + Int) }".shouldFailWith("Name them")
      }
      it("two named inputs of the same type") {
         "find { Int[].reduce((a: Int, b: Int) -> a + b) }".shouldCompile()
      }
      it("two named inputs of the same type, in parentheses") {
         "find { Int[].reduce(((a: Int, b: Int) -> a + b)) }".shouldCompile()
      }
      it("two unnamed arrays of different member types") {
         "find { InventoryReport[].fold(Int[], (InventoryReport, Int[]) -> Int[]) }".shouldCompile()
      }
   }

   describe("functions declared in a schema") {
      it("are checked the same way") {
         val schema = """
            type StockLevel inherits Int
            declare extension function <T> countWhere(items: T[], callback: (T, Int) -> Boolean): Int
         """.trimIndent()
         val (messages, _) = Compiler(
            source = "find { Int[].countWhere((Int) -> Int > 2) }",
            importSources = listOf(schema.compiled())
         ).queriesWithErrorMessages()
         messages.filter { it.severity == lang.taxi.messages.Severity.ERROR }
            .map { it.detailMessage }
            .single()
            .shouldContain("countWhere passes 2 values")
      }
   }
})
