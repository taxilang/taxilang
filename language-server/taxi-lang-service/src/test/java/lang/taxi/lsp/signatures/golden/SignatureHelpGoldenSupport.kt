package lang.taxi.lsp.signatures.golden

import lang.taxi.lsp.golden.GoldenCaseYaml
import lang.taxi.lsp.golden.loadGoldenCases
import lang.taxi.lsp.golden.splitCaret
import org.eclipse.lsp4j.Position
import java.io.File

/**
 * Support code for the golden-file signature-help corpus.
 *
 * A "case" is a single YAML file under `src/test/resources/signature-help-cases/<feature>/<name>.yaml`:
 *
 * ```yaml
 * # leading comments allowed
 * source: |
 *   <taxi text, indented; must contain exactly one <caret> marker>
 * otherSources:            # optional
 *   "other.taxi": |
 *     <content>
 * expect:
 *   label: "max(collection: T[], callback: (T) -> A)"   # the offered signature's label
 *   activeParameter: 1                                   # optional: the highlighted parameter
 * ```
 *
 * or, for positions where no signature should be offered:
 *
 * ```yaml
 * expect:
 *   none: true
 * ```
 */
data class SignatureHelpCase(
   val name: String,
   val file: File,
   val sourceWithCaret: String,
   val otherSources: Map<String, String>,
   /** When true, no signatures may be offered at the caret. Mutually exclusive with [expectedLabel]. */
   val expectNone: Boolean,
   val expectedLabel: String?,
   val expectedActiveParameter: Int?
) {
   /** The document text with the caret marker stripped out. */
   val documentText: String
   /** The LSP position (0-based line, 0-based char) where the caret marker was. */
   val caretPosition: Position

   init {
      val caretSource = splitCaret(name, sourceWithCaret)
      documentText = caretSource.documentText
      caretPosition = caretSource.caretPosition
      require(expectNone != (expectedLabel != null)) {
         "Case '$name' must declare exactly one of `expect.label` or `expect.none: true`"
      }
   }
}

object SignatureHelpCaseParser {

   fun parse(name: String, file: File): SignatureHelpCase {
      val lines = file.readText().split("\n")
      var i = 0

      var source: String? = null
      val otherSources = LinkedHashMap<String, String>()
      var none = false
      var label: String? = null
      var activeParameter: Int? = null

      while (i < lines.size) {
         val raw = lines[i]
         if (raw.isBlank() || GoldenCaseYaml.isComment(raw)) {
            i++
            continue
         }
         require(GoldenCaseYaml.indentOf(raw) == 0) { "[$name] unexpected indentation at top level: '$raw'" }
         val key = raw.trim()
         when {
            key == "source: |" -> {
               val (content, next) = GoldenCaseYaml.readBlockScalar(lines, i + 1, 0)
               source = content
               i = next
            }

            key == "otherSources:" -> {
               val (map, next) = GoldenCaseYaml.readOtherSources(lines, i + 1, name)
               otherSources.putAll(map)
               i = next
            }

            key == "expect:" -> {
               i++
               while (i < lines.size) {
                  val childRaw = lines[i]
                  if (childRaw.isBlank() || GoldenCaseYaml.isComment(childRaw)) {
                     i++
                     continue
                  }
                  if (GoldenCaseYaml.indentOf(childRaw) == 0) break
                  val child = childRaw.trim()
                  when {
                     child.startsWith("label:") ->
                        label = GoldenCaseYaml.parseScalar(child.substringAfter("label:").trim())

                     child.startsWith("activeParameter:") ->
                        activeParameter = child.substringAfter("activeParameter:").trim().toInt()

                     child.startsWith("none:") ->
                        none = child.substringAfter("none:").trim().toBoolean()

                     else -> error("[$name] unknown key in expect block: '$child'")
                  }
                  i++
               }
            }

            else -> error("[$name] unknown top-level key: '$key'")
         }
      }

      requireNotNull(source) { "[$name] is missing a 'source:' block" }

      return SignatureHelpCase(
         name = name,
         file = file,
         sourceWithCaret = source,
         otherSources = otherSources,
         expectNone = none,
         expectedLabel = label,
         expectedActiveParameter = activeParameter
      )
   }
}

/** Locates and loads all cases in the corpus. */
object SignatureHelpCaseLoader {
   fun loadAll(): List<SignatureHelpCase> = loadGoldenCases("signature-help-cases", SignatureHelpCaseParser::parse)
}
