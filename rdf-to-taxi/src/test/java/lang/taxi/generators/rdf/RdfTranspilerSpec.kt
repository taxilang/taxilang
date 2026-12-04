package lang.taxi.generators.rdf

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import lang.taxi.Compiler
import lang.taxi.messages.Severity
import lang.taxi.packages.SourceTranspilers
import lang.taxi.packages.SourcesTypes
import lang.taxi.packages.TaxiPackageLoader
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TaxiSourcesLoader
import lang.taxi.sources.SourceCode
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

   it("converts RDF files given only as content, with no files on disk") {
      val project = TaxiPackageProject("acme/fi", "0.1.0", additionalSources = mapOf(SourcesTypes.RDF to "rdf/*.ttl"))
      val files = listOf(
         SourceCode("rdf/ontology.ttl", PREFIXES + "fi:Bond a owl:Class ."),
         SourceCode("rdf/${RdfProjectSettings.PROFILE_FILE_NAME}", """namespaces { "https://ontology.acme.example/fi/": "acme.fi" }""")
      )

      val result = SourceTranspilers.transpile(project, mapOf(SourcesTypes.RDF to files))

      result.messages shouldBe emptyList()
      result.sources.map { it.sourceName } shouldBe listOf("GeneratedFromRdf_0.taxi", RdfAnnotations.SOURCE_NAME)
      val (messages, document) = Compiler(result.sources).compileWithMessages()
      messages.filter { it.severity == Severity.ERROR } shouldBe emptyList()
      document.containsType("acme.fi.Bond") shouldBe true
   }

   it("reports an RDF file it can't read as an error in that file, when the project is compiled") {
      val projectRoot = rdfProject("acme/fi", "acme.fi", "fi:Bond a .")

      val sources = TaxiSourcesLoader.loadPackage(projectRoot)
      val (messages, _) = Compiler(sources).compileWithMessages()

      val error = messages.single { it.severity == Severity.ERROR }
      error.sourceName shouldBe SourceNames.normalize(projectRoot.resolve("rdf/ontology.ttl").toUri())
      error.detailMessage shouldContain "Can't read"
   }

   it("warns, on the profile, about terms that need a decision") {
      val projectRoot = rdfProject("acme/fi", "acme.fi", "fi:Bond a owl:Class ; rdfs:subClassOf fi:Instrument .")

      val sources = TaxiSourcesLoader.loadPackage(projectRoot)

      val warning = sources.messages.single()
      warning.severity shouldBe Severity.WARNING
      warning.sourceName shouldBe SourceNames.normalize(projectRoot.resolve("rdf/${RdfProjectSettings.PROFILE_FILE_NAME}").toUri())
      warning.detailMessage shouldContain "1 things in the RDF files need a decision. Most are settled with a setting in rdf/ontology-import.conf."
      (warning.line to warning.char) shouldBe (1 to 0)
   }

   describe("given files as content") {
      val project = TaxiPackageProject("acme/fi", "0.1.0", additionalSources = mapOf(SourcesTypes.RDF to "rdf/*"))
      val ontology = SourceCode("rdf/ontology.ttl", PREFIXES + "fi:Bond a owl:Class .")

      fun profile(content: String) = SourceCode("rdf/${RdfProjectSettings.PROFILE_FILE_NAME}", content)

      fun transpile(vararg files: SourceCode) = RdfTranspiler().transpile(project, files.toList())

      it("places a problem that isn't in one file on the profile, at the start") {
         val profile = profile("""enums: ["https://ontology.acme.example/fi/Missing"]""")

         val error = transpile(ontology, profile).messages.single()

         error.severity shouldBe Severity.ERROR
         error.detailMessage shouldContain "doesn't match the ontology"
         error.sourceName shouldBe profile.sourceName
         (error.line to error.char) shouldBe (1 to 0)
      }

      it("warns when the lock file the profile names wasn't found") {
         val profile = profile("""lockFile: "../locks/names.json"""")

         val result = transpile(ontology, profile)

         val warning = result.messages.single()
         warning.severity shouldBe Severity.WARNING
         warning.sourceName shouldBe profile.sourceName
         warning.detailMessage shouldContain "names the lock file ../locks/names.json, but it wasn't found"
         warning.detailMessage shouldContain "won't be kept stable"
         result.sources.map { it.sourceName } shouldContain "GeneratedFromRdf_0.taxi"
      }

      it("doesn't warn about a missing lock file when the profile doesn't name one") {
         transpile(ontology, profile("""defaultNamespace: "acme.fi"""")).messages shouldBe emptyList()
      }

      it("is an error for RDF/XML that declares an encoding other than UTF-8") {
         val rdfXml = SourceCode(
            "rdf/ontology.rdf",
            """<?xml version="1.0" encoding="ISO-8859-1"?>
            <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"/>""".trimIndent()
         )

         val error = transpile(rdfXml).messages.single()

         error.severity shouldBe Severity.ERROR
         error.sourceName shouldBe rdfXml.sourceName
         error.detailMessage shouldContain "must be UTF-8"
      }

      it("reads RDF/XML that declares UTF-8") {
         val rdfXml = SourceCode(
            "rdf/ontology.rdf",
            """<?xml version="1.0" encoding="utf-8"?>
            <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"/>""".trimIndent()
         )

         transpile(rdfXml).messages shouldBe emptyList()
      }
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
