package lang.taxi.packages

import lang.taxi.CompilationMessage
import lang.taxi.messages.Severity
import lang.taxi.sources.SourceCode
import lang.taxi.sources.SourceCodeLanguages
import lang.taxi.utils.log
import org.taxilang.packagemanager.DependencyFetcher
import org.taxilang.packagemanager.PackageManager
import org.taxilang.packagemanager.TaxiWorkspaceReader
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.FileVisitOption
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

typealias PackageRootDirectory = Path
typealias TaxiConfFilePath = Path

/**
 * Loads a Taxi project's sources: its `.taxi` files, and the Taxi converted from the files it keeps in other formats
 * (see [SourceTranspiler]).
 *
 * A project can be loaded **self-contained**, as it's published (see [loadSelfContained]): it may only use the files
 * in its own directory and the packages it depends on. A load that isn't self-contained (`taxi build`, the editor,
 * Orbital) can read anything, as the project's files say, except that a project's taxi.conf never reads the
 * environment (see [TaxiPackageLoader.load]), and a dependency's taxi.conf and settings files never read the
 * environment or an `include`. Self-contained, each of these is an error placed in the file that
 * reaches for it, and isn't read:
 * - an environment variable or system property (`${X}` or `${?X}`) in `taxi.conf` or a settings file. A `${...}`
 *   naming another key in the same file is fine
 * - an `include` in `taxi.conf` or a settings file
 * - a file outside the project's directory, named by `sourceRoot`, an `additionalSources` glob, or a symbolic link
 *
 * Only files Taxi reads follow these rules. Others in the project, such as Orbital's `auth.conf`, are left alone,
 * and so is the user's own `~/.taxi/taxi.conf`, which isn't part of any project.
 */
class TaxiSourcesLoader(private val sourceRoot: Path) {
   companion object {
      /**
       * The project's `.taxi` files under [sourceRoot], and the Taxi transpiled from its other files
       * (see [SourceTranspiler]), with any problems converting them. When [selfContained], also any problems with
       * what the project reaches for outside its directory, which isn't read. When [dependency], its settings files
       * are always read as in a self-contained load.
       */
      private fun projectSources(project: TaxiPackageProject, sourceRoot: Path, selfContained: Boolean, dependency: Boolean = false): TranspileResult {
         val boundary = project.packageRootPath?.takeIf { selfContained }?.let { PackageBoundary(project, it) }
         val outside = mutableListOf<CompilationMessage>()
         val taxiSources = if (boundary != null && !boundary.contains(sourceRoot)) {
            outside += listOfNotNull(boundary.checkDirectory(sourceRoot, "sourceRoot", project.sourceRoot))
            emptyList()
         } else if (boundary != null) {
            taxiFilesInPackage(sourceRoot, boundary, outside)
         } else {
            TaxiSourcesLoader(sourceRoot).load()
         }
         val transpiled = SourceTranspilers.transpile(project, selfContained, dependency)
         val sources = taxiSources + transpiled.sources
         if (sources.isEmpty()) {
            log().warn("No sources were found at $sourceRoot.")
         }
         return transpiled.copy(sources = sources, messages = outside + transpiled.messages)
      }

      /**
       * The `.taxi` files under [sourceRoot] that are in the package, read. A file or directory that's outside the
       * package, through a symbolic link, is an error added to [outside], and isn't read or walked. A directory that
       * links lead to more than once is walked once.
       */
      private fun taxiFilesInPackage(sourceRoot: Path, boundary: PackageBoundary, outside: MutableList<CompilationMessage>): List<SourceCode> {
         val inPackage = mutableListOf<Path>()
         val entered = mutableSetOf<Path>()
         Files.walkFileTree(sourceRoot, setOf(FileVisitOption.FOLLOW_LINKS), Int.MAX_VALUE, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
               val problem = boundary.checkFile(dir)
               if (problem != null) outside += problem
               return if (problem == null && entered.add(dir.toRealPath())) FileVisitResult.CONTINUE else FileVisitResult.SKIP_SUBTREE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
               if (attrs.isRegularFile && file.extension == "taxi") {
                  val problem = boundary.checkFile(file)
                  if (problem == null) inPackage.add(file) else outside.add(problem)
               }
               return FileVisitResult.CONTINUE
            }

            // Such as a directory that can't be listed, or a link back to a directory above it
            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE
         })
         return inPackage.map { SourceCode.from(it.toFile()) }
      }

      /**
       * Errors for what [project]'s taxi.conf reaches for outside the package, when loading it self-contained: the
       * environment, another file it includes, or taxi.conf itself being a link to a file outside the package.
       */
      private fun taxiConfProblems(project: TaxiPackageProject): List<CompilationMessage> {
         val taxiConf = project.taxiConfFile?.takeIf { it.isRegularFile() } ?: return emptyList()
         val root = project.packageRootPath ?: taxiConf.parent
         PackageBoundary(project, root).checkFile(taxiConf)?.let { return listOf(it) }
         return HoconFiles.read(SourceCode.from(taxiConf), "taxi.conf", selfContained = true).messages
      }

      private fun packageRootAndTaxiConfAtPath(path: Path): Pair<PackageRootDirectory, TaxiConfFilePath> {
         return if (path.isDirectory()) {
            path to path.resolve("taxi.conf")
         } else {
            path.parent to path
         }
      }

      /**
       * Loads a package as it's published: self-contained (see [TaxiSourcesLoader]), with the files its transpilers
       * keep in it checked ([StateFileUse.CHECK]). `taxi publish` loads a project this way before it asks taxihub to
       * publish it, and taxihub loads the commit it's asked to publish the same way.
       *
       * taxi.conf is read without its `include`s and without the environment. Only `repositories` and `credentials`
       * are taken from the user's own `~/.taxi/taxi.conf`, which is read as usual (see [TaxiPackageLoader.load]).
       * Each problem is an error in [TaxiPackageSources.messages]. A package with any error there mustn't be
       * published. When taxi.conf itself reaches outside the package, those are the only errors: neither the
       * dependencies nor the project's files are loaded.
       *
       * @param packageRoot the directory holding the package's taxi.conf
       * @param dependencyFetcher fetches the package's dependencies, given the package as taxi.conf describes it
       * @throws MalformedTaxiConfFileException when taxi.conf can't be read, doesn't describe a package, or is a link to
       * a file outside the package
       */
      fun loadSelfContained(
         packageRoot: Path,
         dependencyFetcher: (TaxiPackageProject) -> DependencyFetcher = { project ->
            PackageManager.withDefaultRepositorySystem(ImporterConfig.forProject(project))
         }
      ): TaxiPackageSources {
         val project = TaxiPackageLoader.forDirectoryContainingTaxiFile(packageRoot).load(selfContained = true)
         return loadPackageAndDependencies(
            packageRoot,
            project,
            dependencyFetcher(project),
            stateFiles = StateFileUse.CHECK,
            selfContained = true
         )
      }

      /**
       * Loads the project and its dependencies. [stateFiles] says what to do with the files the project's
       * transpilers keep in it (see [StateFileUse]). A dependency's are only read.
       *
       * When [selfContained], the project and each dependency may only use the files in its own directory (see
       * [TaxiSourcesLoader]). Use [loadSelfContained] to also read taxi.conf that way.
       */
      fun loadPackageAndDependencies(
         packageRootPath: Path,
         project: TaxiPackageProject,
         packageManager: DependencyFetcher = PackageManager.withDefaultRepositorySystem(ImporterConfig.forProject(project)),
         builtInSourcesToInclude: List<SourceCode> = emptyList(),
         stateFiles: StateFileUse = StateFileUse.READ,
         selfContained: Boolean = false
      ): TaxiPackageSources {
         if (selfContained) {
            // Fetching dependencies would use what taxi.conf reached for
            val problems = taxiConfProblems(project)
            if (problems.isNotEmpty()) {
               return TaxiPackageSources(project, emptyList(), null, problems, stateFileUse = stateFiles)
            }
         }
         val dependencies = packageManager.fetchDependencies(project)
            .map { dependency ->
               val dependencyConfProblems = if (selfContained) taxiConfProblems(dependency) else emptyList()
               val loaded = projectSources(dependency, dependency.packageRootPath!!, selfContained, dependency = true)
               loaded.copy(messages = dependencyConfProblems + loaded.messages)
            }
            .fold(TranspileResult.EMPTY, TranspileResult::plus)

         val allDependencies = dependencies.sources + builtInSourcesToInclude
         val loaded = loadPackage(packageRootPath, project, allDependencies, stateFiles, selfContained)
         return loaded.copy(
            messages = (loaded.messages + dependencies.messages).distinct(),
            sourceMap = loaded.sourceMap.combine(dependencies.sourceMap),
            reportedWarnings = combineReportedWarnings(listOf(loaded.reportedWarnings, dependencies.reportedWarnings))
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
       * the project's transpilers keep in it (see [StateFileUse]). When [selfContained], the project may only use
       * the files in its own directory (see [TaxiSourcesLoader]).
       *
       * @param dependency true when the project is a package someone else wrote, such as one fetched as a dependency:
       * its settings files are then read as in a self-contained load, never reading the environment or an `include`.
       */
      fun loadPackage(
         path: Path,
         project: TaxiPackageProject,
         dependencySources: List<SourceCode> = emptyList(),
         stateFiles: StateFileUse = StateFileUse.READ,
         selfContained: Boolean = false,
         dependency: Boolean = false
      ): TaxiPackageSources {
         val sourceRoot = path.resolve(project.sourceRoot)
         if (project.taxiConfFile == null) {
            error("No taxi.conf file - how did this happen?")
         }
         val loaded = projectSources(project, sourceRoot, selfContained, dependency)
         val readmeProblem = findReadmePath(path)?.takeIf { selfContained }?.let { PackageBoundary(project, path).checkFile(it) }
         val readme = if (readmeProblem == null) findReadme(path) else null
         val projectSources = loaded.copy(messages = listOfNotNull(readmeProblem) + loaded.messages)

         // Checking a file that's out of date because the conversion failed would only repeat the failure
         val conversionFailed = projectSources.messages.any { it.severity == Severity.ERROR }
         // When self-contained, a state file that's outside the package, through a symbolic link, isn't read
         val boundary = if (selfContained) PackageBoundary(project, path) else null
         val stateFilesOutside = projectSources.stateFiles.mapNotNull { boundary?.checkFile(it.path) }
         val stateFileErrors = if (stateFiles == StateFileUse.CHECK && !conversionFailed) {
            StateFiles.check(projectSources.stateFiles.filter { boundary?.contains(it.path) != false }, project)
         } else {
            emptyList()
         }

         // A transpiler can give the project and its dependencies the same source (see SourceTranspiler)
         return TaxiPackageSources(
            project,
            (projectSources.sources + dependencySources).distinct(),
            readme,
            projectSources.messages + stateFilesOutside + stateFileErrors,
            projectSources.sourceMap,
            projectSources.stateFiles,
            stateFiles,
            projectSources.reportedWarnings
         )
      }

      fun findReadme(packageRootPath: Path): SourceCode? {
         return findReadmePath(packageRootPath)?.let { path ->
            SourceCode(path.fileName.toString(), path.readText(), path, SourceCodeLanguages.MARKDOWN)
         }
      }

      /** The package's readme file (`readme.md`, in any case), or null when there's none */
      private fun findReadmePath(packageRootPath: Path): Path? {
         if (!Files.isDirectory(packageRootPath)) {
            return null
         }
         return Files.list(packageRootPath).use { files ->
            files.filter { it.fileName.toString().equals("readme.md", ignoreCase = true) }.findFirst().orElse(null)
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
