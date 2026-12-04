package lang.taxi.generators.rdf

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import lang.taxi.Compiler
import lang.taxi.messages.Severity
import lang.taxi.packages.TaxiPackageLoader
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TaxiSourcesLoader
import lang.taxi.types.SourceNames
import org.taxilang.packagemanager.DependencyFetcher
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * Loading a Taxi project whose RDF files are named in its taxi.conf.
 */
class RdfTranspilerSpec : DescribeSpec({

   /**
    * A project with no .taxi files, holding one Turtle file whose terms are under [namespace].
    */
   fun rdfProject(name: String, namespace: String, turtle: String): Path {
      val projectRoot = Files.createTempDirectory("rdf-project")
      projectRoot.resolve("taxi.conf").writeText(
         """
         name: $name
         version: 0.1.0
         additionalSources: { "@taxi/rdf" = "rdf/*.ttl" }
         """.trimIndent()
      )
      projectRoot.resolve("rdf").createDirectories()
      projectRoot.resolve("rdf/${RdfProjectSettings.PROFILE_FILE_NAME}")
         .writeText("""namespaces { "https://ontology.acme.example/fi/": "$namespace" }""")
      projectRoot.resolve("rdf/ontology.ttl").writeText(PREFIXES + turtle)
      return projectRoot
   }

   fun load(projectRoot: Path): TaxiPackageProject = TaxiPackageLoader.forDirectoryContainingTaxiFile(projectRoot).load()

   it("adds the Taxi converted from the project's RDF files to its sources") {
      val projectRoot = rdfProject("acme/fi", "acme.fi", "fi:Bond a owl:Class .")

      val sources = TaxiSourcesLoader.loadPackage(projectRoot)

      sources.sources.map { it.sourceName } shouldBe listOf(
         SourceNames.normalize(projectRoot.resolve("GeneratedFromRdf_0.taxi").toUri()),
         RdfAnnotations.SOURCE_NAME
      )
      val (messages, document) = Compiler(sources).compileWithMessages()
      messages.filter { it.severity == Severity.ERROR } shouldBe emptyList()
      document.concept("acme.fi.Bond").annotations.map { it.qualifiedName } shouldBe listOf(RdfAnnotations.IRI)
   }

   it("adds the Taxi converted from a dependency's RDF files") {
      val dependencyRoot = rdfProject("acme/party", "acme.party", "fi:LegalEntity a owl:Class .")
      val projectRoot = rdfProject("acme/fi", "acme.fi", "fi:Bond a owl:Class .")
      val dependencies = object : DependencyFetcher {
         override fun fetchDependencies(projectConfig: TaxiPackageProject) = listOf(load(dependencyRoot))
      }

      val sources = TaxiSourcesLoader.loadPackageAndDependencies(projectRoot, load(projectRoot), dependencies)

      sources.sources.map { it.sourceName } shouldContainExactlyInAnyOrder listOf(
         SourceNames.normalize(projectRoot.resolve("GeneratedFromRdf_0.taxi").toUri()),
         SourceNames.normalize(dependencyRoot.resolve("GeneratedFromRdf_0.taxi").toUri()),
         RdfAnnotations.SOURCE_NAME
      )
      val (messages, document) = Compiler(sources).compileWithMessages()
      messages.filter { it.severity == Severity.ERROR } shouldBe emptyList()
      document.containsType("acme.fi.Bond") shouldBe true
      document.containsType("acme.party.LegalEntity") shouldBe true
   }

   it("compiles two projects with RDF files that were loaded separately, keeping one copy of the annotations") {
      val fi = TaxiSourcesLoader.loadPackage(rdfProject("acme/fi", "acme.fi", "fi:Bond a owl:Class ."))
      val party = TaxiSourcesLoader.loadPackage(rdfProject("acme/party", "acme.party", "fi:LegalEntity a owl:Class ."))
      val partyWithoutAnnotations = party.sources.filter { it.sourceName != RdfAnnotations.SOURCE_NAME }

      val (messages, document) = Compiler(fi.sources + partyWithoutAnnotations).compileWithMessages()

      messages.filter { it.severity == Severity.ERROR } shouldBe emptyList()
      document.containsType("acme.fi.Bond") shouldBe true
      document.containsType("acme.party.LegalEntity") shouldBe true
   }

   it("adds nothing to a project without RDF files, so its own undeclared @Deprecated still compiles") {
      val projectRoot = Files.createTempDirectory("taxi-project")
      projectRoot.resolve("taxi.conf").writeText("name: acme/orders\nversion: 0.1.0")
      projectRoot.resolve("orders.taxi").writeText(
         """
         @Deprecated(reason = "x")
         model Order {}
         """.trimIndent()
      )

      val sources = TaxiSourcesLoader.loadPackage(projectRoot)

      sources.sources.map { it.path!!.fileName.toString() } shouldBe listOf("orders.taxi")
      val (messages, document) = Compiler(sources).compileWithMessages()
      messages.filter { it.severity == Severity.ERROR } shouldBe emptyList()
      document.types.filter { it.qualifiedName.startsWith(RdfAnnotations.NAMESPACE) } shouldBe emptyList()
      document.model("Order").annotations.map { it.qualifiedName } shouldBe listOf("Deprecated")
   }
})
