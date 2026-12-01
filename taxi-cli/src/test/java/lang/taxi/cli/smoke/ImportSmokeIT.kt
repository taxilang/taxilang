package lang.taxi.cli.smoke

import io.kotest.matchers.paths.shouldExist
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test

@SmokeTest("import")
class ImportSmokeIT {

   @Test
   fun `imports a Turtle ontology as taxi packages`(cli: TaxiCli) {
      val project = cli.project {
         file(
            "fi.ttl", """
            @prefix fi:   <https://ontology.acme.example/fi/> .
            @prefix owl:  <http://www.w3.org/2002/07/owl#> .
            @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
            @prefix xsd:  <http://www.w3.org/2001/XMLSchema#> .
            <https://ontology.acme.example/fi/> a owl:Ontology ; owl:versionInfo "2026.3" .
            fi:Bond a owl:Class ; rdfs:label "Bond" ; rdfs:comment "A debt security" .
            fi:Issuer a owl:Class .
            fi:hasIsin a owl:DatatypeProperty ; rdfs:range xsd:string ; rdfs:domain fi:Bond .
            fi:issuedBy a owl:ObjectProperty ; rdfs:domain fi:Bond ; rdfs:range fi:Issuer .
         """
         )
         file(
            "ontology-import.conf", """
            source { files: ["fi.ttl"] }
            namespaces { "https://ontology.acme.example/fi/": "acme.fi" }
         """
         )
      }
      cli.taxi("import", "rdf", "--profile", "ontology-import.conf", "--output", "out", dir = project)
         .shouldSucceed()
         .output.shouldContain("Wrote 7 files to out")

      val taxi = project.resolve("out/imported-fi/src/acme.fi.taxi").text()
      taxi.shouldContain("concept Bond {")
      taxi.shouldContain("type Isin inherits String")
      taxi.shouldContain("relationship issuedBy : Bond -> Issuer[]")
      project.resolve("out/import-report.txt").shouldExist()
      project.resolve("ontology-import.lock.json").shouldExist()
   }

   @Test
   fun `imports RDF XML and N-Triples files`(cli: TaxiCli) {
      // Each format is read by a different parser, found at runtime with a ServiceLoader
      val project = cli.project {
         file(
            "fi.rdf", """
            <?xml version="1.0"?>
            <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#" xmlns:owl="http://www.w3.org/2002/07/owl#" xmlns:rdfs="http://www.w3.org/2000/01/rdf-schema#">
              <owl:Class rdf:about="https://ontology.acme.example/fi/Bond"><rdfs:label>Bond</rdfs:label></owl:Class>
            </rdf:RDF>
         """
         )
         file(
            "more.nt",
            "<https://ontology.acme.example/fi/Loan> <http://www.w3.org/1999/02/22-rdf-syntax-ns#type> <http://www.w3.org/2002/07/owl#Class> ."
         )
         file(
            "ontology-import.conf", """
            source { files: ["fi.rdf", "more.nt"] }
            namespaces { "https://ontology.acme.example/fi/": "acme.fi" }
         """
         )
      }
      cli.taxi("import", "rdf", "--profile", "ontology-import.conf", "--output", "out", dir = project)
         .shouldSucceed()

      val taxi = project.resolve("out/imported-ontology/src/acme.fi.taxi").text()
      taxi.shouldContain("concept Bond")
      taxi.shouldContain("concept Loan")
   }

   @Test
   fun `a format other than rdf is a usage error`(cli: TaxiCli) {
      cli.taxi("import", "xml", "--profile", "ontology-import.conf", "--output", "out", dir = cli.project())
         .shouldFail(2)
         .stderr.shouldContain("Unsupported format 'xml' for 'taxi import'. Supported formats: rdf.")
   }

   @Test
   fun `fails with a clear message when the profile doesn't exist`(cli: TaxiCli) {
      cli.taxi("import", "rdf", "--profile", "missing.conf", "--output", "out", dir = cli.project())
         .shouldFail()
         .output.shouldContain("missing.conf")
   }
}
