package lang.taxi.packages

import lang.taxi.messages.Severity
import lang.taxi.sources.SourceCode
import lang.taxi.sources.SourceCodeLanguages
import lang.taxi.utils.log
import org.taxilang.packagemanager.DependencyFetcher
import org.taxilang.packagemanager.PackageManager
import org.taxilang.packagemanager.TaxiWorkspaceReader
import java.io.FileNotFoundException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.readText

typealias PackageRootDirectory = Path
typealias TaxiConfFilePath = Path

class TaxiSourcesLoader(private val sourceRoot: Path) {
   companion object {
      /**
       * The project's `.taxi` files under [sourceRoot], and the Taxi transpiled from its other files
       * (see [SourceTranspiler]), with any problems converting them.
       */
      private fun projectSources(project: TaxiPackageProject, sourceRoot: Path): TranspileResult {
         val transpiled = SourceTranspilers.transpile(project)
         val sources = TaxiSourcesLoader(sourceRoot).load() + transpiled.sources
         if (sources.isEmpty()) {
            log().warn("No sources were found at $sourceRoot.")
         }
         return transpiled.copy(sources = sources)
      }

      private fun packageRootAndTaxiConfAtPath(path: Path): Pair<PackageRootDirectory, TaxiConfFilePath> {
         return if (path.isDirectory()) {
            path to path.resolve("taxi.conf")
         } else {
            path.parent to path
         }
      }

      /**
       * Loads the project and its dependencies. [stateFiles] says what to do with the files the project's
       * transpilers keep in it (see [StateFileUse]). A dependency's are only read.
       */
      fun loadPackageAndDependencies(
         packageRootPath: Path,
         project: TaxiPackageProject,
         packageManager: DependencyFetcher = PackageManager.withDefaultRepositorySystem(ImporterConfig.forProject(project)),
         builtInSourcesToInclude: List<SourceCode> = emptyList(),
         stateFiles: StateFileUse = StateFileUse.READ
      ): TaxiPackageSources {
         val dependencies = packageManager.fetchDependencies(project)
            .map { dependency -> projectSources(dependency, dependency.packageRootPath!!) }
            .fold(TranspileResult.EMPTY, TranspileResult::plus)

         val allDependencies = dependencies.sources + builtInSourcesToInclude
         val loaded = loadPackage(packageRootPath, project, allDependencies, stateFiles)
         return loaded.copy(
            messages = (loaded.messages + dependencies.messages).distinct(),
            sourceMap = loaded.sourceMap.combine(dependencies.sourceMap),
            reportedWarnings = (TranspileResult(emptyList(), reportedWarnings = loaded.reportedWarnings) + dependencies).reportedWarnings
         )
      }

      fun loadPackageAndDependencies(path: Path, importer: PackageManager): TaxiPackageSources {
         val (packageRoot, taxiConfFile) = packageRootAndTaxiConfAtPath(path)
         val taxiPackage = TaxiPackageLoader(taxiConfFile).load()
         return loadPackageAndDependencies(packageRoot, taxiPackage, importer)
      }

      fun loadPackageAndDependencies(
         path: Path,
         // Allows us to resolve projects within a workspace (in an IDE)
         // rather than from the repository manager
         workspaceReader: TaxiWorkspaceReader? = null
      ): TaxiPackageSources {
         return loadPackageAndDependencies(path) { taxiPackageProject ->
            PackageManager.withDefaultRepositorySystem(ImporterConfig.forProject(taxiPackageProject), workspaceReader)
         }
      }

      fun loadPackageAndDependencies(path:Path, dependencyFetcherProvider: (TaxiPackageProject) -> DependencyFetcher): TaxiPackageSources {
         val (packageRoot, taxiConfFile) = packageRootAndTaxiConfAtPath(path)
         val taxiPackage = TaxiPackageLoader(taxiConfFile).load()
         val dependencyFetcher = dependencyFetcherProvider(taxiPackage)
         return loadPackageAndDependencies(
            packageRoot,
            taxiPackage,
            dependencyFetcher
         )
      }

      /**
       * Loads the project's own sources, with [dependencySources]. [stateFiles] says what to do with the files
       * the project's transpilers keep in it (see [StateFileUse]).
       */
      fun loadPackage(
         path: Path,
         project: TaxiPackageProject,
         dependencySources: List<SourceCode> = emptyList(),
         stateFiles: StateFileUse = StateFileUse.READ
      ): TaxiPackageSources {
         val sourceRoot = path.resolve(project.sourceRoot)
         if (project.taxiConfFile == null) {
            error("No taxi.conf file - how did this happen?")
         }
         val projectSources = projectSources(project, sourceRoot)
         val readme = findReadme(path)

         // Checking a file that's out of date because the conversion failed would only repeat the failure
         val conversionFailed = projectSources.messages.any { it.severity == Severity.ERROR }
         val stateFileErrors = if (stateFiles == StateFileUse.CHECK && !conversionFailed) {
            StateFiles.check(projectSources.stateFiles, project.packageRootPath)
         } else {
            emptyList()
         }

         // A transpiler can give the project and its dependencies the same source (see SourceTranspiler)
         return TaxiPackageSources(
            project,
            (projectSources.sources + dependencySources).distinct(),
            readme,
            projectSources.messages + stateFileErrors,
            projectSources.sourceMap,
            projectSources.stateFiles,
            stateFiles,
            projectSources.reportedWarnings
         )
      }

      fun findReadme(packageRootPath: Path): SourceCode? {
         if (!Files.isDirectory(packageRootPath)) {
            return null
         }
         val optional =  Files.list(packageRootPath)
            .filter { it.fileName.toString().equals("readme.md", ignoreCase = true) }
            .findFirst()
            .map { path ->
               SourceCode(
                  path.fileName.toString(), path.readText(), path, SourceCodeLanguages.MARKDOWN
               )
            }
         return if (optional.isEmpty) {
            null
         } else {
            optional.get()
         }
      }

      fun loadPackage(path: Path): TaxiPackageSources {
         val (packageRoot, taxiConfFile) = packageRootAndTaxiConfAtPath(path)
         if (!Files.exists(taxiConfFile)) {
            throw FileNotFoundException("No taxi config file exists at $path")
         }
         val taxiPackage = TaxiPackageLoader.forDirectoryOrFilePath(taxiConfFile).load()
         return loadPackage(packageRoot, taxiPackage)
      }
   }

   fun load(): List<SourceCode> {
      return sourceRoot.toFile().walkBottomUp()
         .filter { it.isFile && it.extension == "taxi" }
         .map { file ->
            SourceCode.from(file)
         }
         .toList()
   }
}
