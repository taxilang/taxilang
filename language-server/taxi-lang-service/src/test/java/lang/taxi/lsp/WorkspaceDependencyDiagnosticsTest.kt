package lang.taxi.lsp

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import lang.taxi.lsp.sourceService.FileBasedWorkspaceSourceService
import lang.taxi.packages.ImporterConfig
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.types.SourceNames
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.taxilang.packagemanager.PackageManager
import org.taxilang.packagemanager.RepositorySystemProvider
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

class WorkspaceDependencyDiagnosticsTest {
   @field:TempDir
   lateinit var workspace: Path

   @field:TempDir
   lateinit var cache: Path

   @Test
   fun `a dependency on another project in the workspace at a different version is a warning on its line`() {
      val ordersConf = writeProject(
         "orders",
         """name: acme/orders
version: 1.0.0
sourceRoot: src/
dependencies: {
   "acme/common": "1.0.0"
}
""",
         """import acme.Money
model Order { total : Money }"""
      )
      val commonConf = writeProject(
         "common",
         """name: acme/common
version: 1.1.0
sourceRoot: src/
""",
         """namespace acme
type Money inherits Decimal"""
      )

      val sourceService = sourceService()
      val sources = sourceService.loadSources()

      // Both projects load, each with its own sources
      sources.map { (project, projectSources) -> project!!.identifier.id to projectSources.toList().size }
         .shouldContainExactlyInAnyOrder("acme/orders/1.0.0" to 1, "acme/common/1.1.0" to 1)

      val diagnostics = taxiConfDiagnostics(sourceService)
      val warning = diagnostics.getValue(SourceNames.normalize(ordersConf)).single()
      warning.severity.shouldBe(DiagnosticSeverity.Warning)
      warning.message.shouldBe("Using acme/common 1.1.0 from this workspace. This project asked for 1.0.0.")
      // The dependency is on the fifth line of the file. LSP lines are 0-based.
      warning.range.start.line.shouldBe(4)
      diagnostics.getValue(SourceNames.normalize(commonConf)).shouldBeEmpty()
   }

   @Test
   fun `a dependency that cannot be found is an error on its line and the project still loads`() {
      val ordersConf = writeProject(
         "orders",
         """name: acme/orders
version: 1.0.0
sourceRoot: src/
dependencies: {
   "acme/missing": "3.0.0"
}
""",
         """model Order { id : String }"""
      )

      val sourceService = sourceService()
      val sources = sourceService.loadSources()

      sources.shouldHaveSize(1)
      sources.single().second.toList().shouldHaveSize(1)

      val error = taxiConfDiagnostics(sourceService).getValue(SourceNames.normalize(ordersConf)).single()
      error.severity.shouldBe(DiagnosticSeverity.Error)
      error.message.shouldBe("acme/missing/3.0.0 was not found in the local cache.")
      error.range.start.line.shouldBe(4)
   }

   private fun writeProject(directory: String, taxiConf: String, taxiSource: String): Path {
      val projectRoot = workspace.resolve(directory)
      projectRoot.resolve("src").createDirectories()
      projectRoot.resolve("src/types.taxi").writeText(taxiSource)
      return projectRoot.resolve("taxi.conf").apply { writeText(taxiConf) }
   }

   /**
    * A source service with no remote repositories and its own cache, so nothing is fetched over the network.
    */
   private fun sourceService(): FileBasedWorkspaceSourceService {
      return object : FileBasedWorkspaceSourceService(workspace) {
         override fun packageManager(projects: List<TaxiPackageProject>): PackageManager {
            val (repositorySystem, session) = RepositorySystemProvider.build()
            return PackageManager(ImporterConfig(cache), repositorySystem, session, defaultRepositories = emptyList())
         }
      }
   }

   private fun taxiConfDiagnostics(sourceService: FileBasedWorkspaceSourceService): Map<String, List<Diagnostic>> {
      val compilerService = TaxiCompilerService()
      compilerService.initialize(sourceService)
      compilerService.reloadSourcesAndTriggerCompilation()
      return compilerService.compilationResults.blockFirst(Duration.ofSeconds(30))!!.messages
         .filterKeys { it.endsWith("taxi.conf") }
   }
}
