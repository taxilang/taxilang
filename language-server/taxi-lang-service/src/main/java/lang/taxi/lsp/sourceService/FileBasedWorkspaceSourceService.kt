package lang.taxi.lsp.sourceService

import lang.taxi.CompilationMessage
import lang.taxi.packages.ImporterConfig
import lang.taxi.packages.TaxiPackageLoader
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TaxiPackageSources
import lang.taxi.packages.TaxiSourcesLoader
import lang.taxi.packages.combineReportedWarnings
import lang.taxi.sources.SourceCode
import lang.taxi.types.SourceNames
import lang.taxi.packages.SourceTranspilers
import lang.taxi.packages.isSettingsFile
import lang.taxi.packages.isStateFile
import lang.taxi.utils.PathGlob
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

   @Volatile
   private var sourceMessages: List<CompilationMessage> = emptyList()

   override fun sourceMessages(): List<CompilationMessage> = sourceMessages

   @Volatile
   private var reportedWarnings: Map<String, Set<String>> = emptyMap()

   override fun reportedWarnings(): Map<String, Set<String>> = reportedWarnings

   /**
    * The workspace's projects, as [loadTaxiPackages] last found them.
    */
   @Volatile
   private var projects: List<TaxiPackageProject> = emptyList()

   /**
    * A file matches the pattern of an `additionalSources` entry that a converter on the classpath reads,
    * or is in the project and has a name that converter reads settings from (such as `petstore.taxi.conf`), or keeps
    * state in (such as a lock file).
    */
   override fun isProjectInputFile(path: Path): Boolean {
      val file = path.toAbsolutePath().normalize()
      return projects.any { project ->
         val projectRoot = project.packageRootPath?.toAbsolutePath()?.normalize() ?: return@any false
         if (!file.startsWith(projectRoot)) return@any false
         val relativePath = projectRoot.relativize(file)
         SourceTranspilers.transpilers.any { transpiler ->
            val globs = transpiler.sourcesTypes.mapNotNull { project.additionalSources[it] }
            val fileName = file.fileName.toString()
            globs.isNotEmpty() && (transpiler.isSettingsFile(fileName) || transpiler.isStateFile(fileName) || globs.any { glob ->
               PathGlob(projectRoot, glob).matches(relativePath)
            })
         }
      }
   }

   /**
    * Loads the projects in the workspace, and the packages they depend on.
    *
    * The projects are resolved together, so that a dependency on another project in the workspace
    * uses that project, and so that the workspace gets one version of each package.
    * A dependency that can't be resolved doesn't stop the projects loading: see [dependencyProblems].
    * Neither does a file in another format that can't be converted to Taxi: see [sourceMessages].
    */
   protected fun loadTaxiPackages(): List<TaxiPackageSources> {
      val projects = loadProjects()
      this.projects = projects
      if (projects.isEmpty()) {
         dependencyProblems = emptyList()
         sourceMessages = emptyList()
         reportedWarnings = emptyMap()
         return emptyList()
      }
      val resolution = packageManager(projects).resolve(projects)
      dependencyProblems = resolution.problems
      val dependencies = resolution.packages.map { it.project }
      val packages = projects.map { project ->
         TaxiSourcesLoader.loadPackage(project.packageRootPath!!, project)
      } + dependencies.map { project ->
         TaxiSourcesLoader.loadPackage(project.packageRootPath!!, project, dependency = true)
      }
      sourceMessages = packages.flatMap { it.messages }.distinct()
      reportedWarnings = combineReportedWarnings(packages.map { it.reportedWarnings })
      return packages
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
