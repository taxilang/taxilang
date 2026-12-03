package lang.taxi.generators.rdf

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import lang.taxi.packages.TaxiPackageLoader
import lang.taxi.packages.TaxiPackageProject
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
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

      val import = RdfProjectImport.of(load(projectRoot))

      import.files shouldBe listOf(projectRoot.resolve("rdf/fi.ttl"), projectRoot.resolve("rdf/party/party.owl"))
      import.result.shouldCompileWithoutErrors()
      import.result.document.concept("acme.fi.Bond").inheritsFrom.map { it.qualifiedName } shouldBe listOf("acme.party.LegalEntity")
   }

   it("has nothing to convert when taxi.conf doesn't name any RDF files") {
      val projectRoot = project("")

      val import = RdfProjectImport.of(load(projectRoot))

      import.files shouldBe emptyList()
      import.result.taxi shouldBe emptyList()
   }

   it("has nothing to convert when the glob matches no files") {
      val projectRoot = project("""additionalSources: { "@taxi/rdf" = "ontologies/*.ttl" }""")

      val import = RdfProjectImport.of(load(projectRoot))

      import.files shouldBe emptyList()
      import.result.taxi shouldBe emptyList()
   }
})
