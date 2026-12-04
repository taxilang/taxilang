package lang.taxi.generators.rdf

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import lang.taxi.packages.SourceTranspilers
import lang.taxi.packages.SourcesTypes
import lang.taxi.packages.TaxiPackageLoader
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.sources.SourceCode
import java.nio.file.Files
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.writeText

/**
 * Converting the RDF files a Taxi project names in its taxi.conf.
 */
class RdfProjectImportSpec : DescribeSpec({

   val project = TaxiPackageProject("acme/ontology", "0.1.0", additionalSources = mapOf(SourcesTypes.RDF to "rdf/**/*"))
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
      val import = RdfProjectImport.of(project, listOf(fi, party, profile)).shouldNotBeNull()

      import.files shouldBe listOf(fi, party)
      import.settings.profileFile shouldBe profile
      import.result.shouldCompileWithoutErrors()
      import.result.document.concept("acme.fi.Bond").inheritsFrom.map { it.qualifiedName } shouldBe listOf("acme.party.LegalEntity")
   }

   it("has nothing to convert when there are no RDF files and no lock file") {
      RdfProjectImport.of(project, emptyList()).shouldBeNull()
      RdfProjectImport.of(project, listOf(profile)).shouldBeNull()
   }

   it("reports every name the lock file records as removed when a project on disk has no RDF files left") {
      val projectRoot = Files.createTempDirectory("rdf-project").toRealPath()
      projectRoot.resolve("taxi.conf").writeText(
         """
         name: acme/ontology
         version: 0.1.0
         additionalSources: { "@taxi/rdf" = "rdf/**/*.{ttl,owl}" }
         """.trimIndent()
      )
      val files = listOf(fi, party, profile).map { file ->
         projectRoot.resolve(file.sourceName).also { it.parent.createDirectories() }.also { it.writeText(file.content) }
      }
      val onDisk = TaxiPackageLoader.forDirectoryContainingTaxiFile(projectRoot).load()
      fun import() = RdfProjectImport.of(onDisk, SourceTranspilers.files(onDisk, SourcesTypes.RDF))
      val lockPath = import().shouldNotBeNull().settings.lockPath.shouldNotBeNull()
      lockPath shouldBe projectRoot.resolve("rdf/${NameLock.DEFAULT_FILE_NAME}")
      lockPath.writeText(import().shouldNotBeNull().result.lock.toJson())
      files.take(2).forEach { it.deleteExisting() }

      val import = import().shouldNotBeNull()

      import.files.shouldBeEmpty()
      val changes = import.result.changes.shouldNotBeNull()
      changes.breaking shouldBe true
      changes.changes.filter { it.change == ChangeKind.REMOVED }.map { it.previousName }
         .shouldContainExactlyInAnyOrder("acme.fi.Bond", "acme.party.LegalEntity")
      // Loading the project gives no RDF sources at all
      SourceTranspilers.transpile(onDisk).sources.shouldBeEmpty()
   }

   it("names the file it can't read, and where in it the problem is") {
      val broken = SourceCode("rdf/broken.ttl", PREFIXES + "fi:Bond a .")

      val exception = shouldThrow<RdfImportException> { RdfProjectImport.of(project, listOf(fi, broken)) }

      exception.fileName shouldBe "rdf/broken.ttl"
      exception.location.line shouldBe PREFIXES.lines().size
   }

   it("names a file whose RDF syntax it can't tell from its name") {
      val exception = shouldThrow<RdfImportException> { RdfProjectImport.of(project, listOf(SourceCode("rdf/fi.txt", "fi:Bond"))) }

      exception.fileName shouldBe "rdf/fi.txt"
   }
})
