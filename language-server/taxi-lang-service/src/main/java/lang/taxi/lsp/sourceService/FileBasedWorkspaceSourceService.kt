package lang.taxi.lsp.sourceService

import lang.taxi.packages.ImporterConfig
import lang.taxi.packages.TaxiPackageLoader
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TaxiPackageSources
import lang.taxi.packages.TaxiSourcesLoader
import lang.taxi.sources.SourceCode
import lang.taxi.types.SourceNames
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.services.LanguageClient
import org.taxilang.packagemanager.DependencyProblem
import org.taxilang.packagemanager.PackageManager
import java.io.File
import java.net.URI
import java.nio.file.Path

/**
 * Responsible in a LSP service for deciding where to discover sources from.
 * If we find we're running in a taxi project (ie., taxi.conf in the root), then
 * use that to determine where to load sources from.
 *
 * If there's a taxi project with dependencies, will trigger the package loader to go and
 * fetch them.
 *
 * Otherwise, just takes all the sources sitting under the root that end in .taxi
 */
open class FileBasedWorkspaceSourceService(
   private val root: Path,
) : WorkspaceSourceService {

   companion object {
      class Factory : WorkspaceSourceServiceFactory {
         override fun build(params: InitializeParams, client: LanguageClient): WorkspaceSourceService {
            val rootUri = params.rootUri
            val root = File(URI.create(SourceNames.normalize(rootUri)))
            require(root.exists()) { "Fatal error - the workspace root location ($rootUri) doesn't appear to exist" }

            return FileBasedWorkspaceSourceService(root.toPath())
         }
      }
   }

   @Volatile
   private var dependencyProblems: List<DependencyProblem> = emptyList()

   override fun dependencyProblems(): List<DependencyProblem> = dependencyProblems

   /**
    * Loads the projects in the workspace, with the sources of the packages each one depends on.
    *
    * The projects are resolved together, so that a dependency on another project in the workspace
    * uses that project, and so that the workspace gets one version of each package.
    * A dependency that can't be resolved doesn't stop the projects loading: see [dependencyProblems].
    */
   protected fun loadTaxiPackages(): List<TaxiPackageSources> {
      val projects = loadProjects()
      if (projects.isEmpty()) {
         dependencyProblems = emptyList()
         return emptyList()
      }
      val resolution = packageManager(projects).resolve(projects)
      dependencyProblems = resolution.problems
      val sourcesByPackage = resolution.packages.associateWith { resolved ->
         TaxiSourcesLoader(resolved.project.packageRootPath!!).load()
      }
      return projects.map { project ->
         val dependencySources = sourcesByPackage
            .filterKeys { resolved -> project.identifier in resolved.requiredBy }
            .values.flatten()
         TaxiSourcesLoader.loadPackage(project.packageRootPath!!, project, dependencySources)
      }
   }

   protected open fun packageManager(projects: List<TaxiPackageProject>): PackageManager {
      return PackageManager.withDefaultRepositorySystem(ImporterConfig.forProject(projects.first()))
   }

   override fun loadSources(): List<Pair<TaxiPackageProject?, Sequence<SourceCode>>> {
      val packages = loadTaxiPackages()
      // MP: 11-Feb-25: Support multiple projects in workspace.
      return if (packages.isEmpty()) {
         listOf(null to loadAllTaxiFilesUnderRoot())
      } else {
         packages.map {
            it.project to it.sources.asSequence()
         }
      }
   }

   override fun loadProjects(): List<TaxiPackageProject> {
      return FileWorkspaceProjectFinder.findTaxiConfFiles(root).map { taxiConfFile ->
         TaxiPackageLoader(taxiConfFile).load()
      }
   }

   protected fun loadAllTaxiFilesUnderRoot(): Sequence<SourceCode> {
      return root.toFile()
         .walk()
         .filter { it.extension == "taxi" && !it.isDirectory }
         .map { file -> SourceCode.from(file) }
   }
}
