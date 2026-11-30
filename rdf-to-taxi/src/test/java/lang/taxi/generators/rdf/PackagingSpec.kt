package lang.taxi.generators.rdf

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import lang.taxi.Compiler
import lang.taxi.messages.Severity
import lang.taxi.packages.TaxiPackageLoader
import java.nio.file.Files
import kotlin.io.path.readText

/**
 * Ontologies become Taxi packages.  Test names start with the spec ID from rdf-to-taxi-by-example.
 */
class PackagingSpec : DescribeSpec({
   val twoOntologies = """
      <https://ontology.acme.example/party/> a owl:Ontology ;
          rdfs:label "Acme parties"@en ;
          owl:versionInfo "2026.3" .
      party:LegalEntity a owl:Class .

      <https://ontology.acme.example/fi/> a owl:Ontology ;
          rdfs:label "Acme financial instruments"@en ;
          owl:versionInfo "2026.3" ;
          owl:imports <https://ontology.acme.example/party/> .
      fi:Bond a owl:Class .
      fi:hasIssuer a owl:ObjectProperty ;
          rdfs:domain fi:Bond ;
          rdfs:range party:LegalEntity .
   """
   val packagedProfile = acmeProfile.copy(
      packages = mapOf(
         "acme/ontology-fi" to listOf("https://ontology.acme.example/fi/"),
         "acme/ontology-party" to listOf("https://ontology.acme.example/party/")
      )
   )

   describe("C-04 an ontology becomes a package") {
      it("C-04 the profile groups ontologies into packages, versioned from owl:versionInfo") {
         val packages = importTurtle(twoOntologies, packagedProfile).packages
         packages.map { Triple(it.name, it.version, it.dependencies) }.shouldContainExactly(
            Triple(
               "acme/ontology-fi", "2026.3.0",
               mapOf("taxi/rdf-annotations" to RdfAnnotations.VERSION, "acme/ontology-party" to "2026.3.0")
            ),
            Triple("acme/ontology-party", "2026.3.0", mapOf("taxi/rdf-annotations" to RdfAnnotations.VERSION))
         )
      }

      it("C-04 each package is written with a taxi.conf that loads, and all the packages compile together") {
         val result = importTurtle(twoOntologies, packagedProfile)
         val output = Files.createTempDirectory("rdf-import")
         val written = RdfImportWriter.writePackages(result, output)

         val fiProject = TaxiPackageLoader.forDirectoryContainingTaxiFile(output.resolve("acme-ontology-fi")).load()
         fiProject.name shouldBe "acme/ontology-fi"
         fiProject.version shouldBe "2026.3.0"
         fiProject.sourceRoot shouldBe "src/"
         fiProject.dependencies shouldBe mapOf("taxi/rdf-annotations" to RdfAnnotations.VERSION, "acme/ontology-party" to "2026.3.0")
         TaxiPackageLoader.forDirectoryContainingTaxiFile(output.resolve("taxi-rdf-annotations")).load().name shouldBe "taxi/rdf-annotations"

         val sources = written.filter { it.toString().endsWith(".taxi") }.map { it.readText() }
         Compiler.forStrings(sources).validate().filter { it.severity == Severity.ERROR }.shouldBeEmpty()
         output.resolve("acme-ontology-fi/src/acme.fi.taxi").readText().contains("relationship hasIssuer") shouldBe true
      }

      it("C-04 by default there's one package per owl:Ontology") {
         importTurtle(twoOntologies).packages.map { it.name }.shouldContainExactly("imported/fi", "imported/party")
      }

      it("C-04 a version that doesn't read as a version number comes from the profile") {
         importTurtle(
            """
            <https://ontology.acme.example/fi/> a owl:Ontology ; owl:versionInfo "March release" .
            fi:Bond a owl:Class .
            """,
            acmeProfile.copy(version = "4.1.0")
         ).packages.single().version shouldBe "4.1.0"
      }

      it("C-04 version numbers are padded to three parts") {
         Packaging.normaliseVersion("2026.3") shouldBe "2026.3.0"
         Packaging.normaliseVersion("v2") shouldBe "2.0.0"
         Packaging.normaliseVersion("1.2.3-rc1") shouldBe "1.2.3-rc1"
         Packaging.normaliseVersion("March release") shouldBe null
      }

      it("C-04 an ontology's header is read, so its statements aren't counted as unused") {
         val result = importTurtle(twoOntologies, packagedProfile)
         result.ontologies.map { it.label }.shouldContainExactly("Acme financial instruments", "Acme parties")
         result.reported(ReportCode.UNHANDLED_STATEMENT).shouldBeEmpty()
      }

      it("C-04 with no owl:Ontology, everything goes in one package") {
         importTurtle("fi:Bond a owl:Class .").packages.map { it.name }.shouldContainExactly("imported/ontology")
      }

      it("C-04 terms no loaded ontology defines go in the default package, and are reported") {
         val result = importTurtle(
            """
            $twoOntologies
            <https://example.com/other/Thing> a owl:Class .
            """,
            packagedProfile.copy(defaultPackage = "acme/ontology-fi")
         )
         result.reported(ReportCode.PACKAGE_UNASSIGNED).shouldContainExactly(listOf(listOf("https://example.com/other/Thing")))
         result.packages.first { it.name == "acme/ontology-fi" }.sources.keys shouldBe setOf("acme.fi.taxi", "no-namespace.taxi")
      }

      it("C-04 declarations in no namespace and in a namespace called types are written to separate files") {
         val result = importTurtle(
            """
            <https://ontology.acme.example/fi/> a owl:Ontology .
            fi:Bond a owl:Class .
            <https://ontology.acme.example/fi/types/Rate> a owl:Class .
            """,
            RdfImportProfile(namespaces = mapOf("https://ontology.acme.example/fi/types/" to "types"))
         )
         val sources = result.packages.single().sources
         sources.keys shouldBe setOf("no-namespace.taxi", "types.taxi")
         sources.getValue("no-namespace.taxi") shouldContain "concept Bond"
         sources.getValue("types.taxi") shouldContain "concept Rate"
      }

      it("C-04 two packages that would be written to the same directory are an error") {
         val error = shouldThrow<RdfImportException> {
            importTurtle(
               twoOntologies,
               acmeProfile.copy(
                  packages = mapOf(
                     "acme-ontology/fi" to listOf("https://ontology.acme.example/fi/"),
                     "acme/ontology-fi" to listOf("https://ontology.acme.example/party/")
                  )
               )
            )
         }
         error.message shouldContain "acme-ontology/fi and acme/ontology-fi (both acme-ontology-fi)"
      }

      it("C-04 a package that would be written to the annotations package's directory is an error") {
         shouldThrow<RdfImportException> {
            importTurtle(twoOntologies, packagedProfile.copy(annotationsPackage = "acme-ontology/fi"))
         }.message shouldContain "acme-ontology-fi"
      }

      // FIBO's packages have thousands of separate cycles between them, so each group is reported once
      it("C-04 packages that depend on each other are reported once per group, however many cycles run through them") {
         val result = importTurtle(
            """
            <https://ontology.acme.example/party/> a owl:Ontology .
            <https://ontology.acme.example/fi/> a owl:Ontology .
            <https://ontology.acme.example/deal/> a owl:Ontology .
            <https://ontology.acme.example/standalone/> a owl:Ontology .
            party:LegalEntity a owl:Class .
            fi:Bond a owl:Class .
            <https://ontology.acme.example/deal/Deal> a owl:Class .
            <https://ontology.acme.example/standalone/Note> a owl:Class ; rdfs:subClassOf fi:Bond .
            fi:hasIssuer a owl:ObjectProperty ; rdfs:domain fi:Bond ; rdfs:range party:LegalEntity .
            party:issues a owl:ObjectProperty ; rdfs:domain party:LegalEntity ; rdfs:range fi:Bond .
            party:hasDeal a owl:ObjectProperty ; rdfs:domain party:LegalEntity ; rdfs:range <https://ontology.acme.example/deal/Deal> .
            <https://ontology.acme.example/deal/hasBond> a owl:ObjectProperty ;
               rdfs:domain <https://ontology.acme.example/deal/Deal> ; rdfs:range fi:Bond .
            fi:hasDeal a owl:ObjectProperty ; rdfs:domain fi:Bond ; rdfs:range <https://ontology.acme.example/deal/Deal> .
            """,
            acmeProfile.copy(namespaces = acmeProfile.namespaces + ("https://ontology.acme.example/" to "acme"))
         )
         result.reported(ReportCode.PACKAGE_CYCLE).shouldContainExactly(
            listOf(listOf("imported/deal", "imported/fi", "imported/party"))
         )
      }
   }
})
