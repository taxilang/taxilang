package lang.taxi.codegen.ts

import com.google.common.hash.Hashing
import lang.taxi.query.TaxiQlQuery

object TypescriptUtils {
   const val TaxiQlPackageName = "@orbitalhq/taxiql-client"

   private const val ANONYMOUS_QUERY_PREFIX = "AnonymousQuery"

   /**
    * The name of a query in generated code. The compiler names anonymous queries randomly, so they're
    * named from their text instead, to keep the generated names the same from one run to the next.
    */
   fun queryName(query: TaxiQlQuery): String {
      val name = query.name.typeName
      return if (name.startsWith(ANONYMOUS_QUERY_PREFIX)) {
         val hash = Hashing.sha256().hashString(query.source, Charsets.UTF_8).toString().take(8)
         "$ANONYMOUS_QUERY_PREFIX$hash"
      } else {
         name
      }
   }
}
