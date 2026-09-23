package lang.taxi.generators.openApi

import com.fasterxml.jackson.core.JsonToken
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.databind.json.JsonMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.dataformat.yaml.YAMLGenerator
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper
import io.swagger.v3.oas.models.PathItem
import io.swagger.v3.oas.models.parameters.Parameter
import lang.taxi.generators.openApi.v3.OpenApiPointers
import lang.taxi.sources.SourceCode
import lang.taxi.sources.SourceCodeLanguages
import lang.taxi.sources.SourceLocation
import lang.taxi.types.CompilationUnit

/**
 * An OpenAPI spec as the tree Jackson parsed from its text - the document as written, before
 * the swagger parser resolves references and merges path-level parameters into operations.
 *
 * The generator works from the parsed [io.swagger.v3.oas.models.OpenAPI] model, which is
 * convenient for generating but has lost where things were declared: a parameter in an
 * operation's list may have been declared on the path item, or in `components/parameters`.
 * This tree is what says where a member actually is in the file.
 *
 * Within the generator, elements are addressed by JSON pointer ([OpenApiPointers]). What the
 * generator records against a member, though, is the [CompilationUnit] every generated
 * object carries - the source's name, the element's text, and its line and column - so
 * [compilationUnitAt] turns a pointer into one, and [pointerAt] turns the line and column
 * back into a pointer for [OpenApiSourceAnnotator], which rewrites the same tree.
 */
class OpenApiSourceDocument private constructor(
   val fileName: String,
   val root: JsonNode,
   val format: Format,
   private val locationsByPointer: Map<String, SourceLocation>
) {
   enum class Format(internal val mapper: ObjectMapper) {
      // Annotated specs are shown back to the user for editing, so keep the output close to
      // how specs are usually written: no document-start marker, unquoted strings, and list
      // items indented under their key.
      YAML(
         YAMLMapper.builder()
            .disable(YAMLGenerator.Feature.WRITE_DOC_START_MARKER)
            .enable(YAMLGenerator.Feature.MINIMIZE_QUOTES)
            .enable(YAMLGenerator.Feature.INDENT_ARRAYS_WITH_INDICATOR)
            .build()
      ),
      JSON(
         JsonMapper.builder()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .build()
      )
   }

   companion object {
      /**
       * JSON specs start with an object; anything else is treated as YAML, which is also how
       * [TaxiGenerator.detectVersion] tells them apart.
       */
      fun detectFormat(source: String): Format = if (source.trim().startsWith("{")) Format.JSON else Format.YAML

      fun parse(source: SourceCode): OpenApiSourceDocument = parse(source.content, source.sourceName)

      fun parse(source: String, fileName: String): OpenApiSourceDocument {
         val format = detectFormat(source)
         return OpenApiSourceDocument(fileName, format.mapper.readTree(source), format, indexLocations(source, format))
      }

      /**
       * Where every value in the document starts, by pointer. The tree Jackson builds keeps no
       * positions, so this streams the document once, noting each value's line and column as
       * the parser reports them. Objects and arrays are recorded where they open - for a YAML
       * block mapping that's its first key.
       */
      private fun indexLocations(source: String, format: Format): Map<String, SourceLocation> {
         val locations = mutableMapOf<String, SourceLocation>()
         format.mapper.createParser(source).use { parser ->
            while (true) {
               val token = parser.nextToken() ?: break
               val isValue = token == JsonToken.START_OBJECT || token == JsonToken.START_ARRAY || token.isScalarValue
               if (!isValue) continue
               val pointer = OpenApiPointers.ROOT + parser.parsingContext.pathAsPointer().toString()
               val at = parser.currentTokenLocation()
               locations.putIfAbsent(pointer, SourceLocation(at.lineNr, at.columnNr))
            }
         }
         return locations
      }
   }

   /**
    * The node at [pointer] (`#/components/schemas/Pet`), or null when nothing is there.
    */
   fun nodeAt(pointer: String): JsonNode? {
      val node = root.at(pointer.removePrefix(OpenApiPointers.ROOT))
      return if (node.isMissingNode) null else node
   }

   /**
    * The element at [pointer] as the generator records it against a member: this file, the
    * element's own text (as Avro's generator does), and where it starts. Null when there's
    * nothing at the pointer.
    */
   fun compilationUnitAt(pointer: String): CompilationUnit? {
      val node = nodeAt(pointer) ?: return null
      val location = locationsByPointer[pointer] ?: return null
      return CompilationUnit(SourceCode(fileName, node.toString(), language = SourceCodeLanguages.OAS), location)
   }

   /** The pointer of the value that starts at [location], or null if no value starts there */
   fun pointerAt(location: SourceLocation): String? {
      return locationsByPointer.entries.firstOrNull { it.value == location }?.key
   }

   /** The document as text, in the format it was parsed from */
   fun write(): String = format.mapper.writeValueAsString(root)

   /**
    * Where the schema of [parameter] - one of the operation's parameters, as the swagger
    * parser resolved them - is declared: in the operation's own `parameters`, failing that in
    * the path item's, following a `$ref` to `components/parameters` in either. Null when it
    * can't be found, which means the document declares the parameter in a way this doesn't
    * follow (a `$ref` outside `components/parameters`, say).
    */
   fun parameterSchemaPath(path: String, method: PathItem.HttpMethod, parameter: Parameter): String? {
      val operationParameters = OpenApiPointers.append(OpenApiPointers.operation(path, method), "parameters")
      val pathItemParameters = OpenApiPointers.append(OpenApiPointers.pathItem(path), "parameters")
      return parameterSchemaPathIn(operationParameters, parameter)
         ?: parameterSchemaPathIn(pathItemParameters, parameter)
   }

   private fun parameterSchemaPathIn(parametersPath: String, parameter: Parameter): String? {
      val declarations = nodeAt(parametersPath) as? ArrayNode ?: return null
      declarations.forEachIndexed { index, declaration ->
         // A `$ref` entry is a pointer to the real declaration, and the ref is already a pointer
         // in our terms - so the schema lives under the referenced component, not under the list.
         val ref = declaration.get("\$ref")?.asText()
         val (definition, definitionPath) = if (ref != null) {
            (nodeAt(ref) ?: return@forEachIndexed) to ref
         } else {
            declaration to OpenApiPointers.append(parametersPath, index.toString())
         }
         if (definition.get("name")?.asText() == parameter.name && definition.get("in")?.asText() == parameter.`in`) {
            return OpenApiPointers.append(definitionPath, "schema")
         }
      }
      return null
   }
}
