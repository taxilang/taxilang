package lang.taxi.generators

import com.fasterxml.jackson.core.JsonToken
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import lang.taxi.sources.SourceCode
import lang.taxi.sources.SourceLocation
import lang.taxi.types.CompilationUnit

/**
 * A source document in a JSON-shaped format (JSON or YAML - OpenAPI specs, Avro schemas) as
 * the tree Jackson parsed from its text, plus where every value in that text starts.
 *
 * Generators address elements by JSON pointer (RFC 6901: `""` for the document,
 * `/fields/0` below it). What they record against a member, though, is the
 * [CompilationUnit] every generated object carries - the source's name, the element's text,
 * and its line and column - so [compilationUnitAt] turns a pointer into one. A
 * [SourceAnnotator] goes the other way: [pointerAt] turns the line and column back into a
 * pointer, the annotator changes the tree at that pointer, and [write] serialises it.
 *
 * Format-specific concerns (how pointers are built, which elements can carry metadata) stay
 * with each format; this only owns parsing and the position index.
 */
class JsonSourceDocument private constructor(
   val sourceName: String,
   val root: JsonNode,
   private val mapper: ObjectMapper,
   private val language: String,
   private val locationsByPointer: Map<String, SourceLocation>
) {
   companion object {
      /**
       * Parses [source] with [mapper], which decides the format (a YAML mapper for YAML) and
       * what the parser accepts (comments, say) - and how [write] serialises the tree back.
       * [language] is the [lang.taxi.sources.SourceCodeLanguages] value the compilation units carry.
       */
      fun parse(source: String, sourceName: String, mapper: ObjectMapper, language: String): JsonSourceDocument {
         return JsonSourceDocument(sourceName, mapper.readTree(source), mapper, language, indexLocations(source, mapper))
      }

      /**
       * Where every value in the document starts, by pointer. The tree Jackson builds keeps no
       * positions, so this streams the document once, noting each value's line and column as
       * the parser reports them. Objects and arrays are recorded where they open - for a YAML
       * block mapping that's its first key.
       */
      private fun indexLocations(source: String, mapper: ObjectMapper): Map<String, SourceLocation> {
         val locations = mutableMapOf<String, SourceLocation>()
         mapper.createParser(source).use { parser ->
            while (true) {
               val token = parser.nextToken() ?: break
               val isValue = token == JsonToken.START_OBJECT || token == JsonToken.START_ARRAY || token.isScalarValue
               if (!isValue) continue
               val pointer = parser.parsingContext.pathAsPointer().toString()
               val at = parser.currentTokenLocation()
               locations.putIfAbsent(pointer, SourceLocation(at.lineNr, at.columnNr))
            }
         }
         return locations
      }
   }

   /** The node at [pointer], or null when nothing is there */
   fun nodeAt(pointer: String): JsonNode? {
      val node = root.at(pointer)
      return if (node.isMissingNode) null else node
   }

   /**
    * The element at [pointer] as a generator records it against a member: this document, the
    * element's own text, and where it starts. Null when there's nothing at the pointer.
    */
   fun compilationUnitAt(pointer: String): CompilationUnit? {
      val node = nodeAt(pointer) ?: return null
      val location = locationsByPointer[pointer] ?: return null
      return CompilationUnit(SourceCode(sourceName, node.toString(), language = language), location)
   }

   /** The pointer of the value that starts at [location], or null if no value starts there */
   fun pointerAt(location: SourceLocation): String? {
      return locationsByPointer.entries.firstOrNull { it.value == location }?.key
   }

   /** The document as text, serialised by the mapper it was parsed with */
   fun write(): String = mapper.writeValueAsString(root)
}
