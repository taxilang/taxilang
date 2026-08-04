package lang.taxi.lsp.completion.golden

import lang.taxi.lsp.golden.GoldenCaseYaml
import java.io.File

/**
 * Parser for the completion-case YAML subset (see [lang.taxi.lsp.golden.GoldenCaseYaml] for the
 * shared primitives and the no-dependency rationale).
 *
 * Supported shape (indentation is significant; top-level keys at column 0):
 *
 * ```yaml
 * # leading comments allowed
 * source: |
 *   <taxi text, indented; must contain exactly one <caret> marker>
 * otherSources:            # optional
 *   "other.taxi": |
 *     <content>
 * expect:
 *   contains:              # block list, or inline `[]`
 *     - "label a"
 *     - "label b"
 *   absent:                # optional
 *     - "nope"
 *   exact: false           # optional
 *   expectThrows: false    # optional
 *   imports:               # optional  label -> expected additionalTextEdit newText
 *     "Label (ns)": "import ns.Label\n"
 * ```
 *
 * Only the constructs above are understood - this is a test fixture format, not general YAML.
 */
object CompletionCaseParser {

   fun parse(name: String, file: File): CompletionCase {
      val lines = file.readText().split("\n")
      var i = 0

      var source: String? = null
      val otherSources = LinkedHashMap<String, String>()
      var contains: List<String> = emptyList()
      var absent: List<String> = emptyList()
      var exact = false
      var expectThrows = false
      var imports: Map<String, String> = emptyMap()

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
               // parse the expect block (children indented > 0)
               while (i < lines.size) {
                  val childRaw = lines[i]
                  if (childRaw.isBlank() || GoldenCaseYaml.isComment(childRaw)) {
                     i++
                     continue
                  }
                  if (GoldenCaseYaml.indentOf(childRaw) == 0) break
                  val child = childRaw.trim()
                  when {
                     child == "contains:" -> {
                        val (list, next) = GoldenCaseYaml.readBlockList(lines, i + 1, GoldenCaseYaml.indentOf(childRaw))
                        contains = list
                        i = next
                     }

                     child.startsWith("contains:") -> {
                        contains = GoldenCaseYaml.parseFlowList(child.substringAfter("contains:").trim())
                        i++
                     }

                     child == "absent:" -> {
                        val (list, next) = GoldenCaseYaml.readBlockList(lines, i + 1, GoldenCaseYaml.indentOf(childRaw))
                        absent = list
                        i = next
                     }

                     child.startsWith("absent:") -> {
                        absent = GoldenCaseYaml.parseFlowList(child.substringAfter("absent:").trim())
                        i++
                     }

                     child.startsWith("exact:") -> {
                        exact = child.substringAfter("exact:").trim().toBoolean()
                        i++
                     }

                     child.startsWith("expectThrows:") -> {
                        expectThrows = child.substringAfter("expectThrows:").trim().toBoolean()
                        i++
                     }

                     child == "imports:" -> {
                        val (map, next) = readImports(lines, i + 1, GoldenCaseYaml.indentOf(childRaw))
                        imports = map
                        i = next
                     }

                     else -> error("[$name] unknown key in expect block: '$child'")
                  }
               }
            }

            else -> error("[$name] unknown top-level key: '$key'")
         }
      }

      requireNotNull(source) { "[$name] is missing a 'source:' block" }

      return CompletionCase(
         name = name,
         file = file,
         sourceWithCaret = source,
         otherSources = otherSources,
         expectContains = contains,
         expectAbsent = absent,
         exact = exact,
         imports = imports,
         expectThrows = expectThrows
      )
   }

   private fun readImports(lines: List<String>, start: Int, parentIndent: Int): Pair<Map<String, String>, Int> {
      val map = LinkedHashMap<String, String>()
      var i = start
      while (i < lines.size) {
         val raw = lines[i]
         if (raw.isBlank() || GoldenCaseYaml.isComment(raw)) {
            i++
            continue
         }
         if (GoldenCaseYaml.indentOf(raw) <= parentIndent) break
         val entry = raw.trim()
         val colon = entry.indexOf("\":")
         require(colon > 0) { "imports entry must be of the form \"label\": \"value\" (got '$entry')" }
         val label = GoldenCaseYaml.parseScalar(entry.substring(0, colon + 1))
         val value = GoldenCaseYaml.parseScalar(entry.substring(colon + 2).trim())
         map[label] = value
         i++
      }
      return map to i
   }
}

/**
 * Surgically rewrites only the `expect.contains` list of a case file, preserving everything else
 * (source, otherSources, absent, exact, imports, and all comments).
 */
object CompletionCaseRegenerator {

   fun rewriteContains(rawText: String, newLabels: List<String>): String {
      val lines = rawText.split("\n").toMutableList()

      val expectIdx = lines.indexOfFirst { it.trimEnd() == "expect:" }
      require(expectIdx >= 0) { "case has no 'expect:' block; cannot regenerate" }

      // find `contains:` within the expect block
      var containsIdx = -1
      var i = expectIdx + 1
      while (i < lines.size) {
         val line = lines[i]
         if (line.isBlank() || line.trimStart().startsWith("#")) {
            i++; continue
         }
         if (GoldenCaseYaml.indentOf(line) == 0) break
         if (line.trim().startsWith("contains:")) {
            containsIdx = i; break
         }
         i++
      }
      require(containsIdx >= 0) { "case has no 'contains:' key under 'expect:'; author it with `contains: []` first" }

      val containsIndent = GoldenCaseYaml.indentOf(lines[containsIdx])
      // determine the span of the current contains value
      var endIdx = containsIdx
      val isInline = lines[containsIdx].trim() != "contains:"
      if (!isInline) {
         var j = containsIdx + 1
         while (j < lines.size) {
            val line = lines[j]
            if (line.isBlank()) {
               j++; continue
            }
            if (GoldenCaseYaml.indentOf(line) <= containsIndent) break
            if (!line.trim().startsWith("- ")) break
            endIdx = j
            j++
         }
      }

      val indent = " ".repeat(containsIndent)
      val itemIndent = " ".repeat(containsIndent + 2)
      val replacement = if (newLabels.isEmpty()) {
         listOf("${indent}contains: []")
      } else {
         listOf("${indent}contains:") + newLabels.map { "${itemIndent}- ${quote(it)}" }
      }

      val result = ArrayList<String>(lines.size)
      result.addAll(lines.subList(0, containsIdx))
      result.addAll(replacement)
      result.addAll(lines.subList(endIdx + 1, lines.size))
      return result.joinToString("\n")
   }

   private fun quote(s: String): String {
      val escaped = s.replace("\\", "\\\\").replace("\"", "\\\"")
      return "\"$escaped\""
   }
}
