package lang.taxi.generators.rdf

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import lang.taxi.testing.TestHelpers
import java.nio.file.Path
import kotlin.io.path.readText

/**
 * Checks the examples on the docs page for importing an ontology, so the page stays true to what the importer does.
 */
class DocsExampleSpec : DescribeSpec({
   val page = Path.of("../docs2.0/src/pages/docs/other-api-specs/rdf-owl.mdx").readText()

   fun codeBlocks(language: String): List<String> =
      Regex("```$language\\n(.*?)```", RegexOption.DOT_MATCHES_ALL).findAll(page).map { it.groupValues[1] }.toList()

   it("the worked example's Turtle imports as the Taxi shown on the page") {
      val turtle = codeBlocks("turtle").first()
      val expectedTaxi = codeBlocks("taxi").first()
      val result = RdfTaxiGenerator(acmeProfile).generate(turtle)
      result.shouldCompileWithoutErrors()
      TestHelpers.expectToCompileTheSame(listOf(RdfAnnotations.taxi) + result.taxi, listOf(RdfAnnotations.taxi, expectedTaxi))
      result.reported(ReportCode.UNHANDLED_STATEMENT).shouldBeEmpty()
   }

   it("the profile example on the page is a valid profile") {
      // The page has other hocon examples, such as a taxi.conf
      val profile = RdfImportProfile.parse(codeBlocks("hocon").first { "packages" in it })
      profile.packages.keys shouldBe setOf("acme/ontology-fi", "acme/ontology-party")
      profile.missingDomain shouldBe "https://ontology.acme.example/party/Party"
   }
})
