package lang.taxi.cli.commands

import lang.taxi.CompilationError
import lang.taxi.Compiler
import lang.taxi.ErrorCodes
import lang.taxi.TaxiDocument
import lang.taxi.cli.CommandFailedException
import lang.taxi.cli.utils.resultLog
import lang.taxi.generators.TaxiProjectEnvironment
import lang.taxi.generators.rdf.RdfImportException
import lang.taxi.generators.rdf.RdfProjectImport
import lang.taxi.generators.rdf.RdfProjectSettings
import lang.taxi.generators.rdf.ReportBucket
import lang.taxi.messages.Severity
import lang.taxi.packages.ImporterConfig
import lang.taxi.packages.SourceTranspilers
import lang.taxi.packages.SourcesTypes
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TaxiSourcesLoader
import lang.taxi.packages.generatedSourceName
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
import kotlin.io.path.writeText

/**
 * What compiling a project does with the lock file of its RDF files, which records the Taxi name given to each term.
 */
enum class LockFileUse {
   /** Write the names this build gave, once the project compiles. `taxi build` does this */
   WRITE,

   /**
    * Fail when the lock file doesn't hold the names this build gives. `taxi publish` does this: taxihub publishes
    * the files committed under the tag, so the lock file has to be written (by `taxi build`) and committed first.
    */
   REQUIRE_CURRENT,
}

private val compileLog = LoggerFactory.getLogger(BuildCommand::class.java)

/** A compiled project. [lockFile] is the lock file of its RDF files, null when it has none */
data class CompiledProject(val doc: TaxiDocument, val lockFile: Path?)

/**
 * Compiles the project, as `taxi build` and `taxi publish` both do: fetches its dependencies, and prints the
 * compiler's messages. Throws a [CommandFailedException] when the project doesn't compile.
 *
 * When the project has RDF files (named under `@taxi/rdf` in taxi.conf), also:
 * - warns about each term that needs a decision in the import profile
 * - fails when the RDF files break names the lock file records, unless the profile allows breaking changes.
 *   This includes deleting all the RDF files, which removes every name the lock file records.
 * - writes the lock file, or checks that it's up to date, as [lockFile] says
 *
 * Loading the project anywhere else only reads the lock file.
 * The RDF files are converted once: loading the project's sources to compile them uses the same conversion.
 */
fun compileProject(environment: TaxiProjectEnvironment, lockFile: LockFileUse): CompiledProject {
   val import = try {
      val project = environment.project
      RdfProjectImport.of(project, SourceTranspilers.files(project, SourcesTypes.RDF))
   } catch (e: RdfImportException) {
      throw CommandFailedException("Build failed: ${e.message}", cause = e)
   } ?: return CompiledProject(compileTaxi(environment), lockFile = null)
   val settings = import.settings
   // Known, as the project is on disk
   val lockFilePath = settings.lockPath ?: return CompiledProject(compileTaxi(environment), lockFile = null)
   val projectRoot = environment.projectRoot.toAbsolutePath().normalize()
   fun describe(path: Path) = projectRoot.relativize(path.toAbsolutePath().normalize())
   // A profile here would be found, and the lock file would stay where it is
   val profileFile = describe(settings.profileFile?.path ?: lockFilePath.resolveSibling(RdfProjectSettings.PROFILE_FILE_NAME))
   val lockFileName = describe(lockFilePath)

   val needsDecision = import.result.report.entries(ReportBucket.NEEDS_DECISION)
   if (needsDecision.isNotEmpty()) {
      // The compiler's messages say how many there are, and where they're settled
      needsDecision.forEach { entry -> compileLog.warn(entry.toText()) }
   }

   val changes = import.result.changes
   if (changes != null && changes.breaking && !settings.profile.allowBreakingChanges) {
      val hint = when (lockFile) {
         LockFileUse.WRITE -> "To build anyway, and record the new names in the lock file, set allowBreakingChanges: true in $profileFile."
         LockFileUse.REQUIRE_CURRENT -> "To publish anyway, set allowBreakingChanges: true in $profileFile, run taxi build to record the new names " +
            "in the lock file, then commit both and tag the commit."
      }
      throw CommandFailedException(
         "Build failed: the RDF files change names that $lockFileName records, which breaks anything that uses them:\n" +
            changes.changes.filter { it.change.breaking }.joinToString("\n") { change ->
               val names = listOfNotNull(change.previousName, change.name?.takeIf { it != change.previousName }).joinToString(" -> ")
               "  ${change.change} ${change.key} $names" + (change.detail?.let { " ($it)" } ?: "")
            },
         hint
      )
   }

   // The import reports each relationship that no concept takes part in as a decision (eg, DOMAIN_MISSING),
   // which says how to settle it in the profile. The compiler's warning about it would say the same thing again.
   val generatedSources = import.result.taxi.indices
      .mapNotNull { CompilerMessages.sourceFile(environment.project.generatedSourceName("GeneratedFromRdf_$it.taxi")) }
      .toSet()
   val reportedAsDecision = { message: CompilationError ->
      message.errorCode == ErrorCodes.RELATIONSHIP_WITHOUT_PARTICIPANTS.errorCode && CompilerMessages.sourceFile(message) in generatedSources
   }
   val doc = compileTaxi(environment, reportedAsDecision)
   val lock = import.result.lock.toJson()
   val lockIsCurrent = settings.lockFile?.content == lock
   if (!lockIsCurrent) {
      when (lockFile) {
         LockFileUse.WRITE -> {
            writeAtomically(lockFilePath, lock)
            compileLog.info("Wrote the names given to the RDF terms to $lockFileName")
         }

         LockFileUse.REQUIRE_CURRENT -> {
            val reason = if (settings.lockFile != null) {
               "doesn't hold the names the RDF files give now" +
                  (changes?.changes?.size?.takeIf { it > 0 }?.let { " (${CompilerMessages.counted(it, "change")})" } ?: "")
            } else {
               "doesn't exist yet"
            }
            throw CommandFailedException(
               "The lock file $lockFileName $reason. It's what keeps the names of the RDF terms the same between versions, " +
                  "so it's published with them.",
               "Run taxi build to write it, then commit it and tag the commit before publishing."
            )
         }
      }
   }
   return CompiledProject(doc, lockFilePath)
}

/**
 * Compiles the project's Taxi, including any converted from its other files, and prints the compiler's messages.
 *
 * Of the messages about a dependency's files, only errors are printed. Its warnings are for whoever maintains it,
 * and there's nothing the project using it can do about them. [reportedElsewhere] picks out messages that
 * say what's already been printed, which are left out too.
 */
private fun compileTaxi(
   environment: TaxiProjectEnvironment,
   reportedElsewhere: (CompilationError) -> Boolean = { false }
): TaxiDocument {
   checkSourceRootExists(environment)
   val (allMessages, doc, dependencyRoots) = loadSources(environment)
   val (dependencyMessages, projectMessages) = allMessages.partition { message ->
      val file = CompilerMessages.sourceFile(message)
      file != null && dependencyRoots.any { file.startsWith(it) }
   }
   val hidden = dependencyMessages.filter { it.severity != Severity.ERROR } + projectMessages.filter(reportedElsewhere)
   if (hidden.isNotEmpty()) {
      compileLog.debug("Not showing ${CompilerMessages.counted(hidden.size, "message")} from dependencies, or already reported")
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

/** The compiler's messages, the compiled document, and the directory of each dependency */
private data class LoadedSources(val messages: List<CompilationError>, val doc: TaxiDocument, val dependencyRoots: List<Path>)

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
   val (messages, doc) = Compiler(taxiProject).compileWithMessages()
   return LoadedSources(messages, doc, dependencyRoots)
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
