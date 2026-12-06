package lang.taxi.generators.rdf

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.kotest.matchers.types.shouldNotBeSameInstanceAs
import lang.taxi.packages.TaxiPackageLoader
import lang.taxi.packages.TaxiPackageProject
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.writeText

/**
 * Converting the RDF files a Taxi project names in its taxi.conf.
 */
class RdfProjectImportSpec : DescribeSpec({

   fun writeFile(projectRoot: Path, relativePath: String, content: String): Path {
      val path = projectRoot.resolve(relativePath)
      path.parent.createDirectories()
      path.writeText(content)
      return path
   }

   /**
    * A project holding an ontology in two files, with a profile beside them.
    * [additionalSources] is written into taxi.conf as it is.
    */
   fun project(additionalSources: String): Path {
      val projectRoot = Files.createTempDirectory("rdf-project")
      writeFile(projectRoot, "taxi.conf", "name: acme/ontology\nversion: 0.1.0\n$additionalSources")
      writeFile(
         projectRoot,
         "rdf/${RdfProjectSettings.PROFILE_FILE_NAME}",
         """
         namespaces {
            "https://ontology.acme.example/fi/": "acme.fi"
            "https://ontology.acme.example/party/": "acme.party"
         }
         """.trimIndent()
      )
      writeFile(projectRoot, "rdf/fi.ttl", PREFIXES + "fi:Bond a owl:Class ; rdfs:subClassOf party:LegalEntity .")
      writeFile(
         projectRoot,
         "rdf/party/party.owl",
         """
         <?xml version="1.0"?>
         <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
                  xmlns:owl="http://www.w3.org/2002/07/owl#">
            <owl:Class rdf:about="https://ontology.acme.example/party/LegalEntity"/>
         </rdf:RDF>
         """.trimIndent()
      )
      return projectRoot
   }

   fun load(projectRoot: Path): TaxiPackageProject = TaxiPackageLoader.forDirectoryContainingTaxiFile(projectRoot).load()

   it("converts the files the project names under @taxi/rdf, using the profile beside them") {
      val projectRoot = project("""additionalSources: { "@taxi/rdf" = "rdf/**/*.{ttl,owl,rdf,nt}" }""")

      val import = RdfProjectImport.of(load(projectRoot)).shouldNotBeNull()

      import.settings.profileFile shouldBe projectRoot.resolve("rdf/${RdfProjectSettings.PROFILE_FILE_NAME}")
      import.files shouldBe listOf(projectRoot.resolve("rdf/fi.ttl"), projectRoot.resolve("rdf/party/party.owl"))
      import.result.shouldCompileWithoutErrors()
      import.result.document.concept("acme.fi.Bond").inheritsFrom.map { it.qualifiedName } shouldBe listOf("acme.party.LegalEntity")
   }

   it("has nothing to convert when taxi.conf doesn't name any RDF files") {
      RdfProjectImport.of(load(project(""))).shouldBeNull()
   }

   it("has nothing to convert when the glob matches no files") {
      RdfProjectImport.of(load(project("""additionalSources: { "@taxi/rdf" = "ontologies/*.ttl" }"""))).shouldBeNull()
   }

   it("reports every name the lock file records as removed when the glob matches no files") {
      val projectRoot = project("""additionalSources: { "@taxi/rdf" = "rdf/**/*.{ttl,owl,rdf,nt}" }""")
      val lock = RdfProjectImport.of(load(projectRoot)).shouldNotBeNull().result.lock
      projectRoot.resolve("rdf/${NameLock.DEFAULT_FILE_NAME}").writeText(lock.toJson())
      projectRoot.resolve("rdf/fi.ttl").deleteExisting()
      projectRoot.resolve("rdf/party/party.owl").deleteExisting()

      val import = RdfProjectImport.of(load(projectRoot)).shouldNotBeNull()

      import.files.shouldBeEmpty()
      val changes = import.result.changes.shouldNotBeNull()
      changes.breaking shouldBe true
      changes.changes.filter { it.change == ChangeKind.REMOVED }.map { it.previousName }
         .shouldContainExactlyInAnyOrder("acme.fi.Bond", "acme.party.LegalEntity")
      // Loading the project gives no RDF sources at all
      RdfTranspiler().transpile(load(projectRoot)).shouldBeEmpty()
   }

   it("while reusing an import, gives it for the same project, and converts any other project's files") {
      val projectRoot = project("""additionalSources: { "@taxi/rdf" = "rdf/**/*.{ttl,owl,rdf,nt}" }""")
      val otherRoot = project("""additionalSources: { "@taxi/rdf" = "rdf/**/*.{ttl,owl,rdf,nt}" }""")
      val import = RdfProjectImport.of(load(projectRoot)).shouldNotBeNull()

      RdfProjectImport.reusing(load(projectRoot), import) {
         // A file changed after the import isn't read again
         projectRoot.resolve("rdf/fi.ttl").writeText(PREFIXES + "fi:Loan a owl:Class .")
         RdfProjectImport.of(load(projectRoot)).shouldBeSameInstanceAs(import)
         RdfProjectImport.of(load(otherRoot)).shouldNotBeNull().shouldNotBeSameInstanceAs(import)
      }
      RdfProjectImport.of(load(projectRoot)).shouldNotBeNull().result.document.containsType("acme.fi.Loan") shouldBe true
   }
})
