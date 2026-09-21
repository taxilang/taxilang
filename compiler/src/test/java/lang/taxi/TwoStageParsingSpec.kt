package lang.taxi

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldEndWith
import io.kotest.matchers.string.shouldStartWith
import lang.taxi.messages.Severity

/**
 * The parser makes a first pass using SLL prediction, and only re-parses using
 * full LL prediction if the first pass gives up.
 *
 * These tests check that both passes are reachable, and that source with syntax
 * errors still reports the same messages it did when there was only one pass.
 */
class TwoStageParsingSpec : DescribeSpec({
   describe("parsing valid source") {
      it("should compile a model") {
         val model = """
            model Person {
               firstName : FirstName inherits String
               lastName : String
            }
         """.compiled()
            .model("Person")
         model.field("firstName").type.qualifiedName.shouldBe("FirstName")
         model.field("lastName").type.qualifiedName.shouldBe("lang.taxi.String")
      }

      it("should compile union and intersection types") {
         """
            type A inherits String
            type B inherits String
            model Foo {
               union : A | B
               intersection : A & B
            }
         """.validated()
            .filter { it.severity == Severity.ERROR }
            .shouldBeEmpty()
      }
   }

   describe("parsing invalid source") {
      it("should report an unclosed model body") {
         val errors = """type Foo {
   name : String
""".validated()
            .filter { it.severity == Severity.ERROR }
         errors.shouldHaveSize(1)
         errors[0].detailMessage.shouldBe("mismatched input '<EOF>' expecting {'}', ','}")
         errors[0].line.shouldBe(3)
         errors[0].char.shouldBe(0)
      }

      it("should report an incomplete inherits declaration") {
         val errors = """type Foo inherits""".validated()
            .filter { it.severity == Severity.ERROR }
         errors.shouldHaveSize(1)
         errors[0].detailMessage.shouldStartWith("missing {")
         errors[0].detailMessage.shouldEndWith("} at '<EOF>'")
         errors[0].line.shouldBe(1)
         errors[0].char.shouldBe(17)
      }

      it("should report a single error when valid declarations precede the broken one") {
         val errors = """type Good inherits String
type Foo {
   name : String
""".validated()
            .filter { it.severity == Severity.ERROR }
         errors.shouldHaveSize(1)
         errors[0].detailMessage.shouldBe("mismatched input '<EOF>' expecting {'}', ','}")
         errors[0].line.shouldBe(4)
      }
   }
})
