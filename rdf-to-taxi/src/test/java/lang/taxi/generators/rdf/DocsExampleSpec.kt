package lang.taxi.generators.rdf

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import lang.taxi.testing.TestHelpers
import java.nio.file.Path
import kotlin.io.path.readText

/**
 * Checks the examples on the docs page for using an ontology, so the page stays true to what the conversion does.
 */
class DocsExampleSpec : DescribeSpec({
   val page = Path.of("../docs2.0/src/pages/docs/other-api-specs/rdf-owl.mdx").readText()

   fun codeBlocks(language: String): List<String> =
      Regex("```$language\\n(.*?)```", RegexOption.DOT_MATCHES_ALL).findAll(page).map { it.groupValues[1] }.toList()

   it("the worked example's Turtle imports, with the profile shown beside it, as the Taxi shown on the page") {
      val turtle = codeBlocks("turtle").first()
      // The profile shown beside the example: the first after its Turtle
      val profile = RdfImportProfile.parse(codeBlocks("hocon").first { page.indexOf(it) > page.indexOf(turtle) })
      val expectedTaxi = codeBlocks("taxi").first()
      val result = RdfTaxiGenerator(profile).generate(turtle)
      result.shouldCompileWithoutErrors()
      TestHelpers.expectToCompileTheSame(listOf(RdfAnnotations.taxi) + result.taxi, listOf(RdfAnnotations.taxi, expectedTaxi))
      result.reported(ReportCode.UNHANDLED_STATEMENT).shouldBeEmpty()
   }

   it("the profile example on the page is a valid profile") {
      val profile = RdfImportProfile.parse(codeBlocks("hocon").single { "missingDomain" in it })
      profile.namespaces.keys shouldBe setOf("https://ontology.acme.example/fi/", "https://ontology.acme.example/party/")
      profile.missingDomain shouldBe "https://ontology.acme.example/party/Party"
   }

   it("without a profile, the worked example's terms go in the namespace the page says") {
      val result = RdfTaxiGenerator(RdfImportProfile()).generate(codeBlocks("turtle").first())
      result.document.concept("fi.fi.Bond").qualifiedName shouldBe "fi.fi.Bond"
      page.contains("Without a profile, they'd be in `fi.fi`") shouldBe true
   }
})
