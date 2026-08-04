package lang.taxi

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.string.shouldNotBeBlank
import lang.taxi.compiler.collections.CollectionOptionsCompiler

/**
 * Tests for the tooling-facing collection-options vocabulary exposed by
 * [CollectionOptionsCompiler.vocabulary].
 *
 * The language server needs this vocabulary (option names, expected value, and human-readable
 * docs) so completion / hover never re-hardcode a list the compiler already validates against.
 * These tests drift-proof that API against the compiler's own source of truth.
 */
class CollectionOptionsVocabularySpec : DescribeSpec({

   describe("collection options vocabulary") {
      it("exposes exactly the names the compiler validates against") {
         val vocabularyNames = CollectionOptionsCompiler.vocabulary().map { it.name }
         // Same names, in the same order, as the compiler's own validation list - so a
         // newly-registered strategy can never drift out of sync.
         vocabularyNames.shouldContainExactly(CollectionOptionsCompiler.validOptionNames)
      }

      it("provides non-blank description and valueDescription for every option") {
         CollectionOptionsCompiler.vocabulary().forEach { spec ->
            spec.name.shouldNotBeBlank()
            spec.description.shouldNotBeBlank()
            spec.valueDescription.shouldNotBeBlank()
         }
      }

      it("exposes the valid sort directions as asc / desc") {
         CollectionOptionsCompiler.sortDirections.shouldContainExactlyInAnyOrder("asc", "desc")
      }
   }
})
