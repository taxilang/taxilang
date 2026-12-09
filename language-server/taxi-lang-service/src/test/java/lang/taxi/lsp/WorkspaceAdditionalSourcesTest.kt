package lang.taxi.lsp

import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import lang.taxi.ErrorCodes
import lang.taxi.messages.Severity
import lang.taxi.types.SourceNames
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.DidChangeWatchedFilesParams
import org.eclipse.lsp4j.FileChangeType
import org.eclipse.lsp4j.FileEvent
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.services.LanguageClient
import lang.taxi.lsp.sourceService.WorkspaceSourceService
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.sources.SourceCode
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.kotlin.argThat
import org.mockito.kotlin.mock
import org.mockito.kotlin.timeout
import org.mockito.kotlin.verify
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.copyToRecursively
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * A project can name files in other formats under additionalSources in its taxi.conf. The converters for
 * OpenAPI, Avro and RDF are on the test classpath, so these load as Taxi.
 */
class WorkspaceAdditionalSourcesTest {
   @field:TempDir
   lateinit var workspace: Path

   @field:TempDir
   lateinit var cache: Path

   private val avroSchema = """
      {
        "type": "record",
        "name": "Person",
        "namespace": "com.acme",
        "fields": [
          { "name": "id", "type": "int" },
          { "name": "name", "type": "string" }
        ]
      }
   """.trimIndent()

   private val petstoreSpec = """
      openapi: 3.0.3
      info:
        title: Petstore
        version: 1.0.0
      servers:
        - url: http://petstore.acme.com
      paths:
        /pets/{id}:
          get:
            parameters:
              - name: id
                in: path
                required: true
                schema:
                  type: string
            responses:
              '200':
                description: A pet
                content:
                  application/json:
                    schema:
                      ${'$'}ref: '#/components/schemas/Pet'
      components:
        schemas:
          Pet:
            type: object
            properties:
              name:
                type: string
   """.trimIndent()

   private val taxiConf = """
      name: acme/pets
      version: 1.0.0
      sourceRoot: src/
      additionalSources: {
         "@taxi/openapi": "openapi/*.yaml"
         "@taxi/avro": "avro/*.avsc"
      }
   """.trimIndent()

   @Test
   fun `types from an OpenAPI spec and an Avro schema are loaded with the project's Taxi`() {
      writeProject(taxiConf)
      writeFile("openapi/petstore.taxi.conf", "defaultNamespace: com.acme.pets")

      val compilerService = TaxiCompilerService()
      compilerService.initialize(sourceService())
      val result = compilerService.compile()

      result.errors.filter { it.severity == Severity.ERROR }.shouldBeEmpty()
      result.documentOrEmpty.containsType("com.acme.Person").shouldBeTrue()
      result.documentOrEmpty.containsType("com.acme.pets.Pet").shouldBeTrue()
      result.documentOrEmpty.containsType("acme.Order").shouldBeTrue()
   }

   @Test
   fun `an OpenAPI spec without a settings file is an error on the spec`() {
      val spec = writeProject(taxiConf)

      val diagnostics = loadDiagnostics()

      val error = diagnostics.getValue(SourceNames.normalize(spec.toUri())).single()
      error.severity.shouldBe(DiagnosticSeverity.Error)
      error.message.shouldContain("has no settings file")
      // The Avro schema still loads, and is fine
      diagnostics.keys.filter { it.endsWith(".avsc") }.shouldBeEmpty()
   }

   @Test
   fun `files no converter here reads are left alone`() {
      writeProject(taxiConf.replace(""""@taxi/avro": "avro/*.avsc"""", """"@taxi/protobuf": "proto/*.proto""""))
      writeFile("openapi/petstore.taxi.conf", "defaultNamespace: com.acme.pets")

      loadDiagnostics()[SourceNames.normalize(projectRoot().resolve("taxi.conf"))].orEmpty().shouldBeEmpty()
   }

   @Test
   fun `adding the settings file clears the error on the spec`() {
      val spec = writeProject(taxiConf)
      val specUri = SourceNames.normalize(spec.toUri())
      val compilerService = TaxiCompilerService()
      val documentService = TaxiTextDocumentService(compilerService)
      val client: LanguageClient = mock { }
      documentService.connect(client)
      documentService.initialize(InitializeParams().apply { rootUri = workspace.toUri().toString() }, sourceService())

      verify(client, timeout(10_000)).publishDiagnostics(argThat { uri == specUri && diagnostics.isNotEmpty() })

      // The editor tells the server the settings file was added
      val settingsFile = writeFile("openapi/petstore.taxi.conf", "defaultNamespace: com.acme.pets")
      TaxiWorkspaceService(compilerService).didChangeWatchedFiles(
         DidChangeWatchedFilesParams(listOf(FileEvent(settingsFile.toUri().toString(), FileChangeType.Created)))
      )

      verify(client, timeout(10_000)).publishDiagnostics(PublishDiagnosticsParams(specUri, emptyList()))
   }

   @Test
   fun `files a converter reads, and their settings files, are project input files`() {
      writeProject(
         taxiConf.replace(""""@taxi/openapi": "openapi/*.yaml"""", """"@taxi/openapi": "openapi/specs/*.yaml"
         "@orbital/config": "config/*.conf"""")
      )
      val sourceService = sourceService()
      sourceService.loadSources()

      sourceService.isProjectInputFile(projectRoot().resolve("openapi/specs/petstore.yaml")).shouldBeTrue()
      sourceService.isProjectInputFile(projectRoot().resolve("avro/person.avsc")).shouldBeTrue()
      // A settings file in a directory above the specs
      sourceService.isProjectInputFile(projectRoot().resolve("openapi/petstore.taxi.conf")).shouldBeTrue()

      // Not matched by the glob
      sourceService.isProjectInputFile(projectRoot().resolve("avro/nested/other.avsc")).shouldBeFalse()
      sourceService.isProjectInputFile(projectRoot().resolve("openapi/specs/.petstore.yaml.swp")).shouldBeFalse()
      sourceService.isProjectInputFile(projectRoot().resolve("target/petstore.yaml")).shouldBeFalse()
      sourceService.isProjectInputFile(projectRoot().resolve("README.md")).shouldBeFalse()
      // Nothing converts @orbital/config files
      sourceService.isProjectInputFile(projectRoot().resolve("config/app.conf")).shouldBeFalse()
      // Outside the project
      sourceService.isProjectInputFile(workspace.resolve("elsewhere/petstore.taxi.conf")).shouldBeFalse()
   }

   @Test
   fun `deleting a directory of sources reloads them`() {
      writeProject(taxiConf)
      writeFile("openapi/petstore.taxi.conf", "defaultNamespace: com.acme.pets")
      writeFile("src/more/extra.taxi", "namespace acme\nmodel Extra { id : String }")
      val compilerService = TaxiCompilerService()
      compilerService.initialize(sourceService())
      compilerService.compile().documentOrEmpty.containsType("acme.Extra").shouldBeTrue()

      val directory = projectRoot().resolve("src/more")
      directory.toFile().deleteRecursively()
      TaxiWorkspaceService(compilerService).didChangeWatchedFiles(
         DidChangeWatchedFilesParams(listOf(FileEvent(directory.toUri().toString().trimEnd('/'), FileChangeType.Deleted)))
      )

      compilerService.compilationResults.blockFirst(Duration.ofSeconds(30))
      val result = compilerService.lastCompilation()!!
      result.documentOrEmpty.containsType("acme.Extra").shouldBeFalse()
   }

   @Test
   fun `adding a directory whose name has a dot loads the sources in it`() {
      writeProject(taxiConf)
      writeFile("openapi/petstore.taxi.conf", "defaultNamespace: com.acme.pets")
      val compilerService = TaxiCompilerService()
      compilerService.initialize(sourceService())
      compilerService.compile().documentOrEmpty.containsType("acme.Extra").shouldBeFalse()

      val file = writeFile("src/v1.0/extra.taxi", "namespace acme\nmodel Extra { id : String }")
      TaxiWorkspaceService(compilerService).didChangeWatchedFiles(
         DidChangeWatchedFilesParams(listOf(FileEvent(file.parent.toUri().toString().trimEnd('/'), FileChangeType.Created)))
      )

      compilerService.compilationResults.blockFirst(Duration.ofSeconds(30))
      compilerService.lastCompilation()!!.documentOrEmpty.containsType("acme.Extra").shouldBeTrue()
   }

   @Test
   fun `deleting a converted file removes its types, and they stay removed on later reloads`() {
      writeProject(taxiConf)
      writeFile("openapi/petstore.taxi.conf", "defaultNamespace: com.acme.pets")
      val compilerService = TaxiCompilerService()
      compilerService.initialize(sourceService())
      compilerService.compile().documentOrEmpty.containsType("com.acme.Person").shouldBeTrue()

      val avroFile = projectRoot().resolve("avro/person.avsc")
      avroFile.toFile().delete()
      TaxiWorkspaceService(compilerService).didChangeWatchedFiles(
         DidChangeWatchedFilesParams(listOf(FileEvent(avroFile.toUri().toString(), FileChangeType.Deleted)))
      )
      compilerService.compilationResults.blockFirst(Duration.ofSeconds(30))
      compilerService.lastCompilation()!!.documentOrEmpty.containsType("com.acme.Person").shouldBeFalse()

      compilerService.reloadSourcesAndCompile().documentOrEmpty.containsType("com.acme.Person").shouldBeFalse()
   }

   @Test
   fun `unsaved changes in the editor are kept when the sources are loaded again`() {
      writeProject(taxiConf)
      writeFile("openapi/petstore.taxi.conf", "defaultNamespace: com.acme.pets")
      val compilerService = TaxiCompilerService()
      compilerService.initialize(sourceService())
      val taxiFile = projectRoot().resolve("src/types.taxi").toUri().toString()
      compilerService.updateSource(taxiFile, "namespace acme\nmodel Order { id : String }\nmodel Unsaved {}")

      compilerService.reloadSourcesAndTriggerCompilation()

      compilerService.compilationResults.blockFirst(Duration.ofSeconds(30))
      val result = compilerService.lastCompilation()!!
      result.documentOrEmpty.containsType("acme.Unsaved").shouldBeTrue()
   }

   @Test
   fun `reloads asked for close together load the sources once`() {
      writeProject(taxiConf)
      writeFile("openapi/petstore.taxi.conf", "defaultNamespace: com.acme.pets")
      val loads = AtomicInteger()
      val offline = sourceService()
      val sourceService = object : WorkspaceSourceService by offline {
         override fun loadSources(): List<Pair<TaxiPackageProject?, Sequence<SourceCode>>> {
            loads.incrementAndGet()
            return offline.loadSources()
         }
      }
      val compilerService = TaxiCompilerService()
      compilerService.initialize(sourceService)
      loads.set(0)

      repeat(3) { compilerService.reloadSourcesAndTriggerCompilation() }
      compilerService.compilationResults.blockFirst(Duration.ofSeconds(30))

      loads.get().shouldBe(1)
   }

   @Test
   fun `a warning the converter already reported isn't shown again for the Taxi it generated`() {
      copyRdfAnnotationsPackageIntoWorkspace()
      writeFile(
         "taxi.conf",
         """
         name: acme/fi
         version: 1.0.0
         additionalSources: { "@taxi/rdf": "rdf/*.ttl" }
         dependencies: { "taxi/rdf": "0.1.0" }
         """.trimIndent()
      )
      // An object property with no domain, which no concept takes part in
      val rdfFile = writeFile(
         "rdf/ontology.ttl",
         """
         @prefix fi:   <https://ontology.acme.example/fi/> .
         @prefix owl:  <http://www.w3.org/2002/07/owl#> .
         fi:Bond a owl:Class .
         fi:hasParty a owl:ObjectProperty .
         """.trimIndent()
      )
      val sourceService = sourceService()
      val compilerService = TaxiCompilerService()
      compilerService.initialize(sourceService)

      val result = compilerService.compile()

      // Reported once, as a decision on the RDF file
      val decision = sourceService.sourceMessages().filter { it.detailMessage.startsWith("DOMAIN_MISSING: ") }.single()
      decision.severity.shouldBe(Severity.WARNING)
      decision.sourceName.shouldBe(SourceNames.normalize(rdfFile.toUri()))
      // And not by the compiler, on the generated Taxi
      result.errors.filter { it.errorCode == ErrorCodes.RELATIONSHIP_WITHOUT_PARTICIPANTS.errorCode }.shouldBeEmpty()
      result.errors.filter { it.sourceName.orEmpty().contains("GeneratedFromRdf") }.shouldBeEmpty()
   }

   /**
    * Copies the taxi/rdf package, which declares the annotations on the Taxi converted from RDF files, from its source
    * in this repository into the workspace, where a project that depends on it finds it.
    */
   @OptIn(ExperimentalPathApi::class)
   private fun copyRdfAnnotationsPackageIntoWorkspace() {
      Path.of("../../taxi-packages/rdf").copyToRecursively(workspace.resolve("taxi-rdf"), followLinks = false, overwrite = false)
   }

   @Test
   fun `a project with RDF files that doesn't depend on the package declaring their annotations has one error, on taxi conf`() {
      val taxiConf = writeFile("taxi.conf", "name: acme/fi\nversion: 1.0.0\nadditionalSources: { \"@taxi/rdf\": \"rdf/*.ttl\" }")
      writeFile("rdf/ontology.ttl", "<https://ontology.acme.example/fi/Bond> a <http://www.w3.org/2002/07/owl#Class> .")

      val diagnostics = loadDiagnostics()

      val error = diagnostics.getValue(SourceNames.normalize(taxiConf.toUri())).single()
      error.severity.shouldBe(DiagnosticSeverity.Error)
      error.message.shouldContain("""Add this line to taxi.conf:
           |  dependencies: { "taxi/rdf": "0.1.0" }""".trimMargin())
      diagnostics.filterKeys { it != SourceNames.normalize(taxiConf.toUri()) }.values.flatten().shouldBeEmpty()
   }

   private fun projectRoot(): Path = workspace.resolve("pets")

   /**
    * Writes a project with a Taxi file, an Avro schema and an OpenAPI spec. Returns the spec.
    */
   private fun writeProject(taxiConf: String): Path {
      writeFile("taxi.conf", taxiConf)
      writeFile("src/types.taxi", "namespace acme\nmodel Order { id : String }")
      writeFile("avro/person.avsc", avroSchema)
      return writeFile("openapi/petstore.yaml", petstoreSpec)
   }

   private fun writeFile(name: String, content: String): Path {
      val file = projectRoot().resolve(name)
      file.parent.createDirectories()
      file.writeText(content)
      return file
   }

   private fun loadDiagnostics(): Map<String, List<Diagnostic>> {
      val compilerService = TaxiCompilerService()
      compilerService.initialize(sourceService())
      compilerService.reloadSourcesAndTriggerCompilation()
      return compilerService.compilationResults.blockFirst(Duration.ofSeconds(30))!!.messages
   }

   private fun sourceService() = offlineWorkspaceSourceService(workspace, cache)
}
