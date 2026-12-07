package lang.taxi.packages

import lang.taxi.sources.SourceCode
import lang.taxi.sources.SourceCodeLanguages
import lang.taxi.utils.log
import org.taxilang.packagemanager.DependencyFetcher
import org.taxilang.packagemanager.PackageManager
import org.taxilang.packagemanager.TaxiWorkspaceReader
import java.io.FileNotFoundException
import java.nio.file.Files
import java.nio.file.Path
import java.util.ServiceLoader
import kotlin.io.path.isDirectory
import kotlin.io.path.readText

typealias PackageRootDirectory = Path
typealias TaxiConfFilePath = Path

class TaxiSourcesLoader(private val sourceRoot: Path) {
   companion object {
      private val transpilers: List<SourceTranspiler> by lazy {
         ServiceLoader.load(SourceTranspiler::class.java, SourceTranspiler::class.java.classLoader).toList()
      }

      /**
       * The Taxi transpiled from the files [project] keeps in other formats, by every [SourceTranspiler] on the
       * classpath. Loading a project's sources calls this; it's public so anything else that loads a project
       * (eg, a package registry) transpiles it the same way.
       *
       * Throws what a transpiler throws when the files can't be transpiled, or the project names files outside its
       * directory (eg, `lang.taxi.generators.rdf.RdfImportException`), with a message saying which.
       */
      fun transpile(project: TaxiPackageProject): List<SourceCode> = transpilers.flatMap { it.transpile(project) }

      /**
       * The project's `.taxi` files under [sourceRoot], and the Taxi transpiled from its other files
       * (see [SourceTranspiler]).
       */
      private fun projectSources(project: TaxiPackageProject, sourceRoot: Path): List<SourceCode> {
         val sources = TaxiSourcesLoader(sourceRoot).load() + transpile(project)
         if (sources.isEmpty()) {
            log().warn("No sources were found at $sourceRoot.")
         }
         return sources
      }

      private fun packageRootAndTaxiConfAtPath(path: Path): Pair<PackageRootDirectory, TaxiConfFilePath> {
         return if (path.isDirectory()) {
            path to path.resolve("taxi.conf")
         } else {
            path.parent to path
         }
      }

      fun loadPackageAndDependencies(
         packageRootPath: Path,
         project: TaxiPackageProject,
         packageManager: DependencyFetcher = PackageManager.withDefaultRepositorySystem(ImporterConfig.forProject(project)),
         builtInSourcesToInclude: List<SourceCode> = emptyList()
      ): TaxiPackageSources {
         val dependencySources = packageManager.fetchDependencies(project)
            .flatMap { dependency -> projectSources(dependency, dependency.packageRootPath!!) }

         val allDependencies = dependencySources + builtInSourcesToInclude
         return loadPackage(packageRootPath, project, allDependencies)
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

      fun loadPackage(
         path: Path,
         project: TaxiPackageProject,
         dependencySources: List<SourceCode> = emptyList()
      ): TaxiPackageSources {
         val sourceRoot = path.resolve(project.sourceRoot)
         if (project.taxiConfFile == null) {
            error("No taxi.conf file - how did this happen?")
         }
         val sources = projectSources(project, sourceRoot)
         val readme = findReadme(path)

         // A transpiler can give the project and its dependencies the same source (see SourceTranspiler)
         return TaxiPackageSources(project, (sources + dependencySources).distinct(), readme)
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
