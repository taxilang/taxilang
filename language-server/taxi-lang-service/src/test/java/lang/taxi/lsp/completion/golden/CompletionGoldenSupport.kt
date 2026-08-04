package lang.taxi.lsp.completion.golden

import org.eclipse.lsp4j.Position
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Support code for the golden-file completion corpus.
 *
 * A "case" is a single YAML file under `src/test/resources/completion-cases/<feature>/<name>.yaml`.
 * See [CompletionCaseParser] for the (deliberately small) YAML subset supported, and
 * `CompletionGoldenSpec` for how cases are executed and asserted.
 *
 * This code has zero third-party YAML/JSON dependencies on purpose: the completion module's test
 * classpath ships no YAML parser, and the corpus must not add production/build dependencies. The
 * parser therefore understands only the fixed shape these cases use.
 */

const val CARET = "<caret>"

/**
 * A parsed completion case.
 *
 * @param name            feature/case identifier, derived from the path (e.g. "field-type/model-field-type")
 * @param file            the source .yaml file (used by the regenerator to write back)
 * @param sourceWithCaret the raw `source:` text, still containing exactly one [CARET] marker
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
      val idx = sourceWithCaret.indexOf(CARET)
      require(idx >= 0) { "Case '$name' has no $CARET marker in its source" }
      require(sourceWithCaret.indexOf(CARET, idx + CARET.length) < 0) {
         "Case '$name' has more than one $CARET marker; exactly one is required"
      }
      val before = sourceWithCaret.substring(0, idx)
      val line = before.count { it == '\n' }
      val lastNewline = before.lastIndexOf('\n')
      val char = if (lastNewline < 0) before.length else before.length - lastNewline - 1
      caretPosition = Position(line, char)
      documentText = before + sourceWithCaret.substring(idx + CARET.length)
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

/**
 * Locates and loads all cases in the corpus.
 *
 * Read/write happens against the real source tree under `src/test/resources` (not the copied
 * `target/test-classes`) so that (a) edits to a .yaml are picked up without a rebuild and
 * (b) the regenerator writes back to the source of truth.
 */
object CompletionCaseLoader {
   private const val CORPUS = "completion-cases"

   fun casesDir(): Path {
      val onClasspath = javaClass.getResource("/$CORPUS")
         ?: error(
            "Could not find /$CORPUS on the test classpath. " +
               "Expected case files under src/test/resources/$CORPUS."
         )
      val targetPath = Paths.get(onClasspath.toURI())
      // target/test-classes/completion-cases  ->  src/test/resources/completion-cases
      val srcCandidate = Paths.get(
         targetPath.toString().replace(
            "${File.separator}target${File.separator}test-classes${File.separator}",
            "${File.separator}src${File.separator}test${File.separator}resources${File.separator}"
         )
      )
      return if (Files.exists(srcCandidate)) srcCandidate else targetPath
   }

   fun loadAll(): List<CompletionCase> {
      val root = casesDir()
      return Files.walk(root)
         .filter { Files.isRegularFile(it) && it.toString().endsWith(".yaml") }
         .sorted()
         .map { path ->
            val relative = root.relativize(path).toString()
               .removeSuffix(".yaml")
               .replace(File.separatorChar, '/')
            CompletionCaseParser.parse(relative, path.toFile())
         }
         .toList()
   }
}
