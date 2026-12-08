package lang.taxi.codegen.ts

import com.google.common.annotations.VisibleForTesting
import lang.taxi.codegen.GeneratedCode
import lang.taxi.query.QueryMode
import lang.taxi.query.TaxiQlQuery
import lang.taxi.types.Arrays
import lang.taxi.utils.quoted
import org.antlr.v4.runtime.CodePointCharStream
import java.nio.file.Paths

typealias TypescriptTypeName = String

class TypedQueryGenerator {

   /**
    * Generates all the query snippets (exporting a query as a TypedQuery<T>)
    * as well as a constant with the queries declared, and the
    * associated taxiQl() functions
    */
   fun generate(queries: Map<TaxiQlQuery, TypescriptTypeName>, typesFilename: String = "types.ts", originalSources: List<CodePointCharStream> = emptyList()): GeneratedCode {
      val queryCountBySource = queries.keys.groupingBy { it.compilationUnits.firstOrNull()?.source?.sourceName }.eachCount()
      val snippets = queries.entries.map { (query, returnTypeName) ->

         // When generating a typescript snippet from an inline tql() block, the code in the function
         // needs to exactly match the original source - otherwise the Typescript compiler won't see it as
         // the correct function overload.
         // Given the Taxi compiler has trimmed whitespace, we try to match up the source (from the compilation unit
         // of the query) to the actual source that was passed.
         // This lets us write the correct query string literal to the typescript file.
         // A source holding several queries (eg. a .taxiql file) isn't the text of any one of them
         val sourceFilename = query.compilationUnits.firstOrNull()?.source?.sourceName
         val originalSource = if (queryCountBySource[sourceFilename] == 1) {
            originalSources.firstOrNull { it.sourceName == sourceFilename }
               ?.toString()?.replace("\r\n", "\n") // we need to normalise CRLF to LF as well
         } else null
         generateQuerySnippet(query, returnTypeName, typesFilename, originalSource)
      }
      // The same query can be written in several places. Its text is one key in `queries` and one
      // taxiQl() overload, and (anonymous queries being named from their text) one constant.
      val distinctQueryTexts = snippets.distinctBy { it.querySource }


      // A code block that looks roughly like:
      // export const queries = {
      //   'find { Film[] }' : FindFilmResult,
      //   // etc.
      // }
      val queriesConstBlock = distinctQueryTexts.joinToString(prefix = "export const queries = {\n  ", separator = ",\n  ", postfix = "\n}") { querySnippet ->
         val querySourceLiteral = convertToTsStringLiteral(querySnippet.querySource)
         "$querySourceLiteral : ${querySnippet.constantName}"
      }

      // A code block that looks roughly like:
      // export function tql(query: "hello world"):TypedQuery<HelloWorldResult>
      // export function tql(query: "hello world 2"):TypedQuery<HelloWorldResult2>
      val taxiQlFunctionOverloadsBlock = distinctQueryTexts.joinToString("\n") { querySnippet->
         val querySourceLiteral = convertToTsStringLiteral(querySnippet.querySource)
         val queryTypeTsName = querySnippet.queryTypeTsName.typeName
         "export function taxiQl(query: $querySourceLiteral): ${queryTypeTsName}<${querySnippet.returnTypeDeclaration}>"
      }
      val taxiQlFunctionImplementationBlock = """
         export function taxiQl<T>(query: string): TypedQuery<T> {
            const typedQuery = (queries as Record<string, TypedQuery<any>>)[query];
            if (!typedQuery) {
               throw new Error(`No generated query matches this TaxiQL. Run taxiql-codegen after adding or changing a query: the text passed to taxiQl() must match the generated query exactly.\n${'$'}{query}`);
            }
            return typedQuery;
         }
      """.trimIndent()

      // The taxiQl() implementation uses TypedQuery, whichever query types the snippets use
      val imports = (listOf(QueryType.RequestResponse.import) + snippets.flatMap { it.imports })
         .distinct()

      val importBlock = imports.joinToString("\n")

      val codeSnippetsAsConsts = snippets.distinctBy { it.constantName }.joinToString("\n\n") { it.code }

      val code = listOf(
         importBlock,
         codeSnippetsAsConsts,
         queriesConstBlock,
         taxiQlFunctionOverloadsBlock,
         taxiQlFunctionImplementationBlock
      ).joinToString("\n\n")

      return GeneratedCode(Paths.get("queries.ts"), code)
   }

   private fun replaceLineBreaks(string: String): String {
      // First, replace all CRLF with \\r\\n (literal \r\n)
      var result = string.replace("\r\n", "\\r\\n")
      // Then, replace all LF with \n (literal \n)
      // (only replace LF that are not part of CRLF)
      result = result.replace("\n", "\\n")
      return result
   }

   private fun convertToTsStringLiteral(string: String): String {
      // Backslashes first, so the escapes added after them aren't doubled
      val escaped = string.replace("\\", "\\\\")
         .replace("\"", "\\\"")
      return replaceLineBreaks(escaped).quoted()
   }

   private fun escapeForTemplateLiteral(string: String): String {
      return string.replace("\\", "\\\\")
         .replace("`", "\\`")
         .replace("\${", "\\\${")
   }

   @VisibleForTesting
   internal fun generateQuerySnippet(
      query: TaxiQlQuery,
      returnTypeTsName: String,
      typesFilename: String = "types.ts",
      originalSource: String?
   ): QuerySnippet {
      val queryName = TypescriptUtils.queryName(query)
      val (queryType, returnType) = when {
         Arrays.isArray(query.returnType) -> QueryType.RequestResponse to "$returnTypeTsName[]"
         query.queryMode == QueryMode.STREAM -> QueryType.Stream to returnTypeTsName
         else -> QueryType.RequestResponse to returnTypeTsName
      }
      val code = """export const $queryName = {
   taxiQl: `${escapeForTemplateLiteral(query.source)}`
} as ${queryType.typeName}<$returnType>;
""".trimIndent()

      val imports = listOf(
         queryType.import,
         "import type { $returnTypeTsName } from './${typesFilename.removeSuffix(".ts")}';"
      )
      return QuerySnippet(imports, code, queryName, originalSource ?: query.source, returnType, queryType)
   }

}

data class QuerySnippet(
   val imports: List<String>,
   val code: String,
   val constantName: String,
   val querySource: String,
   // The typename, plus the array marker, if req'd
   val returnTypeDeclaration: String,
   val queryTypeTsName: QueryType,
) {
   override fun toString(): String {
      return """${imports.joinToString("\n")}
         |
         |$code
      """.trimMargin()
   }
}

enum class QueryType(
   val typeName: String,
   // Type-only imports, so the generated code compiles with verbatimModuleSyntax (Vite's default)
   val import: String = "import type { $typeName } from '${TypescriptUtils.TaxiQlPackageName}';"
) {
   RequestResponse("TypedQuery"),
   Stream("TypedStream")
}
