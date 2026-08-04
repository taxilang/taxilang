package lang.taxi.lsp.signatures.golden

import io.kotest.core.spec.style.DescribeSpec
import lang.taxi.lsp.document
import lang.taxi.lsp.documentServiceFor
import org.eclipse.lsp4j.SignatureHelp
import org.eclipse.lsp4j.SignatureHelpParams
import java.io.File
import java.nio.file.Files

/**
 * Golden-file signature-help corpus.
 *
 * Each YAML file under `src/test/resources/signature-help-cases/<feature>/<name>.yaml` becomes an
 * individually-named test. The harness reproduces exactly what `TaxiTextDocumentService.signatureHelp()`
 * does: it stands up a real [lang.taxi.lsp.TaxiTextDocumentService] over a temp workspace, compiles
 * synchronously, and requests signature help at the `<caret>` marker.
 *
 * Each case asserts the signature (label, and optionally the highlighted parameter) expected at its
 * caret, or that no signature is offered. A case's comment states what it demonstrates.
 */
class SignatureHelpGoldenSpec : DescribeSpec({

   val cases = SignatureHelpCaseLoader.loadAll()

   describe("golden signature-help corpus") {
      cases.forEach { case ->
         it(case.name) {
            val help = runSignatureHelp(case)
            assertCase(case, help)
         }
      }
   }
})

/**
 * Reproduces `TaxiTextDocumentService.signatureHelp()`: writes the case into a temp workspace,
 * forces a synchronous compile, then requests signature help at the caret.
 */
private fun runSignatureHelp(case: SignatureHelpCase): SignatureHelp {
   val dir = Files.createTempDirectory("signature-help-case").toFile()
   dir.deleteOnExit()
   val mainFileName = "source.taxi"
   File(dir, mainFileName).writeText(case.documentText)
   case.otherSources.forEach { (name, content) ->
      val f = File(dir, name)
      f.parentFile.mkdirs()
      f.writeText(content)
   }

   val (service, workspaceRoot) = documentServiceFor(dir.toURI().toURL())
   service.forceCompilationNow()

   return service.signatureHelp(
      SignatureHelpParams(workspaceRoot.document(mainFileName), case.caretPosition)
   ).get()
}

private fun assertCase(case: SignatureHelpCase, help: SignatureHelp) {
   val signatures = help.signatures ?: emptyList()

   if (case.expectNone) {
      if (signatures.isNotEmpty()) {
         throw AssertionError(
            "[${case.name}] expected no signatures at the caret, but got: ${signatures.map { it.label }}"
         )
      }
      return
   }

   if (signatures.size != 1) {
      throw AssertionError(
         "[${case.name}] expected exactly one signature at the caret, but got ${signatures.size}: " +
            signatures.map { it.label }
      )
   }

   val signature = signatures.single()
   if (signature.label != case.expectedLabel) {
      throw AssertionError(
         "[${case.name}] signature label mismatch.\n" +
            "  expected: ${case.expectedLabel}\n" +
            "  actual:   ${signature.label}"
      )
   }

   case.expectedActiveParameter?.let { expected ->
      if (help.activeParameter != expected) {
         throw AssertionError(
            "[${case.name}] activeParameter mismatch: expected $expected, actual ${help.activeParameter}"
         )
      }
   }
}
