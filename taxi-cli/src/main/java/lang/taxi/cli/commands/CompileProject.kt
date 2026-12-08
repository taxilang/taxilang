package lang.taxi.cli.commands

import lang.taxi.Compiler
import lang.taxi.TaxiDocument
import lang.taxi.cli.CommandFailedException
import lang.taxi.cli.utils.resultLog
import lang.taxi.generators.TaxiProjectEnvironment
import lang.taxi.messages.Severity
import lang.taxi.packages.ImporterConfig
import lang.taxi.packages.MalformedTaxiConfFileException
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TaxiPackageSources
import lang.taxi.packages.TaxiSourcesLoader
import lang.taxi.packages.nameInProject
import lang.taxi.packages.StateFileUse
import org.slf4j.LoggerFactory
import org.taxilang.packagemanager.DependencyFetcher
import org.taxilang.packagemanager.PackageManager
import org.taxilang.packagemanager.repository.git.GitCredentialHelper
import org.taxilang.packagemanager.TaxiConfigurationException
import org.taxilang.packagemanager.TaxiDependencyResolutionException
import java.nio.file.Files
import java.nio.file.Path

private val compileLog = LoggerFactory.getLogger(BuildCommand::class.java)

/** A compiled project. [stateFiles] are the files its transpilers keep in it, which are published with it */
data class CompiledProject(val doc: TaxiDocument, val stateFiles: List<Path>)

/**
 * Compiles the project, as `taxi build` and `taxi publish` both do: fetches its dependencies, loads the project,
 * and prints the messages from loading and compiling it. Throws a [CommandFailedException] when the project doesn't
 * compile.
 *
 * For `taxi build`, the files the project's transpilers keep in it are written once it compiles
 * ([StateFileUse.WRITE]). [forPublishing] loads it as taxihub will instead: self-contained, with those files checked
 * (see [TaxiSourcesLoader.loadSelfContained]).
 */
fun compileProject(environment: TaxiProjectEnvironment, forPublishing: Boolean): CompiledProject {
   checkSourceRootExists(environment)
   val (sources, dependencyRoots) = loadSources(environment, forPublishing)
   val doc = compileTaxi(environment, sources, dependencyRoots)
   sources.writeStateFiles().forEach { written ->
      compileLog.info("Wrote ${sources.project.nameInProject(written)}")
   }
   return CompiledProject(doc, sources.stateFiles.map { it.path })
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

private fun loadSources(projectEnvironment: TaxiProjectEnvironment, forPublishing: Boolean): LoadedSources {
   val dependencyRoots = mutableListOf<Path>()
   // Notes where each dependency is, to tell its files from the project's
   fun dependencyFetcher(project: TaxiPackageProject): DependencyFetcher {
      val packageManager = PackageManager.withDefaultRepositorySystem(
         ImporterConfig.forProject(project),
         // A private git dependency is cloned as `git clone` would, by the person running the build
         gitCredentials = GitCredentialHelper()
      )
      return object : DependencyFetcher {
         override fun fetchDependencies(projectConfig: TaxiPackageProject): List<TaxiPackageProject> =
            packageManager.fetchDependencies(projectConfig).also { dependencies ->
               dependencyRoots += dependencies.mapNotNull { it.packageRootPath?.toAbsolutePath()?.normalize() }
            }
      }
   }
   val taxiProject = try {
      if (forPublishing) {
         TaxiSourcesLoader.loadSelfContained(projectEnvironment.projectRoot, ::dependencyFetcher)
      } else {
         val project = projectEnvironment.project
         TaxiSourcesLoader.loadPackageAndDependencies(projectEnvironment.projectRoot, project, dependencyFetcher(project), stateFiles = StateFileUse.WRITE)
      }
   } catch (e: MalformedTaxiConfFileException) {
      val line = e.lineNumber?.let { " (line $it)" } ?: ""
      throw CommandFailedException("Invalid project file ${e.path}$line: ${e.message}", cause = e)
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
