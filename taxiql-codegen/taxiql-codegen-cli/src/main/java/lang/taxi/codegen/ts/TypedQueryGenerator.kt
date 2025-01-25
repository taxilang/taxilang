package lang.taxi.codegen.ts

import com.google.common.annotations.VisibleForTesting
import lang.taxi.codegen.GeneratedCode
import lang.taxi.query.QueryMode
import lang.taxi.query.TaxiQlQuery
import lang.taxi.types.Arrays
import lang.taxi.utils.quoted
import java.nio.file.Paths

typealias TypescriptTypeName = String

class TypedQueryGenerator {

   /**
    * Generates all the query snippets (exporting a query as a TypedQuery<T>)
    * as well as a constant with the queries declared, and the
    * associated taxiQl() functions
    */
   fun generate(queries: Map<TaxiQlQuery, TypescriptTypeName>, typesFilename: String = "types.ts"): GeneratedCode {
      val snippets = queries.entries.map { (query, returnTypeName) ->
         generateQuerySnippet(query, returnTypeName, typesFilename)
      }


      // A code block that looks roughly like:
      // export const queries = {
      //   'find { Film[] }' : FindFilmResult,
      //   // etc.
      // }
      val queriesConstBlock = snippets.joinToString(prefix = "export const queries = {\n", separator = ",\n", postfix = "\n}") { querySnippet ->
         val querySourceLiteral = convertToTsStringLiteral(querySnippet.querySource)
         "$querySourceLiteral : ${querySnippet.constantName}"
      }

      // A code block that looks roughly like:
      // export function tql(query: "hello world"):TypedQuery<HelloWorldResult>
      // export function tql(query: "hello world 2"):TypedQuery<HelloWorldResult2>
      val taxiQlFunctionOverloadsBlock = snippets.joinToString("\n") { querySnippet->
         val querySourceLiteral = convertToTsStringLiteral(querySnippet.querySource)
         "export function taxiQl(query: $querySourceLiteral): TypedQuery<${querySnippet.returnTypeDeclaration}>"
      }
      val taxiQlFunctionImplementationBlock = """
         export function taxiQl(query: string) {
            return (queries as any)[query];
         }
      """.trimIndent()

      val imports = snippets.flatMap { it.imports }
         .distinct()

      val importBlock = imports.joinToString("\n")

      val codeSnippetsAsConsts = snippets.joinToString("\n\n") { it.code }

      val code = listOf(
         importBlock,
         codeSnippetsAsConsts,
         queriesConstBlock,
         taxiQlFunctionOverloadsBlock,
         taxiQlFunctionImplementationBlock
      ).joinToString("\n\n\n")

      return GeneratedCode(Paths.get("queries.ts"), code)
   }

   private fun convertToTsStringLiteral(string: String): String {
      return string.replace("\n", "\\n") // replace new lines with literal \n
         .replace("\"", "\\") // replace quotes with escaped quote
         .quoted()
   }

   @VisibleForTesting
   internal fun generateQuerySnippet(
      query: TaxiQlQuery,
      returnTypeTsName: String,
      typesFilename: String = "types.ts"
   ): QuerySnippet {
      val queryName = query.name.typeName
      val (queryType, returnType) = when {
         Arrays.isArray(query.returnType) -> QueryType.RequestResponse to "$returnTypeTsName[]"
         query.queryMode == QueryMode.STREAM -> QueryType.Stream to returnTypeTsName
         else -> QueryType.RequestResponse to returnTypeTsName
      }
      val code = """export const $queryName = {
   taxiQl: `${query.source}`
} as ${queryType.typeName}<$returnType>;
""".trimIndent()

      val imports = listOf(
         queryType.import,
         "import { $returnTypeTsName } from './${typesFilename.removeSuffix(".ts")}';"
      )
      return QuerySnippet(imports, code, queryName, query.source, returnType)
   }

}

data class QuerySnippet(
   val imports: List<String>,
   val code: String,
   val constantName: String,
   val querySource: String,
   // The typename, plus the array marker, if req'd
   val returnTypeDeclaration: String
) {
   override fun toString(): String {
      return """${imports.joinToString("\n")}
         |
         |$code
      """.trimMargin()
   }
}

private enum class QueryType(
   val typeName: String,
   val import: String = "import { $typeName } from '${TypescriptUtils.TaxiQlPackageName}';"
) {
   RequestResponse("TypedQuery"),
   Stream("TypedStream")
}
