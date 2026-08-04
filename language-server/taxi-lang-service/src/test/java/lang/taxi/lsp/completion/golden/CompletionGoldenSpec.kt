package lang.taxi.lsp.completion.golden

import io.kotest.core.spec.style.DescribeSpec
import lang.taxi.lsp.document
import lang.taxi.lsp.documentServiceFor
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.CompletionParams
import java.io.File
import java.nio.file.Files

/**
 * Golden-file completion corpus.
 *
 * Each YAML file under `src/test/resources/completion-cases/<feature>/<name>.yaml` becomes an
 * individually-named test. The harness reproduces exactly what `TaxiTextDocumentService.completion()`
 * does: it stands up a real [lang.taxi.lsp.TaxiTextDocumentService] over a temp workspace, compiles
 * synchronously, and invokes completion at the `<caret>` marker.
 *
 * Each case asserts the completions expected at its caret. A case's comment states what it
 * demonstrates and, where relevant, why.
 *
 * ## Regenerating expectations
 * After an intentional behaviour change, refresh every case's `expect.contains` from actual output:
 *
 * ```
 * ./mvnw test -pl language-server/taxi-lang-service \
 *   -Dtest='*CompletionGoldenSpec*' -Dtaxi.lsp.completion.regenerate=true
 * ```
 *
 * In regenerate mode the spec REWRITES each case's `contains` list (sorted, de-duplicated) from the
 * actual results instead of asserting, preserving `source`, `otherSources`, `absent`, `exact`,
 * `imports` and all comments. Review the resulting diff before committing.
 */
class CompletionGoldenSpec : DescribeSpec({

   val regenerate = System.getProperty("taxi.lsp.completion.regenerate") == "true"
   val cases = CompletionCaseLoader.loadAll()

   describe("golden completion corpus") {
      if (regenerate) {
         it("!REGENERATING expectations - not asserting (remove -Dtaxi.lsp.completion.regenerate to assert)") {}
      }

      cases.forEach { case ->
         it(case.name) {
            val outcome = runCompletion(case)

            if (regenerate) {
               // In regenerate mode we never assert; we rewrite expectations from actual output.
               if (outcome.threw) {
                  // Can't produce a label set - leave the file untouched, surface the crash by name.
                  System.err.println("[regenerate] '${case.name}' threw and was left unchanged: ${outcome.error}")
               } else {
                  case.rewriteContains(outcome.labels)
               }
               return@it
            }

            assertCase(case, outcome)
         }
      }
   }
})

private class CompletionOutcome(
   val items: List<CompletionItem>,
   val threw: Boolean,
   val error: Throwable?
) {
   val labels: List<String> get() = items.map { it.label }
}

/**
 * Reproduces `TaxiTextDocumentService.completion()`: writes the case into a temp workspace,
 * forces a synchronous compile, then completes at the caret.
 */
private fun runCompletion(case: CompletionCase): CompletionOutcome {
   val dir = Files.createTempDirectory("completion-case").toFile()
   dir.deleteOnExit()
   val mainFileName = "source.taxi"
   File(dir, mainFileName).writeText(case.documentText)
   case.otherSources.forEach { (name, content) ->
      val f = File(dir, name)
      f.parentFile.mkdirs()
      f.writeText(content)
   }

   val (service, workspaceRoot) = documentServiceFor(dir.toURI().toURL())
   // Compile synchronously so completion sees a stable snapshot (mirrors the disabled CompletionTest).
   service.forceCompilationNow()

   return try {
      val result = service.completion(
         CompletionParams(workspaceRoot.document(mainFileName), case.caretPosition)
      ).get()
      // .taxi documents always resolve to the left (item list) branch.
      val items = result.left ?: emptyList()
      CompletionOutcome(items, threw = false, error = null)
   } catch (e: Throwable) {
      CompletionOutcome(emptyList(), threw = true, error = e)
   }
}

private fun assertCase(case: CompletionCase, outcome: CompletionOutcome) {
   if (case.expectThrows) {
      if (!outcome.threw) {
         throw AssertionError(
            "[${case.name}] expected completion to throw at the caret, but it returned " +
               "${outcome.items.size} item(s): ${outcome.labels.sorted()}"
         )
      }
      return
   }

   if (outcome.threw) {
      throw AssertionError(
         "[${case.name}] completion threw unexpectedly at the caret. " +
            "If throwing is the expected behaviour, set `expectThrows: true` in the case.",
         outcome.error
      )
   }

   val actualLabels = outcome.labels
   val actualSet = actualLabels.toSet()

   val missing = case.expectContains.filterNot { actualSet.contains(it) }
   if (missing.isNotEmpty()) {
      throw AssertionError(
         "[${case.name}] missing expected label(s): $missing\n" +
            "  actual labels: ${actualSet.sorted()}"
      )
   }

   val presentButAbsent = case.expectAbsent.filter { actualSet.contains(it) }
   if (presentButAbsent.isNotEmpty()) {
      throw AssertionError(
         "[${case.name}] label(s) that must be absent were present: $presentButAbsent\n" +
            "  actual labels: ${actualSet.sorted()}"
      )
   }

   if (case.exact) {
      val expectedSet = case.expectContains.toSet()
      val extra = actualSet - expectedSet
      val absent = expectedSet - actualSet
      if (extra.isNotEmpty() || absent.isNotEmpty()) {
         throw AssertionError(
            "[${case.name}] exact match failed.\n" +
               "  unexpected extra labels: ${extra.sorted()}\n" +
               "  expected-but-missing:    ${absent.sorted()}"
         )
      }
   }

   case.imports.forEach { (label, expectedImport) ->
      val item = outcome.items.firstOrNull { it.label == label }
         ?: throw AssertionError(
            "[${case.name}] import assertion refers to label '$label' which was not offered.\n" +
               "  actual labels: ${actualSet.sorted()}"
         )
      val editTexts = item.additionalTextEdits?.map { it.newText } ?: emptyList()
      if (expectedImport.isEmpty()) {
         val imports = editTexts.filter { it.startsWith("import ") }
         if (imports.isNotEmpty()) {
            throw AssertionError("[${case.name}] label '$label' should carry NO import edit, but had: $imports")
         }
      } else {
         if (!editTexts.contains(expectedImport)) {
            throw AssertionError(
               "[${case.name}] label '$label' should carry import edit '${expectedImport.trimEnd()}\\n', " +
                  "but additionalTextEdits were: $editTexts"
            )
         }
      }
   }
}
