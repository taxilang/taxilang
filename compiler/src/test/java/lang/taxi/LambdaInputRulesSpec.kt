package lang.taxi

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.string.shouldContain

/**
 * A lambda's inputs are checked against the values the function passes it.
 * See LambdaExpression.argumentIndexFor.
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

   fun String.shouldFailWith(vararg fragments: String) {
      val errors = errorsFor(this)
      errors.shouldHaveSize(1)
      fragments.forEach { errors.single().detailMessage.shouldContain(it) }
   }

   describe("one-argument callbacks take any number of inputs (R-04)") {
      it("sum with two inputs into a typed field") {
         "find { total: TotalValue = InventoryReport[].sum((Price, StockLevel) -> Price * StockLevel) }".shouldCompile()
      }
      it("sum with two inputs, no typed field") {
         "find { InventoryReport[].sum((Price, StockLevel) -> Price * StockLevel) }".shouldCompile()
      }
      it("map with two inputs") {
         "find { InventoryReport[].map((Price, StockLevel) -> Price * StockLevel) }".shouldCompile()
      }
      it("filter with one input drawn from the element") {
         "find { InventoryReport[].filter((StockLevel) -> StockLevel > 20) }".shouldCompile()
      }
   }

   describe("two-argument callbacks (R-06)") {
      it("fold with one input per argument") {
         "find { InventoryReport[].fold(0, (InventoryReport, Int) -> Int + 1) }".shouldCompile()
      }
      it("fold with named inputs") {
         "find { InventoryReport[].fold(0, (item: InventoryReport, count: Int) -> count + 1) }".shouldCompile()
      }
      it("fold with too few inputs is an error") {
         "find { InventoryReport[].fold(0, (InventoryReport) -> StockLevel + 1) }".shouldFailWith("fold passes 2 values", "needs 2 inputs, but it has 1")
      }
      it("fold with too many inputs is an error") {
         "find { InventoryReport[].fold(0, (InventoryReport, Int, Price) -> Int + 1) }".shouldFailWith("fold passes 2 values", "needs 2 inputs, but it has 3")
      }
      it("an input that can't come from a primitive argument is an error") {
         "find { InventoryReport[].fold(0, (InventoryReport, StockLevel) -> StockLevel + 1) }".shouldFailWith("StockLevel can't come from the Int that fold passes this input")
      }
      it("an input drawn from a model argument compiles") {
         "find { InventoryReport[].fold(0, (ProductName, Int) -> Int + 1) }".shouldCompile()
      }
      it("two unnamed inputs of the same type is an error") {
         "find { Int[].reduce((Int, Int) -> Int + Int) }".shouldFailWith("Name them")
      }
      it("two named inputs of the same type compiles") {
         "find { Int[].reduce((a: Int, b: Int) -> a + b) }".shouldCompile()
      }
      it("a Decimal accumulator needs a Decimal initial value") {
         "find { InventoryReport[].fold(0.0, (item: InventoryReport, total: Decimal) -> total + item.UnitCost) }".shouldCompile()
      }
      it("an Int accumulator can't be read as a Decimal") {
         "find { InventoryReport[].fold(0, (item: InventoryReport, total: Decimal) -> total + item.UnitCost) }".shouldFailWith("Decimal can't come from the Int")
      }
      it("two named inputs of the same type compiles when the lambda is in parentheses") {
         "find { Int[].reduce(((a: Int, b: Int) -> a + b)) }".shouldCompile()
      }
      it("a Decimal accumulator can't be read as an Int") {
         "find { InventoryReport[].fold(0.5, (item: InventoryReport, total: Int) -> total + 1) }".shouldFailWith("Int can't come from the Decimal")
      }
   }

   describe("one-argument callbacks over primitives") {
      it("an input that's the element's type compiles") {
         "find { Int[].filter((Int) -> Int > 2) }".shouldCompile()
      }
      it("an input that can't come from a primitive element is an error") {
         "find { Int[].filter((StockLevel) -> StockLevel > 2) }".shouldFailWith("StockLevel can't come from the Int that filter passes this input")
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
