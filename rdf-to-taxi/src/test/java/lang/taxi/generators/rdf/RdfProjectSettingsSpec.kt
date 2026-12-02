package lang.taxi.generators.rdf

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.eclipse.rdf4j.rio.RDFFormat
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * Finding the profile and lock file for the RDF files stored in a Taxi project, and importing the files with them.
 */
class RdfProjectSettingsSpec : DescribeSpec({
   val turtle = PREFIXES + "fi:Bond a owl:Class ."

   fun rdfFile(projectRoot: Path, relativePath: String, content: String = turtle): Path {
      val path = projectRoot.resolve(relativePath)
      path.parent.createDirectories()
      path.writeText(content)
      return path
   }

   describe("finding the profile and lock file") {
      it("uses the profile in a parent directory of the RDF files, and the lock file beside it") {
         val projectRoot = Files.createTempDirectory("rdf-project")
         projectRoot.resolve("taxi.conf").writeText("name: acme/ontology\nversion: 0.1.0")
         val rdfDirectory = projectRoot.resolve("rdf").createDirectories()
         val profileFile = rdfDirectory.resolve(RdfProjectSettings.PROFILE_FILE_NAME)
         profileFile.writeText("""namespaces { "https://ontology.acme.example/fi/": "acme.fi" }""")
         val lock = RdfTaxiGenerator(RdfImportProfile.load(profileFile)).generate(turtle).lock
         rdfDirectory.resolve(NameLock.DEFAULT_FILE_NAME).writeText(lock.toJson())

         val settings = RdfProjectSettings.find(
            listOf(rdfFile(projectRoot, "rdf/fi/fi.ttl"), rdfFile(projectRoot, "rdf/fi/more/bonds.ttl"))
         )

         settings.profileFile shouldBe profileFile
         settings.profile.namespaceFor(fi("Bond")) shouldBe "acme.fi"
         settings.lock.shouldNotBeNull().lookup(fi("Bond")).shouldNotBeNull()
         settings.lockFile shouldBe rdfDirectory.resolve(NameLock.DEFAULT_FILE_NAME)
      }

      it("doesn't look above the project root for a profile") {
         val outside = Files.createTempDirectory("rdf-project")
         outside.resolve(RdfProjectSettings.PROFILE_FILE_NAME).writeText("""defaultNamespace: "outside"""")
         val projectRoot = outside.resolve("project").createDirectories()
         projectRoot.resolve("taxi.conf").writeText("name: acme/ontology\nversion: 0.1.0")

         val settings = RdfProjectSettings.find(listOf(rdfFile(projectRoot, "rdf/fi.ttl")))

         settings.profileFile.shouldBeNull()
         settings.profile shouldBe RdfImportProfile()
         settings.lock.shouldBeNull()
         settings.lockFile.shouldBeNull()
      }

      it("uses the default profile when the files have no location on disk") {
         val settings = RdfProjectSettings.find(emptyList())

         settings shouldBe RdfProjectSettings(RdfImportProfile(), null, null, null)
      }
   }

   describe("working out a file's syntax") {
      it("reads the syntax from the file extension, and reads .owl files as RDF/XML") {
         RdfSource.formatOf("rdf/fi.ttl") shouldBe RDFFormat.TURTLE
         RdfSource.formatOf("rdf/fi.rdf") shouldBe RDFFormat.RDFXML
         RdfSource.formatOf("rdf/fi.owl") shouldBe RDFFormat.RDFXML
         RdfSource.formatOf("rdf/fi.nt") shouldBe RDFFormat.NTRIPLES
      }

      it("fails when the extension isn't an RDF syntax") {
         shouldThrow<IllegalStateException> { RdfSource.formatOf("rdf/fi.txt") }
      }
   }

   it("imports the files in a project directory, with the profile beside them") {
      val projectRoot = Files.createTempDirectory("rdf-project")
      projectRoot.resolve("taxi.conf").writeText("name: acme/ontology\nversion: 0.1.0")
      rdfFile(
         projectRoot,
         "rdf/${RdfProjectSettings.PROFILE_FILE_NAME}",
         """
         namespaces {
            "https://ontology.acme.example/fi/": "acme.fi"
            "https://ontology.acme.example/party/": "acme.party"
         }
         """.trimIndent()
      )
      val files = listOf(
         rdfFile(projectRoot, "rdf/fi.ttl", PREFIXES + "fi:Bond a owl:Class ; rdfs:subClassOf party:LegalEntity ."),
         rdfFile(projectRoot, "rdf/party/party.owl",
            """
            <?xml version="1.0"?>
            <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
                     xmlns:owl="http://www.w3.org/2002/07/owl#">
               <owl:Class rdf:about="https://ontology.acme.example/party/LegalEntity"/>
            </rdf:RDF>
            """.trimIndent()
         )
      )

      val settings = RdfProjectSettings.find(files)
      val result = RdfTaxiGenerator(settings.profile, previousLock = settings.lock).generate(files.map { RdfSource.fromFile(it) })

      result.shouldCompileWithoutErrors()
      result.document.concept("acme.fi.Bond").inheritsFrom.map { it.qualifiedName } shouldBe listOf("acme.party.LegalEntity")
      result.report.sources shouldBe listOf("fi.ttl", "party.owl")
   }
})
