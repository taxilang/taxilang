package lang.taxi

import io.kotest.assertions.fail
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe

class TaxiQlServiceRestrictionsSpec : DescribeSpec({
   describe("service restrictions in queries") {
      val schemaSrc = """
            model Film {
               title : FilmTitle inherits String
            }
            service FilmService {
               operation getFilms():Film[]
               operation getBlockbusters():Film[]
            }
         """.trimIndent()

      it("is possible to specify services to include in the query plan") {
         val (schema,query) = schemaSrc.compiledWithQuery("""
            find { Film[] }
            using { FilmService::getFilms }
         """.trimIndent())

         query.restrictions.inclusions.shouldHaveSize(1)
         val inclusion = query.restrictions.inclusions.single()
         inclusion.service.qualifiedName.shouldBe("FilmService")
         inclusion.operation!!.qualifiedName.shouldBe("getFilms")
      }
      it("is possible to specify multiple services to include in the query plan") {
         val (schema,query) = schemaSrc.compiledWithQuery("""
            find { Film[] }
            using { FilmService::getFilms, FilmService::getBlockbusters }
         """.trimIndent())

         query.restrictions.inclusions.shouldHaveSize(2)
         val firstInclusion = query.restrictions.inclusions[0]
         firstInclusion.service.qualifiedName.shouldBe("FilmService")
         firstInclusion.operation!!.qualifiedName.shouldBe("getFilms")

         val secondInclusion = query.restrictions.inclusions[1]
         secondInclusion.service.qualifiedName.shouldBe("FilmService")
         secondInclusion.operation!!.qualifiedName.shouldBe("getBlockbusters")
      }

      it("is possible to mix service and operations to include in the query plan") {
         val (schema,query) = schemaSrc.compiledWithQuery("""
            find { Film[] }
            using { FilmService, FilmService::getBlockbusters }
         """.trimIndent())

         query.restrictions.inclusions.shouldHaveSize(2)
         val firstInclusion = query.restrictions.inclusions[0]
         firstInclusion.service.qualifiedName.shouldBe("FilmService")
         firstInclusion.operation.shouldBeNull()

         val secondInclusion = query.restrictions.inclusions[1]
         secondInclusion.service.qualifiedName.shouldBe("FilmService")
         secondInclusion.operation!!.qualifiedName.shouldBe("getBlockbusters")
      }

      it("is an error to specify a service that does not exist") {
         val compilationException = schemaSrc.compiledWithQueryProducingCompilationException("""
            find { Film[] }
            using { FilmService2, FilmService::getBlockbusters }
         """.trimIndent())
         compilationException.errors.shouldContainMessage("FilmService2 is not defined")
      }
      it("is an error to specify an operation that does not exist") {
         val compilationException = schemaSrc.compiledWithQueryProducingCompilationException("""
            find { Film[] }
            using { FilmService, FilmService::getBlockbusters2 }
         """.trimIndent())
         compilationException.errors.shouldContainMessage("Service FilmService does not declare an operation getBlockbusters2")
      }
   }
})
