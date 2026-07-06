package lang.taxi

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.antlr.v4.runtime.CharStreams

/**
 * Tests for [CompilerTokenCache] cache invalidation.
 *
 * The cache is keyed by [org.antlr.v4.runtime.CharStream] identity, but consumers look up
 * parses by source name.  When the same source is re-parsed (eg. per keystroke in the
 * language server, which shares a single cache instance across compilations), each edit
 * arrives as a new CharStream with the same source name.  The cache must register the
 * newest stream and evict the superseded one, so that:
 *  - get(sourceName) returns the most recent parse (not a stale one), and
 *  - old streams don't accumulate as a memory leak.
 */
class CompilerTokenCacheSpec : DescribeSpec({

   fun typeNamesIn(result: TokenStreamParseResult?): List<String> =
      result?.tokens?.unparsedTypeNames?.map { it.typeName } ?: emptyList()

   describe("CompilerTokenCache invalidation") {
      it("returns the latest parse for a source name after a re-parse") {
         val cache = CompilerTokenCache()

         val v1 = CharStreams.fromString("type FirstVersion inherits String", "foo.taxi")
         val v2 = CharStreams.fromString("type SecondVersion inherits String", "foo.taxi")

         cache.parse(v1)
         cache.parse(v2)

         val current = cache.get("foo.taxi").shouldNotBeNull()
         val typeNames = typeNamesIn(current)
         typeNames.any { it.endsWith("SecondVersion") }.shouldBe(true)
         typeNames.any { it.endsWith("FirstVersion") }.shouldBe(false)
      }

      it("returns the cached result when the same stream instance is parsed twice") {
         val cache = CompilerTokenCache()

         val stream = CharStreams.fromString("type OnlyVersion inherits String", "bar.taxi")
         val first = cache.parse(stream)
         val second = cache.parse(stream)

         // Same instance -> same cached object, no self-invalidation.
         (first === second).shouldBe(true)
         cache.get("bar.taxi").shouldNotBeNull().let { it === first }.shouldBe(true)
      }

      it("retains a single cache entry after repeated re-parses of the same source name") {
         val cache = CompilerTokenCache()

         (1..5).forEach { version ->
            cache.parse(CharStreams.fromString("type Version$version inherits String", "baz.taxi"))
         }

         cache.cachedStreamCount().shouldBe(1L)
         typeNamesIn(cache.get("baz.taxi")).any { it.endsWith("Version5") }.shouldBe(true)
      }
   }
})
