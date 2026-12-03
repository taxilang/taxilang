package lang.taxi.lsp.highlighting

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import lang.taxi.lsp.document
import lang.taxi.lsp.documentServiceWithFiles

class PolicyTargetSemanticTokensSpec : DescribeSpec({
   val schema = """
      model Trade {}
      service PaymentService {
         operation transfer():Trade
      }
   """.trimIndent()

   /**
    * The type, service, operation and intent tokens in [source], in order.
    * Other identifiers are highlighted as plain names, so are left out.
    */
   fun targetTokenTypes(source: String): List<TaxiSemanticTokenType> {
      val (service, workspaceRoot) = documentServiceWithFiles(tempdir(), files = arrayOf("source.taxi" to source))
      val compilationResult = service.forceCompilationNow()
      return SemanticTokenService()
         .highlightTokens(compilationResult, null, workspaceRoot.document("source.taxi").uri)
         .map { it.tokenType }
         .filter {
            it in setOf(
               TaxiSemanticTokenType.TYPE,
               TaxiSemanticTokenType.SERVICE,
               TaxiSemanticTokenType.OPERATION,
               TaxiSemanticTokenType.INTENT
            )
         }
   }

   describe("policy targets") {
      it("highlights a type target as a type") {
         targetTokenTypes(
            """
            $schema
            policy TradePolicy against Trade { read { Trade } }
            """.trimIndent()
         ).shouldBe(listOf(TaxiSemanticTokenType.TYPE))
      }

      it("highlights a service target as a service") {
         targetTokenTypes(
            """
            $schema
            policy PaymentAccess against PaymentService { read { true } }
            """.trimIndent()
         ).shouldBe(listOf(TaxiSemanticTokenType.SERVICE))
      }

      it("highlights an intent target as an intent") {
         targetTokenTypes(
            """
            $schema
            write intent MoveMoney()
            policy MoveMoneyAccess against MoveMoney { true }
            """.trimIndent()
         // The first is the intent's declaration, the second the policy's target
         ).shouldBe(listOf(TaxiSemanticTokenType.INTENT, TaxiSemanticTokenType.INTENT))
      }

      it("highlights a member target as a service and an operation") {
         targetTokenTypes(
            """
            $schema
            policy TransferAccess against PaymentService::transfer { true }
            """.trimIndent()
         ).shouldBe(listOf(TaxiSemanticTokenType.SERVICE, TaxiSemanticTokenType.OPERATION))
      }

      it("highlights a service target as a service when the policy does not compile") {
         // A read rule on a service must return Boolean, so this policy has a compile error
         targetTokenTypes(
            """
            $schema
            policy PaymentAccess against PaymentService { read { 'hello' } }
            """.trimIndent()
         ).shouldBe(listOf(TaxiSemanticTokenType.SERVICE))
      }

      it("highlights an intent target as an intent when the policy does not compile") {
         // A write intent can't have a read rule, so this policy has a compile error
         targetTokenTypes(
            """
            $schema
            write intent MoveMoney()
            policy MoveMoneyAccess against MoveMoney { read { true } }
            """.trimIndent()
         // The first is the intent's declaration, the second the policy's target
         ).shouldBe(listOf(TaxiSemanticTokenType.INTENT, TaxiSemanticTokenType.INTENT))
      }

      it("highlights a type target as a type when the policy does not compile") {
         // A policy against a type must declare its rules in read { } or write { } blocks, so this policy has a compile error
         targetTokenTypes(
            """
            $schema
            policy TradePolicy against Trade { true }
            """.trimIndent()
         ).shouldBe(listOf(TaxiSemanticTokenType.TYPE))
      }

      it("does not fail while a member target is being typed") {
         targetTokenTypes(
            """
            $schema
            policy TransferAccess against PaymentService::
            """.trimIndent()
         ).shouldBe(listOf(TaxiSemanticTokenType.SERVICE))
      }

      it("does not fail on an unknown target") {
         targetTokenTypes(
            """
            $schema
            policy UnknownTarget against UnknownService::transfer { true }
            """.trimIndent()
         ).shouldBe(listOf(TaxiSemanticTokenType.SERVICE, TaxiSemanticTokenType.OPERATION))
      }
   }
})
