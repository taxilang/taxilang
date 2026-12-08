package lang.taxi.codegen.ts.react

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import lang.taxi.codegen.InlineSource
import lang.taxi.compiled
import kotlin.io.path.name

class GeneratedQueriesSpec : DescribeSpec({
   val schema = """
      model Film {
         title : Title inherits String
      }
      query SavedInTheSchema {
         find { Film[] }
      }
   """.compiled()

   fun queriesTs(vararg sources: InlineSource): String {
      return ReactCodegen().generate(querySourcesGlob = null, schema = schema, inlineSources = sources.toList())
         .getOrNull()!!
         .single { it.path.name == "queries.ts" }
         .content
   }

   describe("generated queries.ts") {
      it("keys each query in a file of several queries by its own text") {
         val code = queriesTs(
            InlineSource(
               "query AllFilms {\n   find { Film[] }\n}\nquery OneFilm {\n   find { Film }\n}",
               "src/queries.taxiql:1:1"
            )
         )
         code.shouldContain("\"query AllFilms {\\n   find { Film[] }\\n}\" : AllFilms")
         code.shouldContain("\"query OneFilm {\\n   find { Film }\\n}\" : OneFilm")
      }

      it("generates one key and one constant for a query written in two places") {
         val code = queriesTs(
            InlineSource("find { Film[] }", "src/A.tsx:3:20"),
            InlineSource("find { Film[] }", "src/B.tsx:8:20"),
         )
         Regex("\"find \\{ Film\\[] }\" :").findAll(code).count().shouldBe(1)
         Regex("export const AnonymousQuery").findAll(code).count().shouldBe(1)
         Regex("export function taxiQl\\(query: \"find").findAll(code).count().shouldBe(1)
      }

      it("names an anonymous query the same way every time") {
         val first = queriesTs(InlineSource("find { Film[] }", "src/A.tsx:3:20"))
         val second = queriesTs(InlineSource("find { Film[] }", "src/A.tsx:3:20"))
         first.shouldBe(second)
      }

      it("doesn't include queries saved in the schema") {
         queriesTs(InlineSource("find { Film[] }", "src/A.tsx:3:20"))
            .shouldNotContain("SavedInTheSchema")
      }
   }
})
