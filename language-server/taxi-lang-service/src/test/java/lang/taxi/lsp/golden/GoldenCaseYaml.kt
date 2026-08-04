package lang.taxi.lsp.golden

import org.eclipse.lsp4j.Position
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Shared machinery for the golden-file corpora (completion cases, signature-help cases).
 *
 * A "case" is a single YAML file under `src/test/resources/<corpus>/<feature>/<name>.yaml`,
 * containing a taxi source with a single [CARET] marker and the expectations at that position.
 *
 * This code has zero third-party YAML/JSON dependencies on purpose: the module's test classpath
 * ships no YAML parser, and the corpora must not add production/build dependencies. The functions
 * here understand only the fixed shape the case files use.
 */

internal const val CARET = "<caret>"

/** A case source split at its caret: the document text without the marker, and the LSP position. */
internal data class CaretSource(val documentText: String, val caretPosition: Position)

internal fun splitCaret(name: String, sourceWithCaret: String): CaretSource {
   val idx = sourceWithCaret.indexOf(CARET)
   require(idx >= 0) { "Case '$name' has no $CARET marker in its source" }
   require(sourceWithCaret.indexOf(CARET, idx + CARET.length) < 0) {
      "Case '$name' has more than one $CARET marker; exactly one is required"
   }
   val before = sourceWithCaret.substring(0, idx)
   val line = before.count { it == '\n' }
   val lastNewline = before.lastIndexOf('\n')
   val char = if (lastNewline < 0) before.length else before.length - lastNewline - 1
   return CaretSource(
      documentText = before + sourceWithCaret.substring(idx + CARET.length),
      caretPosition = Position(line, char)
   )
}

/**
 * Resolves a corpus root directory.
 *
 * Read/write happens against the real source tree under `src/test/resources` (not the copied
 * `target/test-classes`) so that (a) edits to a .yaml are picked up without a rebuild and
 * (b) regenerators write back to the source of truth.
 */
internal fun goldenCorpusDir(corpusName: String): Path {
   val onClasspath = GoldenCaseYaml.javaClass.getResource("/$corpusName")
      ?: error(
         "Could not find /$corpusName on the test classpath. " +
            "Expected case files under src/test/resources/$corpusName."
      )
   val targetPath = Paths.get(onClasspath.toURI())
   // target/test-classes/<corpus>  ->  src/test/resources/<corpus>
   val srcCandidate = Paths.get(
      targetPath.toString().replace(
         "${File.separator}target${File.separator}test-classes${File.separator}",
         "${File.separator}src${File.separator}test${File.separator}resources${File.separator}"
      )
   )
   return if (Files.exists(srcCandidate)) srcCandidate else targetPath
}

/** Loads every .yaml under the corpus, naming each case by its corpus-relative path. */
internal fun <T> loadGoldenCases(corpusName: String, parse: (name: String, file: File) -> T): List<T> {
   val root = goldenCorpusDir(corpusName)
   return Files.walk(root)
      .filter { Files.isRegularFile(it) && it.toString().endsWith(".yaml") }
      .sorted()
      .map { path ->
         val relative = root.relativize(path).toString()
            .removeSuffix(".yaml")
            .replace(File.separatorChar, '/')
         parse(relative, path.toFile())
      }
      .toList()
}

/** The YAML-subset primitives shared by the corpus parsers. */
internal object GoldenCaseYaml {

   fun indentOf(line: String): Int = line.indexOfFirst { it != ' ' }.let { if (it < 0) line.length else it }

   fun isComment(line: String): Boolean = line.trimStart().startsWith("#")

   /**
    * Reads a YAML block scalar (the `|` literal style). Content is every following line that is
    * blank or more-indented than [parentIndent]. The common indent (from the first non-blank line)
    * is stripped. Returns the content joined by newlines with any trailing blank lines removed.
    */
   fun readBlockScalar(lines: List<String>, start: Int, parentIndent: Int): Pair<String, Int> {
      var i = start
      val collected = mutableListOf<String>()
      var blockIndent = -1
      while (i < lines.size) {
         val raw = lines[i]
         if (raw.isBlank()) {
            collected.add("")
            i++
            continue
         }
         if (indentOf(raw) <= parentIndent) break
         if (blockIndent < 0) blockIndent = indentOf(raw)
         collected.add(if (raw.length >= blockIndent) raw.substring(blockIndent) else raw.trimStart())
         i++
      }
      // drop trailing blank lines that belong to spacing between top-level keys
      while (collected.isNotEmpty() && collected.last().isBlank()) {
         collected.removeAt(collected.size - 1)
      }
      return collected.joinToString("\n") to i
   }

   fun readBlockList(lines: List<String>, start: Int, parentIndent: Int): Pair<List<String>, Int> {
      val items = mutableListOf<String>()
      var i = start
      while (i < lines.size) {
         val raw = lines[i]
         if (raw.isBlank() || isComment(raw)) {
            i++
            continue
         }
         if (indentOf(raw) <= parentIndent) break
         val entry = raw.trim()
         require(entry.startsWith("- ")) { "expected a list item '- ...' but got '$entry'" }
         items.add(parseScalar(entry.removePrefix("- ").trim()))
         i++
      }
      return items to i
   }

   fun readOtherSources(lines: List<String>, start: Int, name: String): Pair<Map<String, String>, Int> {
      val map = LinkedHashMap<String, String>()
      var i = start
      while (i < lines.size) {
         val raw = lines[i]
         if (raw.isBlank() || isComment(raw)) {
            i++
            continue
         }
         if (indentOf(raw) == 0) break
         val entry = raw.trim()
         require(entry.endsWith(": |")) {
            "[$name] otherSources entries must use a block scalar, e.g. \"file.taxi\": |  (got '$entry')"
         }
         val filename = parseScalar(entry.removeSuffix(": |").trim())
         val (content, next) = readBlockScalar(lines, i + 1, indentOf(raw))
         map[filename] = content
         i = next
      }
      return map to i
   }

   fun parseFlowList(text: String): List<String> {
      val inner = text.removePrefix("[").removeSuffix("]").trim()
      if (inner.isEmpty()) return emptyList()
      // split on commas that are not inside quotes
      val items = mutableListOf<String>()
      val sb = StringBuilder()
      var inQuote = false
      var quoteChar = ' '
      var escaped = false
      for (c in inner) {
         when {
            escaped -> {
               sb.append(c); escaped = false
            }

            c == '\\' && inQuote -> {
               sb.append(c); escaped = true
            }

            (c == '"' || c == '\'') && !inQuote -> {
               inQuote = true; quoteChar = c; sb.append(c)
            }

            c == quoteChar && inQuote -> {
               inQuote = false; sb.append(c)
            }

            c == ',' && !inQuote -> {
               items.add(sb.toString().trim()); sb.clear()
            }

            else -> sb.append(c)
         }
      }
      if (sb.isNotBlank()) items.add(sb.toString().trim())
      return items.map { parseScalar(it) }
   }

   /** Unquotes a scalar, honouring \" \\ \n \t escapes inside double quotes. */
   fun parseScalar(text: String): String {
      val t = text.trim()
      if (t.length >= 2 && t.first() == '"' && t.last() == '"') {
         val body = t.substring(1, t.length - 1)
         val sb = StringBuilder()
         var i = 0
         while (i < body.length) {
            val c = body[i]
            if (c == '\\' && i + 1 < body.length) {
               when (body[i + 1]) {
                  'n' -> sb.append('\n')
                  't' -> sb.append('\t')
                  '"' -> sb.append('"')
                  '\\' -> sb.append('\\')
                  else -> sb.append(body[i + 1])
               }
               i += 2
            } else {
               sb.append(c); i++
            }
         }
         return sb.toString()
      }
      if (t.length >= 2 && t.first() == '\'' && t.last() == '\'') {
         return t.substring(1, t.length - 1)
      }
      return t
   }
}
