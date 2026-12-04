package lang.taxi.generators.rdf

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import lang.taxi.sources.SourceCode

/**
 * Converting the RDF files a Taxi project names in its taxi.conf, given as content.
 */
class RdfProjectImportSpec : DescribeSpec({

   val profile = SourceCode(
      "rdf/${RdfProjectSettings.PROFILE_FILE_NAME}",
      """
      namespaces {
         "https://ontology.acme.example/fi/": "acme.fi"
         "https://ontology.acme.example/party/": "acme.party"
      }
      """.trimIndent()
   )
   val fi = SourceCode("rdf/fi.ttl", PREFIXES + "fi:Bond a owl:Class ; rdfs:subClassOf party:LegalEntity .")
   val party = SourceCode(
      "rdf/party/party.owl",
      """
      <?xml version="1.0"?>
      <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
               xmlns:owl="http://www.w3.org/2002/07/owl#">
         <owl:Class rdf:about="https://ontology.acme.example/party/LegalEntity"/>
      </rdf:RDF>
      """.trimIndent()
   )

   it("converts the RDF files given, using the profile among them") {
      val import = RdfProjectImport.of(listOf(fi, party, profile))

      import.files shouldBe listOf(fi, party)
      import.settings.profileFile shouldBe profile
      import.result.shouldCompileWithoutErrors()
      import.result.document.concept("acme.fi.Bond").inheritsFrom.map { it.qualifiedName } shouldBe listOf("acme.party.LegalEntity")
   }

   it("names the file it can't read, and where in it the problem is") {
      val broken = SourceCode("rdf/broken.ttl", PREFIXES + "fi:Bond a .")

      val exception = shouldThrow<RdfImportException> { RdfProjectImport.of(listOf(fi, broken)) }

      exception.fileName shouldBe "rdf/broken.ttl"
      exception.location.line shouldBe PREFIXES.lines().size
   }

   it("names a file whose RDF syntax it can't tell from its name") {
      val exception = shouldThrow<RdfImportException> { RdfProjectImport.of(listOf(SourceCode("rdf/fi.txt", "fi:Bond"))) }

      exception.fileName shouldBe "rdf/fi.txt"
   }
})
