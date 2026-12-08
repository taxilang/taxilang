package lang.taxi.cli.commands

import lang.taxi.Compiler
import lang.taxi.TaxiDocument
import lang.taxi.cli.CommandFailedException
import lang.taxi.cli.utils.resultLog
import lang.taxi.generators.TaxiProjectEnvironment
import lang.taxi.messages.Severity
import lang.taxi.packages.ImporterConfig
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TaxiPackageSources
import lang.taxi.packages.TaxiSourcesLoader
import lang.taxi.packages.TranspileResult
import org.slf4j.LoggerFactory
import org.taxilang.packagemanager.DependencyFetcher
import org.taxilang.packagemanager.PackageManager
import org.taxilang.packagemanager.TaxiConfigurationException
import org.taxilang.packagemanager.TaxiDependencyResolutionException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlin.io.path.createParentDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * What compiling a project does with the files its transpilers keep in it, such as the lock file that records the
 * Taxi name given to each RDF term (see [TranspileResult.filesToKeep]).
 */
enum class KeptFileUse {
   /** Write the files whose content changed, once the project compiles. `taxi build` does this */
   WRITE,

   /**
    * Fail when a file doesn't hold what this build gives it. `taxi publish` does this: taxihub publishes the files
    * committed under the tag, so they have to be written (by `taxi build`) and committed first.
    */
   REQUIRE_CURRENT,
}

private val compileLog = LoggerFactory.getLogger(BuildCommand::class.java)

/** A compiled project. [keptFiles] are the files its transpilers keep in it */
data class CompiledProject(val doc: TaxiDocument, val keptFiles: List<Path>)

/**
 * Compiles the project, as `taxi build` and `taxi publish` both do: fetches its dependencies, and prints the
 * compiler's messages. Throws a [CommandFailedException] when the project doesn't compile.
 *
 * Once it compiles, the files the project's transpilers keep in it are written, or checked, as [keptFiles] says.
 * Loading the project anywhere else only reads them.
 */
fun compileProject(environment: TaxiProjectEnvironment, keptFiles: KeptFileUse): CompiledProject {
   checkSourceRootExists(environment)
   val (sources, dependencyRoots) = loadSources(environment)
   val doc = compileTaxi(environment, sources, dependencyRoots)
   val projectRoot = environment.projectRoot.toAbsolutePath().normalize()
   fun describe(path: Path) = projectRoot.relativize(path.toAbsolutePath().normalize())
   val files = sources.filesToKeep.map { file -> checkNotNull(file.path) { "${file.sourceName} has no path to write it to" } to file.content }
   files.filterNot { (path, content) -> path.exists() && path.readText() == content }.forEach { (path, content) ->
      when (keptFiles) {
         KeptFileUse.WRITE -> {
            writeAtomically(path, content)
            compileLog.info("Wrote ${describe(path)}")
         }

         KeptFileUse.REQUIRE_CURRENT -> throw CommandFailedException(
            "${describe(path)} ${if (path.exists()) "isn't up to date" else "doesn't exist yet"}. It's kept in the project " +
               "so the project converts the same way every time, so it's published with it.",
            "Run taxi build to write it, then commit it and tag the commit before publishing."
         )
      }
   }
   return CompiledProject(doc, files.map { it.first })
}

/**
 * Compiles the project's Taxi, including any converted from its other files, and prints the compiler's messages.
 *
 * Of the messages about a dependency's files, only errors are printed. Its warnings are for whoever maintains it,
 * and there's nothing the project using it can do about them.
 */
private fun compileTaxi(environment: TaxiProjectEnvironment, sources: TaxiPackageSources, dependencyRoots: List<Path>): TaxiDocument {
   val (allMessages, doc) = Compiler(sources).compileWithMessages()
   val (dependencyMessages, projectMessages) = allMessages.partition { message ->
      val file = CompilerMessages.sourceFile(message)
      file != null && dependencyRoots.any { file.startsWith(it) }
   }
   val hidden = dependencyMessages.filter { it.severity != Severity.ERROR }
   if (hidden.isNotEmpty()) {
      compileLog.debug("Not showing ${CompilerMessages.counted(hidden.size, "message")} from dependencies")
   }
   val messages = allMessages - hidden.toSet()
   messages.forEach { message ->
      val formatted = CompilerMessages.format(message, environment.projectRoot)
      when (message.severity) {
         Severity.DISABLED -> {} // do nothing
         Severity.INFO -> compileLog.info(formatted)
         Severity.WARNING -> compileLog.warn(formatted)
         Severity.ERROR -> compileLog.error(formatted)
      }
   }
   if (messages.any { it.severity == Severity.ERROR }) {
      throw CommandFailedException("Build failed: ${CompilerMessages.summary(messages)}")
   }
   if (messages.any { it.severity == Severity.WARNING }) {
      resultLog.info("Compilation succeeded with ${CompilerMessages.summary(messages)}")
   } else {
      resultLog.info("Compilation succeeded")
   }
   return doc
}

/**
 * A sourceRoot that doesn't exist is almost always a mistake (a typo, or the wrong directory), so it fails
 * the build rather than building nothing. An empty source directory is only warned about.
 */
private fun checkSourceRootExists(environment: TaxiProjectEnvironment) {
   val sourceRoot = environment.project.sourceRoot
   val sourceDirectory = environment.projectRoot.resolve(sourceRoot).toAbsolutePath().normalize()
   if (!Files.isDirectory(sourceDirectory)) {
      val projectFile = environment.project.taxiConfFile?.fileName ?: "taxi.conf"
      throw CommandFailedException(
         "The source directory '$sourceRoot' doesn't exist (looked for $sourceDirectory). It's set by sourceRoot in $projectFile.",
         "Create the directory, or change sourceRoot in $projectFile to the directory with your .taxi files."
      )
   }
}

/** The project's sources and its dependencies', and the directory of each dependency */
private data class LoadedSources(val sources: TaxiPackageSources, val dependencyRoots: List<Path>)

private fun loadSources(projectEnvironment: TaxiProjectEnvironment): LoadedSources {
   val project = projectEnvironment.project
   val dependencyRoots = mutableListOf<Path>()
   val taxiProject = try {
      val packageManager = PackageManager.withDefaultRepositorySystem(ImporterConfig.forProject(project))
      // Notes where each dependency is, to tell its files from the project's
      val dependencyFetcher = object : DependencyFetcher {
         override fun fetchDependencies(projectConfig: TaxiPackageProject): List<TaxiPackageProject> =
            packageManager.fetchDependencies(projectConfig).also { dependencies ->
               dependencyRoots += dependencies.mapNotNull { it.packageRootPath?.toAbsolutePath()?.normalize() }
            }
      }
      TaxiSourcesLoader.loadPackageAndDependencies(projectEnvironment.projectRoot, project, dependencyFetcher)
   } catch (e: Exception) {
      if (e !is TaxiConfigurationException) throw e
      throw CommandFailedException(
         "Build failed: couldn't fetch the dependencies of ${projectEnvironment.project.identifier.id}." + describeProblems(e),
         "Check the dependencies (and repositories) in taxi.conf.",
         e
      )
   }
   return LoadedSources(taxiProject, dependencyRoots)
}

/**
 * One line for each dependency that couldn't be resolved, with its line in taxi.conf when known.
 * Empty for other failures, whose details the package manager has already logged.
 */
private fun describeProblems(e: Exception): String {
   if (e !is TaxiDependencyResolutionException) return ""
   return e.problems.joinToString("") { problem ->
      val line = problem.line?.let { " (taxi.conf line $it)" } ?: ""
      "\n  ${problem.message}$line"
   }
}

/**
 * Writes [content] to [target] in one step, so anything reading the file at the same time (an editor, or Orbital
 * loading the project) sees either the old content or the new, never part of it.
 */
internal fun writeAtomically(target: Path, content: String) {
   target.createParentDirectories()
   // Not Files.createTempFile, which would make the file readable only by its owner
   val tempFile = target.resolveSibling(".${target.fileName}.${UUID.randomUUID()}.tmp")
   try {
      tempFile.writeText(content)
      try {
         Files.move(tempFile, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
      } catch (e: AtomicMoveNotSupportedException) {
         Files.move(tempFile, target, StandardCopyOption.REPLACE_EXISTING)
      }
   } finally {
      Files.deleteIfExists(tempFile)
   }
}
