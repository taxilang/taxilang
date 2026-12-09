package lang.taxi.generators.rdf

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldEndWith
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.collections.shouldContain
import lang.taxi.Compiler
import lang.taxi.ErrorCodes
import lang.taxi.messages.Severity
import lang.taxi.packages.SourceTranspilers
import lang.taxi.packages.SourcesTypes
import lang.taxi.packages.StateFileUse
import lang.taxi.packages.TaxiPackageLoader
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TaxiPackageSources
import lang.taxi.packages.TaxiSourcesLoader
import lang.taxi.sources.SourceCode
import lang.taxi.types.SourceNames
import org.taxilang.packagemanager.DependencyFetcher
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.writeText

/**
 * Loading a Taxi project whose RDF files are named in its taxi.conf.
 */
class RdfTranspilerSpec : DescribeSpec({

   /**
    * A project with no .taxi files, holding one Turtle file whose terms are under [namespace]. It depends on the
    * package declaring the annotations the generated Taxi uses, at [annotationsVersion], or not at all when null.
    */
   fun rdfProject(name: String, namespace: String, turtle: String, annotationsVersion: String? = "0.1.0"): Path {
      val projectRoot = Files.createTempDirectory("rdf-project")
      val dependencies = annotationsVersion?.let { """dependencies: { "${RdfAnnotations.PACKAGE}": "$it" }""" }.orEmpty()
      projectRoot.resolve("taxi.conf").writeText(
         """
         name: $name
         version: 0.1.0
         additionalSources: { "@taxi/rdf" = "rdf/*.ttl" }
         $dependencies
         """.trimIndent()
      )
      projectRoot.resolve("rdf").createDirectories()
      projectRoot.resolve("rdf/${RdfProjectSettings.PROFILE_FILE_NAME}")
         .writeText("""namespaces { "https://ontology.acme.example/fi/": "$namespace" }""")
      projectRoot.resolve("rdf/ontology.ttl").writeText(PREFIXES + turtle)
      return projectRoot
   }

   fun load(projectRoot: Path): TaxiPackageProject = TaxiPackageLoader.forDirectoryContainingTaxiFile(projectRoot).load()

   /**
    * Fetches the package declaring the annotations the generated Taxi uses, from its directory, and [others].
    */
   fun withAnnotationsPackage(vararg others: Path) = object : DependencyFetcher {
      override fun fetchDependencies(projectConfig: TaxiPackageProject) = listOf(*others, rdfAnnotationsPackage).map { load(it) }
   }

   fun loadWithDependencies(projectRoot: Path, vararg others: Path): TaxiPackageSources =
      TaxiSourcesLoader.loadPackageAndDependencies(projectRoot, load(projectRoot), withAnnotationsPackage(*others))

   it("adds only the Taxi converted from the project's RDF files to its sources") {
      val projectRoot = rdfProject("acme/fi", "acme.fi", "fi:Bond a owl:Class .")

      TaxiSourcesLoader.loadPackage(projectRoot).sources.map { it.sourceName } shouldBe listOf(
         SourceNames.normalize(projectRoot.resolve("GeneratedFromRdf_0.taxi").toUri())
      )
   }

   it("compiles with the package declaring the annotations, as a dependency") {
      val projectRoot = rdfProject("acme/fi", "acme.fi", "fi:Bond a owl:Class .")

      val sources = loadWithDependencies(projectRoot)

      sources.messages shouldBe emptyList()
      val (messages, document) = Compiler(sources).compileWithMessages()
      messages.filter { it.severity == Severity.ERROR } shouldBe emptyList()
      document.concept("acme.fi.Bond").annotations.map { it.qualifiedName } shouldBe listOf(RdfAnnotations.IRI)
   }

   it("adds the Taxi converted from a dependency's RDF files") {
      val dependencyRoot = rdfProject("acme/party", "acme.party", "fi:LegalEntity a owl:Class .")
      val projectRoot = rdfProject("acme/fi", "acme.fi", "fi:Bond a owl:Class .")

      val sources = loadWithDependencies(projectRoot, dependencyRoot)

      sources.sources.map { it.sourceName } shouldContainExactlyInAnyOrder listOf(
         SourceNames.normalize(projectRoot.resolve("GeneratedFromRdf_0.taxi").toUri()),
         SourceNames.normalize(dependencyRoot.resolve("GeneratedFromRdf_0.taxi").toUri()),
         SourceNames.normalize(rdfAnnotationsPackage.resolve("src/rdf.taxi").toUri())
      )
      val (messages, document) = Compiler(sources).compileWithMessages()
      messages.filter { it.severity == Severity.ERROR } shouldBe emptyList()
      document.containsType("acme.fi.Bond") shouldBe true
      document.containsType("acme.party.LegalEntity") shouldBe true
      sources.stateFiles.map { it.path } shouldBe listOf(projectRoot.resolve("rdf/${NameLock.FILE_NAME}"))
   }

   describe("without the package declaring the annotations as a dependency") {
      it("is one error, in taxi.conf, giving the line to add") {
         val projectRoot = rdfProject("acme/fi", "acme.fi", "fi:Bond a owl:Class .", annotationsVersion = null)

         val error = TaxiSourcesLoader.loadPackage(projectRoot).messages.single()
         error.severity shouldBe Severity.ERROR
         error.sourceName shouldBe SourceNames.normalize(projectRoot.resolve("taxi.conf").toUri())
         (error.line to error.char) shouldBe (1 to 0)
         error.detailMessage shouldBe """
            This project has RDF files, so it needs the taxi/rdf package, which declares the annotations on the Taxi converted from them. Add this line to taxi.conf:
              dependencies: { "taxi/rdf": "0.1.0" }
         """.trimIndent()
      }

      it("gives no other error when the project is compiled, as the compiler accepts annotations it has no declaration for") {
         val projectRoot = rdfProject("acme/fi", "acme.fi", "fi:Bond a owl:Class .", annotationsVersion = null)

         val (messages, _) = Compiler(TaxiSourcesLoader.loadPackage(projectRoot)).compileWithMessages()

         messages.single().detailMessage shouldStartWith "This project has RDF files, so it needs the taxi/rdf package"
      }

      it("is no error for a project whose RDF patterns match no files") {
         val projectRoot = rdfProject("acme/fi", "acme.fi", "fi:Bond a owl:Class .", annotationsVersion = null)
         projectRoot.resolve("rdf/ontology.ttl").deleteExisting()

         TaxiSourcesLoader.loadPackage(projectRoot).messages.filter { it.severity == Severity.ERROR } shouldBe emptyList()
      }
   }

   it("accepts any version of the package declaring the annotations") {
      val projectRoot = rdfProject("acme/fi", "acme.fi", "fi:Bond a owl:Class .", annotationsVersion = "9.9.9")

      TaxiSourcesLoader.loadPackage(projectRoot).messages shouldBe emptyList()
   }

   it("names the package declaring the annotations, at its latest version, as its taxi.conf does") {
      val annotationsPackage = load(rdfAnnotationsPackage)

      annotationsPackage.name shouldBe RdfAnnotations.PACKAGE
      annotationsPackage.version shouldBe RdfAnnotations.PACKAGE_VERSION
   }

   it("converts RDF files given only as content, with no files on disk") {
      val project = TaxiPackageProject(
         "acme/fi", "0.1.0",
         dependencies = mapOf(RdfAnnotations.PACKAGE to "0.1.0"),
         additionalSources = mapOf(SourcesTypes.RDF to "rdf/*.ttl")
      )
      val files = listOf(
         SourceCode("rdf/ontology.ttl", PREFIXES + "fi:Bond a owl:Class ."),
         SourceCode("rdf/${RdfProjectSettings.PROFILE_FILE_NAME}", """namespaces { "https://ontology.acme.example/fi/": "acme.fi" }""")
      )

      val result = SourceTranspilers.transpile(project, mapOf(SourcesTypes.RDF to files))

      result.messages shouldBe emptyList()
      result.sources.map { it.sourceName } shouldBe listOf("GeneratedFromRdf_0.taxi")
      // There's nowhere to write the lock file
      result.stateFiles shouldBe emptyList()
      val (messages, document) = Compiler(result.sources + SourceCode("rdf.taxi", rdfAnnotationsTaxi)).compileWithMessages()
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

   it("warns, on the profile, about each term that needs a decision") {
      val projectRoot = rdfProject(
         "acme/fi", "acme.fi",
         "fi:Bond a owl:Class ; rdfs:subClassOf fi:Instrument .\nfi:hasParty a owl:ObjectProperty ."
      )

      val sources = TaxiSourcesLoader.loadPackage(projectRoot)

      sources.messages.forEach { warning ->
         warning.severity shouldBe Severity.WARNING
         warning.sourceName shouldBe SourceNames.normalize(projectRoot.resolve("rdf/${RdfProjectSettings.PROFILE_FILE_NAME}").toUri())
         (warning.line to warning.char) shouldBe (1 to 0)
      }
      val messages = sources.messages.map { it.detailMessage }
      messages shouldHaveSize 2
      messages.single { it.startsWith("UNDECLARED_TERM: ") } shouldContain "https://ontology.acme.example/fi/Instrument"
      messages.single { it.startsWith("DOMAIN_MISSING: ") } shouldContain "https://ontology.acme.example/fi/hasParty"
      messages.forEach { it shouldEndWith ". Most decisions are settled with a setting in rdf/${RdfProjectSettings.PROFILE_FILE_NAME}." }
   }

   it("reports a relationship no concept takes part in once, as a decision, not also as a compiler warning") {
      val projectRoot = rdfProject("acme/fi", "acme.fi", "fi:Bond a owl:Class .\nfi:hasParty a owl:ObjectProperty .")

      val (messages, _) = Compiler(loadWithDependencies(projectRoot)).compileWithMessages()

      messages.map { it.detailMessage.substringBefore(':') } shouldContain "DOMAIN_MISSING"
      messages.filter { it.errorCode == ErrorCodes.RELATIONSHIP_WITHOUT_PARTICIPANTS.errorCode } shouldBe emptyList()
   }

   it("places a warning about a term on the first RDF file when there's no profile") {
      val projectRoot = rdfProject("acme/fi", "acme.fi", "fi:hasParty a owl:ObjectProperty .")
      projectRoot.resolve("rdf/${RdfProjectSettings.PROFILE_FILE_NAME}").deleteExisting()

      val messages = TaxiSourcesLoader.loadPackage(projectRoot).messages

      messages.map { it.detailMessage.substringBefore(':') } shouldContain "DOMAIN_MISSING"
      messages.map { it.sourceName }.toSet() shouldBe setOf(SourceNames.normalize(projectRoot.resolve("rdf/ontology.ttl").toUri()))
      messages.forEach { it.detailMessage shouldEndWith ". Most decisions are settled with a setting in rdf/${RdfProjectSettings.PROFILE_FILE_NAME}." }
   }

   describe("keeping names stable") {
      fun lockPath(projectRoot: Path) = projectRoot.resolve("rdf/${NameLock.FILE_NAME}")

      /**
       * Loads the project, and writes the lock file it gives, as `taxi build` does.
       */
      fun loadAndWriteLock(projectRoot: Path): TaxiPackageSources {
         val sources = TaxiSourcesLoader.loadPackage(projectRoot, load(projectRoot), stateFiles = StateFileUse.WRITE)
         sources.writeStateFiles()
         return sources
      }

      it("gives the lock file, with the names given, to keep in the project") {
         val projectRoot = rdfProject("acme/fi", "acme.fi", "fi:Bond a owl:Class .")

         val lock = TaxiSourcesLoader.loadPackage(projectRoot).stateFiles.single()

         lock.path shouldBe lockPath(projectRoot)
         NameLock.fromJson(lock.content).names.map { it.name } shouldBe listOf("acme.fi.Bond")
      }

      it("is an error on the lock file when the RDF files remove a name it records, unless the profile allows it") {
         val projectRoot = rdfProject("acme/fi", "acme.fi", "fi:Bond a owl:Class .\nfi:Loan a owl:Class .")
         loadAndWriteLock(projectRoot)
         projectRoot.resolve("rdf/ontology.ttl").writeText(PREFIXES + "fi:Bond a owl:Class .")

         val error = TaxiSourcesLoader.loadPackage(projectRoot).messages.single()

         error.severity shouldBe Severity.ERROR
         error.sourceName shouldBe SourceNames.normalize(lockPath(projectRoot).toUri())
         error.detailMessage shouldBe """
            The RDF files change names that rdf/ontology-import.lock.json records, which breaks anything that uses them:
              REMOVED https://ontology.acme.example/fi/Loan acme.fi.Loan (no longer emitted)
            To allow it, set allowBreakingChanges: true in rdf/ontology-import.conf, and run taxi build to record the new names in the lock file.
         """.trimIndent()

         projectRoot.resolve("rdf/${RdfProjectSettings.PROFILE_FILE_NAME}").writeText(
            """namespaces { "https://ontology.acme.example/fi/": "acme.fi" }""" + "\nallowBreakingChanges: true"
         )
         TaxiSourcesLoader.loadPackage(projectRoot).messages shouldBe emptyList()
      }

      it("is an error on the lock file when every RDF file is deleted while it records names") {
         val projectRoot = rdfProject("acme/fi", "acme.fi", "fi:Bond a owl:Class .")
         loadAndWriteLock(projectRoot)
         projectRoot.resolve("rdf/ontology.ttl").deleteExisting()

         val sources = TaxiSourcesLoader.loadPackage(projectRoot)

         sources.sources shouldBe emptyList()
         val error = sources.messages.single { it.severity == Severity.ERROR }
         error.sourceName shouldBe SourceNames.normalize(lockPath(projectRoot).toUri())
         error.detailMessage shouldContain "REMOVED https://ontology.acme.example/fi/Bond acme.fi.Bond"
         NameLock.fromJson(sources.stateFiles.single().content).names shouldBe emptyList()
      }
   }

   describe("given files as content") {
      val project = TaxiPackageProject(
         "acme/fi", "0.1.0",
         dependencies = mapOf(RdfAnnotations.PACKAGE to "0.1.0"),
         additionalSources = mapOf(SourcesTypes.RDF to "rdf/*")
      )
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

      it("doesn't warn about a missing lock file") {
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
