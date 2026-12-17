package lang.taxi

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.string.shouldContain

/**
 * A lambda passed to a function has one input for each value the function passes it.
 * The inputs' types aren't checked against those values: each input is looked up, starting from
 * the value in its position.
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

   describe("functions that pass one value") {
      it("one input, of the element's type") {
         "find { InventoryReport[].filter((InventoryReport) -> StockLevel > 20) }".shouldCompile()
      }
      it("one input the element holds") {
         "find { InventoryReport[].filter((StockLevel) -> StockLevel > 20) }".shouldCompile()
      }
      it("one input the element doesn't hold, which is looked up") {
         "find { InventoryReport[].filter((TotalValue) -> TotalValue > 20) }".shouldCompile()
      }
      it("one input that isn't assignable from a primitive element, which is looked up") {
         "find { Int[].filter((ProductName) -> ProductName == 'a') }".shouldCompile()
      }
      it("other values read by type in the body") {
         "find { total: TotalValue = InventoryReport[].sum((InventoryReport) -> Price * StockLevel) }".shouldCompile()
      }
      it("two inputs is an error") {
         "find { total: TotalValue = InventoryReport[].sum((Price, StockLevel) -> Price * StockLevel) }"
            .shouldFailWith("sum passes 1 value (InventoryReport), so this lambda takes 1 input, but it has 2. Read any other values by type in the lambda's body")
      }
      it("two inputs is an error without a typed field") {
         "find { InventoryReport[].map((Price, StockLevel) -> Price * StockLevel) }"
            .shouldFailWith("map passes 1 value", "takes 1 input, but it has 2")
      }
   }

   describe("functions that pass several values") {
      it("one input per value") {
         "find { InventoryReport[].fold(0, (InventoryReport, Int) -> Int + 1) }".shouldCompile()
      }
      it("named inputs") {
         "find { InventoryReport[].fold(0, (item: InventoryReport, count: Int) -> count + 1) }".shouldCompile()
      }
      it("inputs that aren't the values' types, which are looked up") {
         "find { InventoryReport[].fold(0, (ProductName, total: Decimal) -> total + 1) }".shouldCompile()
      }
      it("too few inputs is an error") {
         "find { InventoryReport[].fold(0, (InventoryReport) -> StockLevel + 1) }"
            .shouldFailWith("fold passes 2 values", "takes 2 inputs, but it has 1")
      }
      it("too many inputs is an error") {
         "find { InventoryReport[].fold(0, (InventoryReport, Int, Price) -> Int + 1) }"
            .shouldFailWith("fold passes 2 values", "takes 2 inputs, but it has 3")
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
