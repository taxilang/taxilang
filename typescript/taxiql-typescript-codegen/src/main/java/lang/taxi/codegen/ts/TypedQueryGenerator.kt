package lang.taxi.codegen.ts

import lang.taxi.codegen.GeneratedCode
import lang.taxi.query.QueryMode
import lang.taxi.query.TaxiQlQuery
import lang.taxi.types.Arrays
import java.nio.file.Paths

class TypedQueryGenerator {

   fun generate(query: TaxiQlQuery, returnTypeTsName: String): GeneratedCode {
      val queryName = query.name.typeName
      val (queryType, returnType) = when {
         Arrays.isArray(query.returnType) -> QueryType.RequestResponse to "$returnTypeTsName[]"
         query.queryMode == QueryMode.STREAM -> QueryType.Stream to returnTypeTsName
         else -> QueryType.RequestResponse to returnTypeTsName
      }
      val code = """
${queryType.import}
import $returnTypeTsName from './types'

export const $queryName = {
   taxiQl: `${query.source}`
} as ${queryType.typeName}<$returnType>;
""".trimIndent()

      return GeneratedCode(Paths.get("${queryName}.taxiql.ts"), code)
   }

}

private enum class QueryType(
   val typeName: String,
   val import: String = "import $typeName from '@orbitalhq/taxiql-client';"
) {
   RequestResponse("TypedQuery"),
   Stream("TypedStream")
}
