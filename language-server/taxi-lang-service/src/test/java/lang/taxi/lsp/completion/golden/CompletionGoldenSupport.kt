package lang.taxi.lsp.completion.golden

import lang.taxi.lsp.golden.loadGoldenCases
import lang.taxi.lsp.golden.splitCaret
import org.eclipse.lsp4j.Position
import java.io.File

/**
 * Support code for the golden-file completion corpus.
 *
 * A "case" is a single YAML file under `src/test/resources/completion-cases/<feature>/<name>.yaml`.
 * See [CompletionCaseParser] for the (deliberately small) YAML subset supported, and
 * `CompletionGoldenSpec` for how cases are executed and asserted.
 */

/**
 * A parsed completion case.
 *
 * @param name            feature/case identifier, derived from the path (e.g. "field-type/model-field-type")
 * @param file            the source .yaml file (used by the regenerator to write back)
 * @param sourceWithCaret the raw `source:` text, still containing exactly one caret marker
 * @param otherSources    additional files (filename -> content) placed in the workspace
 * @param expectContains  labels that MUST be present (asserted as a subset by default)
 * @param expectAbsent    labels that must NOT be present
 * @param exact           when true, the actual label set must equal [expectContains] exactly
 * @param imports         label -> expected additionalTextEdit newText. Empty string means
 *                        "this item must carry no import edit".
 * @param expectThrows    when true, invoking completion at the caret is expected to throw
 *                        (used for positions where completion is expected to throw)
 */
data class CompletionCase(
   val name: String,
   val file: File,
   val sourceWithCaret: String,
   val otherSources: Map<String, String>,
   val expectContains: List<String>,
   val expectAbsent: List<String>,
   val exact: Boolean,
   val imports: Map<String, String>,
   val expectThrows: Boolean
) {
   /** The document text with the caret marker stripped out. */
   val documentText: String
   /** The LSP position (0-based line, 0-based char) where the caret marker was. */
   val caretPosition: Position

   init {
      val caretSource = splitCaret(name, sourceWithCaret)
      documentText = caretSource.documentText
      caretPosition = caretSource.caretPosition
   }

   /**
    * Regenerator: rewrite only the `expect.contains` list in-place, from the supplied labels,
    * preserving `source`, `otherSources`, `absent`, `exact`, `imports` and all comments.
    */
   fun rewriteContains(actualLabels: Collection<String>) {
      val newContains = actualLabels.toSortedSet().toList()
      val rewritten = CompletionCaseRegenerator.rewriteContains(file.readText(), newContains)
      file.writeText(rewritten)
   }
}

/** Locates and loads all cases in the corpus. */
object CompletionCaseLoader {
   fun loadAll(): List<CompletionCase> = loadGoldenCases("completion-cases", CompletionCaseParser::parse)
}
