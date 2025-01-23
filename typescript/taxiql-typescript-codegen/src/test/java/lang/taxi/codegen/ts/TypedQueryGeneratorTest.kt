package lang.taxi.codegen.ts

import io.kotest.core.spec.style.DescribeSpec
import lang.taxi.Compiler
import lang.taxi.TaxiDocument
import lang.taxi.codegen.GeneratedCode
import lang.taxi.compiled
import org.junit.jupiter.api.Assertions.*
 class TypedQueryGeneratorSpec : DescribeSpec({
    describe("TypedQueryGenerator") {
       val schema = """
          model Film {
            title : Title inherits String
         }
       """.compiled()
       it("generated typed query for request/response query returning array") {
          val query = """
query FindFilms {
   find { Film[] }
}
          """.trimIndent()
         generatedQuery(schema, query, "FindFilmResult")
            .shouldGenerate("""
import TypedQuery from '@orbitalhq/taxiql-client';

export const FindFilms = {
   taxiQl: `$query`
} as TypedQuery<FindFilmResult[]>;""".trimIndent())
       }

       it("generated typed query for request/response query returning object") {
          val query = """
query FindFilms {
   find { Film }
}
          """.trimIndent()
          generatedQuery(schema, query, "FindFilmResult")
             .shouldGenerate("""
import TypedQuery from '@orbitalhq/taxiql-client';

export const FindFilms = {
   taxiQl: `$query`
} as TypedQuery<FindFilmResult>;""".trimIndent())
       }

       it("generated typed stream for streaming query") {
          val query = """
query FindFilms {
   stream { Film }
}
          """.trimIndent()
          generatedQuery(schema, query, "FindFilmResult")
             .shouldGenerate("""
import TypedStream from '@orbitalhq/taxiql-client';

export const FindFilms = {
   taxiQl: `$query`
} as TypedStream<FindFilmResult>;""".trimIndent())
       }
    }
 })

fun generatedQuery(schema: TaxiDocument, querySrc: String, resultTypeName: String): GeneratedCode {
   val querySchema = Compiler(querySrc, importSources = listOf(schema)).compile()
   val query = querySchema.queries.single()
   return TypedQueryGenerator().generate(query, resultTypeName)
}

