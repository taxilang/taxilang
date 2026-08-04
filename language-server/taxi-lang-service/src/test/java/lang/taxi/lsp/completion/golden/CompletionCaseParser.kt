package lang.taxi.lsp.completion.golden

import java.io.File

/**
 * A tiny, purpose-built parser for the completion-case YAML subset.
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
         if (raw.isBlank() || isComment(raw)) {
            i++
            continue
         }
         require(indentOf(raw) == 0) { "[$name] unexpected indentation at top level: '$raw'" }
         val key = raw.trim()
         when {
            key == "source: |" -> {
               val (content, next) = readBlockScalar(lines, i + 1, 0)
               source = content
               i = next
            }

            key == "otherSources:" -> {
               val (map, next) = readOtherSources(lines, i + 1, name)
               otherSources.putAll(map)
               i = next
            }

            key == "expect:" -> {
               i++
               // parse the expect block (children indented > 0)
               while (i < lines.size) {
                  val childRaw = lines[i]
                  if (childRaw.isBlank() || isComment(childRaw)) {
                     i++
                     continue
                  }
                  if (indentOf(childRaw) == 0) break
                  val child = childRaw.trim()
                  when {
                     child == "contains:" -> {
                        val (list, next) = readBlockList(lines, i + 1, indentOf(childRaw))
                        contains = list
                        i = next
                     }

                     child.startsWith("contains:") -> {
                        contains = parseFlowList(child.substringAfter("contains:").trim())
                        i++
                     }

                     child == "absent:" -> {
                        val (list, next) = readBlockList(lines, i + 1, indentOf(childRaw))
                        absent = list
                        i = next
                     }

                     child.startsWith("absent:") -> {
                        absent = parseFlowList(child.substringAfter("absent:").trim())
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
                        val (map, next) = readImports(lines, i + 1, indentOf(childRaw))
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

   private fun readOtherSources(lines: List<String>, start: Int, name: String): Pair<Map<String, String>, Int> {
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

   private fun readImports(lines: List<String>, start: Int, parentIndent: Int): Pair<Map<String, String>, Int> {
      val map = LinkedHashMap<String, String>()
      var i = start
      while (i < lines.size) {
         val raw = lines[i]
         if (raw.isBlank() || isComment(raw)) {
            i++
            continue
         }
         if (indentOf(raw) <= parentIndent) break
         val entry = raw.trim()
         val colon = entry.indexOf("\":")
         require(colon > 0) { "imports entry must be of the form \"label\": \"value\" (got '$entry')" }
         val label = parseScalar(entry.substring(0, colon + 1))
         val value = parseScalar(entry.substring(colon + 2).trim())
         map[label] = value
         i++
      }
      return map to i
   }

   /**
    * Reads a YAML block scalar (the `|` literal style). Content is every following line that is
    * blank or more-indented than [parentIndent]. The common indent (from the first non-blank line)
    * is stripped. Returns the content joined by newlines with any trailing blank lines removed.
    */
   private fun readBlockScalar(lines: List<String>, start: Int, parentIndent: Int): Pair<String, Int> {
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

   private fun readBlockList(lines: List<String>, start: Int, parentIndent: Int): Pair<List<String>, Int> {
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

   private fun parseFlowList(text: String): List<String> {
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
   private fun parseScalar(text: String): String {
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

   private fun indentOf(line: String): Int = line.indexOfFirst { it != ' ' }.let { if (it < 0) line.length else it }

   private fun isComment(line: String): Boolean = line.trimStart().startsWith("#")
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
         if (indentOf(line) == 0) break
         if (line.trim().startsWith("contains:")) {
            containsIdx = i; break
         }
         i++
      }
      require(containsIdx >= 0) { "case has no 'contains:' key under 'expect:'; author it with `contains: []` first" }

      val containsIndent = indentOf(lines[containsIdx])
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
            if (indentOf(line) <= containsIndent) break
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

   private fun indentOf(line: String): Int = line.indexOfFirst { it != ' ' }.let { if (it < 0) line.length else it }
}
