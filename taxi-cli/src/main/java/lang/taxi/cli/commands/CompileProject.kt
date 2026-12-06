package lang.taxi.cli.commands

import lang.taxi.CompilationError
import lang.taxi.Compiler
import lang.taxi.TaxiDocument
import lang.taxi.cli.CommandFailedException
import lang.taxi.cli.utils.resultLog
import lang.taxi.generators.TaxiProjectEnvironment
import lang.taxi.generators.rdf.RdfImportException
import lang.taxi.generators.rdf.RdfProjectImport
import lang.taxi.generators.rdf.RdfProjectSettings
import lang.taxi.generators.rdf.ReportBucket
import lang.taxi.messages.Severity
import lang.taxi.packages.TaxiSourcesLoader
import org.slf4j.LoggerFactory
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
fun compileProject(environment: TaxiProjectEnvironment, lockFile: LockFileUse): TaxiDocument {
   val import = try {
      RdfProjectImport.of(environment.project)
   } catch (e: RdfImportException) {
      throw CommandFailedException("Build failed: ${e.message}", cause = e)
   } ?: return compileTaxi(environment)
   val settings = import.settings
   val projectRoot = environment.projectRoot.toAbsolutePath().normalize()
   fun describe(path: Path) = projectRoot.relativize(path.toAbsolutePath().normalize())
   // A profile here would be found, and the lock file would stay where it is
   val profileFile = describe(settings.profileFile ?: settings.lockFile.resolveSibling(RdfProjectSettings.PROFILE_FILE_NAME))
   val lockFilePath = describe(settings.lockFile)

   val needsDecision = import.result.report.entries(ReportBucket.NEEDS_DECISION)
   if (needsDecision.isNotEmpty()) {
      compileLog.warn("${needsDecision.size} things in the RDF files need a decision. Most are settled with a setting in $profileFile.")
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
         "Build failed: the RDF files change names that $lockFilePath records, which breaks anything that uses them:\n" +
            changes.changes.filter { it.change.breaking }.joinToString("\n") { change ->
               val names = listOfNotNull(change.previousName, change.name?.takeIf { it != change.previousName }).joinToString(" -> ")
               "  ${change.change} ${change.key} $names" + (change.detail?.let { " ($it)" } ?: "")
            },
         hint
      )
   }

   val doc = RdfProjectImport.reusing(environment.project, import) { compileTaxi(environment) }
   val lock = import.result.lock.toJson()
   val lockIsCurrent = settings.lockFile.exists() && settings.lockFile.readText() == lock
   if (!lockIsCurrent) {
      when (lockFile) {
         LockFileUse.WRITE -> {
            writeAtomically(settings.lockFile, lock)
            compileLog.info("Wrote the names given to the RDF terms to $lockFilePath")
         }

         LockFileUse.REQUIRE_CURRENT -> {
            val reason = if (settings.lockFile.exists()) {
               "doesn't hold the names the RDF files give now" +
                  (changes?.changes?.size?.takeIf { it > 0 }?.let { " (${CompilerMessages.counted(it, "change")})" } ?: "")
            } else {
               "doesn't exist yet"
            }
            throw CommandFailedException(
               "The lock file $lockFilePath $reason. It's what keeps the names of the RDF terms the same between versions, " +
                  "so it's published with them.",
               "Run taxi build to write it, then commit it and tag the commit before publishing."
            )
         }
      }
   }
   return doc
}

/**
 * Compiles the project's Taxi, including any converted from its other files, and prints the compiler's messages.
 */
private fun compileTaxi(environment: TaxiProjectEnvironment): TaxiDocument {
   checkSourceRootExists(environment)
   val (messages, doc) = loadSources(environment)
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

private fun loadSources(projectEnvironment: TaxiProjectEnvironment): Pair<List<CompilationError>, TaxiDocument> {
   val taxiProject = try {
      TaxiSourcesLoader.loadPackageAndDependencies(
         projectEnvironment.projectRoot,
         projectEnvironment.project,
      )
   } catch (e: Exception) {
      if (e !is TaxiConfigurationException) throw e
      throw CommandFailedException(
         "Build failed: couldn't fetch the dependencies of ${projectEnvironment.project.identifier.id}." + describeProblems(e),
         "Check the dependencies (and repositories) in taxi.conf.",
         e
      )
   }
   return Compiler(taxiProject).compileWithMessages()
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
