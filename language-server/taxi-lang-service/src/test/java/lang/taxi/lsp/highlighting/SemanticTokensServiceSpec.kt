package lang.taxi.lsp.highlighting

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import lang.taxi.lsp.LspServicesConfig
import lang.taxi.lsp.document
import lang.taxi.lsp.documentServiceFor
import lang.taxi.lsp.documentServiceWithFiles
import org.eclipse.lsp4j.SemanticTokensParams

class SemanticTokensServiceSpec :  DescribeSpec({
   it("should provide highlighting for a full file") {
      val (service, workspaceRoot) = documentServiceFor("test-scenarios/semantic-tokens-workspace")

      val completions = service.semanticTokensFull(
         SemanticTokensParams(
            workspaceRoot.document("trade.taxi"),
         )
      ).get()
   }

   /**
    * The length and token type of each highlighted token in a one-line [source], in order.
    * Tokens without a standard token type (eg: names that aren't classified) are shown as entityName.
    */
   fun highlightsOf(source: String): List<Pair<Int, String>> {
      val (service, workspaceRoot) = documentServiceWithFiles(tempdir(), LspServicesConfig(), "source.taxi" to source)
      service.forceCompilationNow()
      val data = service.semanticTokensFull(SemanticTokensParams(workspaceRoot.document("source.taxi"))).get().data
      return data.chunked(5).map { (_, _, length, tokenType, _) ->
         length to (SemanticTokenTypes.ALL.getOrNull(tokenType) ?: CustomSemanticTokenTypes.ENTITY_NAME)
      }
   }

   describe("concepts, intents and relationships") {
      it("highlights a concept declaration") {
         highlightsOf("concept Person {}").shouldBe(
            listOf("concept".length to "keyword", "Person".length to "interface")
         )
      }

      it("highlights an intent declaration") {
         highlightsOf("write intent Purchase()").shouldBe(
            listOf(
               "write".length to "keyword",
               "intent".length to "keyword",
               "Purchase".length to "function",
               // Brackets are highlighted as punctuation
               "(".length to "entityName",
               ")".length to "entityName"
            )
         )
      }

      it("highlights a relationship declaration") {
         highlightsOf("relationship knows: Person -> Person").shouldBe(
            listOf(
               "relationship".length to "keyword",
               "knows".length to "property",
               "Person".length to "entityName",
               "Person".length to "entityName"
            )
         )
      }

      it("highlights relationships in a concept body, listed on their own or narrowed, but not member types") {
         // The concept at the end is the one checked
         val highlights = highlightsOf(
            "type Isin inherits String concept Issuer {} relationship isIssuedBy relationship hasIssuer " +
               "concept Bond { Isin, isIssuedBy, hasIssuer -> Issuer }"
         )
         highlights.takeLast(6).shouldBe(
            listOf(
               "concept".length to "keyword",
               "Bond".length to "interface",
               "Isin".length to "entityName",
               "isIssuedBy".length to "property",
               "hasIssuer".length to "property",
               "Issuer".length to "entityName"
            )
         )
      }

      it("highlights a relationship that is projected with as the same way as one followed with ::") {
         val schema = "type LegalEntityName inherits String concept Issuer { LegalEntityName } " +
            "relationship isIssuedBy -> Issuer concept Bond { isIssuedBy } "
         val followed = highlightsOf(schema + "find { Bond } as { name: LegalEntityName? = isIssuedBy::LegalEntityName }")
         val projected = highlightsOf(schema + "find { Bond } as { name: LegalEntityName? = isIssuedBy as LegalEntityName }")
         // Each query ends: isIssuedBy, then `as` (a keyword) when projected, then LegalEntityName
         projected.dropLast(3).shouldBe(followed.dropLast(2))
         projected.takeLast(3).shouldBe(
            listOf(followed.takeLast(2)[0], "as".length to "keyword", followed.last())
         )
      }

      it("highlights satisfies as a keyword, but not a field that is called intent") {
         highlightsOf("model Friend satisfies Person { intent : Person }").shouldBe(
            listOf(
               "model".length to "keyword",
               "Friend".length to "entityName",
               "satisfies".length to "keyword",
               "Person".length to "entityName",
               "intent".length to "entityName",
               "Person".length to "entityName"
            )
         )
      }
   }
})
