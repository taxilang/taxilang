package lang.taxi.codegen.ts

import io.kotest.core.spec.style.DescribeSpec
import lang.taxi.Compiler
import lang.taxi.TaxiDocument
import lang.taxi.codegen.GeneratedCode
import lang.taxi.compiled
import java.nio.file.Paths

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
import { TypedQuery } from '@orbitalhq/taxiql-client';
import { FindFilmResult } from './types';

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
import { TypedQuery } from '@orbitalhq/taxiql-client';
import { FindFilmResult } from './types';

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
import { TypedStream } from '@orbitalhq/taxiql-client';
import { FindFilmResult } from './types';

export const FindFilms = {
   taxiQl: `$query`
} as TypedStream<FindFilmResult>;""".trimIndent())
       }


       it("generates queries file") {
          val querySrc = """
             query FindFilms {
                find { Film }
             }
          """.trimIndent()
          val taxiQL = Compiler(querySrc, importSources = listOf(schema)).compile()
             .queries.single()
          TypedQueryGenerator().generate(mapOf(taxiQL to "FindFilmsResult"))
             .shouldGenerate("""import { TypedQuery } from '@orbitalhq/taxiql-client';
import { FindFilmsResult } from './types';


export const FindFilms = {
   taxiQl: `query FindFilms {
   find { Film }
}`
} as TypedQuery<FindFilmsResult>;


export const queries = {
"query FindFilms {\n   find { Film }\n}" : FindFilms
}


export function taxiQl(query: "query FindFilms {\n   find { Film }\n}"): TypedQuery<FindFilmsResult>


export function taxiQl(query: string) {
   return (queries as any)[query];
}""")
       }
    }
 })

fun generatedQuery(schema: TaxiDocument, querySrc: String, resultTypeName: String): GeneratedCode {
   val querySchema = Compiler(querySrc, importSources = listOf(schema)).compile()
   val query = querySchema.queries.single()
   val snippet =  TypedQueryGenerator().generateQuerySnippet(query, resultTypeName)

   return GeneratedCode(Paths.get("."), snippet.toString())
}

