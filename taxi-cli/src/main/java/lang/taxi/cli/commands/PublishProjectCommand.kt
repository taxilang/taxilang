package lang.taxi.cli.commands

import com.beust.jcommander.Parameter
import com.beust.jcommander.Parameters
import lang.taxi.CompilationError
import lang.taxi.cli.CliOptions
import lang.taxi.cli.CommandFailedException
import lang.taxi.cli.UsageException
import lang.taxi.cli.utils.Terminals
import lang.taxi.cli.utils.log
import lang.taxi.cli.utils.resultLog
import lang.taxi.generators.TaxiProjectEnvironment
import lang.taxi.messages.Severity
import lang.taxi.packages.PROJECT_TAXI_FOLDER
import org.springframework.stereotype.Component
import org.taxilang.packagemanager.repository.git.GitCheckout
import org.taxilang.packagemanager.repository.taxihub.PublishException
import org.taxilang.packagemanager.repository.taxihub.PublishJobFailedException
import org.taxilang.packagemanager.repository.taxihub.PublishOptions
import org.taxilang.packagemanager.repository.taxihub.PublishOutcome
import org.taxilang.packagemanager.repository.taxihub.TaxihubPublisher
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.isDirectory

/**
 * Publishes a tagged commit of the project to taxihub. Nothing is uploaded: taxihub is told which tag of
 * which git repository holds the version, and clones, checks and compiles it itself.
 */
@Component
@Parameters(commandDescription = "Publishes the project to taxihub, from a tagged commit in git")
class PublishProjectCommand(private val options: CliOptions) : ProjectShellCommand {
   override val name: String = "publish"

   override val examples = listOf(
      "taxi publish",
      "taxi publish --dry-run",
      "taxi publish --tag release-1.2.0 --timeout 10m",
   )

   @Parameter(names = ["--dry-run"], description = "Ask taxihub to run every check, but record nothing")
   var dryRun: Boolean = false

   @Parameter(
      names = ["--tag"],
      description = "The tag to publish, instead of v<version> or <version>. It must be on the current commit"
   )
   var tag: String? = null

   @Parameter(names = ["--repository"], description = "The URL taxihub clones, instead of the origin remote. https, or what the hub allows, eg: http or file://")
   var repository: String? = null

   @Parameter(names = ["--no-wait"], description = "Don't wait for taxihub to finish. Prints the job's id instead")
   var noWait: Boolean = false

   @Parameter(names = ["--timeout"], description = "How long to wait for taxihub to finish: a number of seconds, minutes or hours, eg: 90s, 10m or 1h")
   var timeout: String = "5m"

   @Parameter(names = ["--skip-local-build"], description = "Don't compile the project here before publishing")
   var skipLocalBuild: Boolean = false

   override fun execute(environment: TaxiProjectEnvironment) {
      if (dryRun && noWait) {
         throw UsageException("--dry-run and --no-wait can't be used together: a dry run's result is only known by waiting for it.", name)
      }
      // Loaded as taxihub will load it. The files the project's transpilers keep in it were checked against the
      // working tree, so they must be committed too
      val stateFiles = if (skipLocalBuild) emptyList() else compileProject(environment, forPublishing = true).stateFiles
      warnIfTaxiFolderNotIgnored(environment.projectRoot)
      val publishOptions = PublishOptions(parseTimeout(timeout), tag, repository, dryRun, wait = !noWait, requiredFiles = stateFiles)

      val printer = PublishProgressPrinter(inPlace = Terminals.isInteractive, quiet = options.quietMode)
      val outcome = try {
         TaxihubPublisher().publish(environment.project, environment.projectRoot, publishOptions, printer::show)
      } catch (e: PublishException) {
         throw CommandFailedException(e.message + compileErrors(e, environment.projectRoot), e.hint, e)
      } finally {
         printer.finish()
      }
      val id = "${environment.project.identifier.name.id} ${environment.project.version}"
      when (outcome) {
         is PublishOutcome.Published -> resultLog.info("Published $id\n  ${outcome.page}")
         is PublishOutcome.AlreadyPublished -> resultLog.info("Already published: $id, from this commit\n  ${outcome.page}")
         PublishOutcome.DryRunPassed -> resultLog.info("Dry run passed: taxihub would publish $id. Nothing was recorded.")
         is PublishOutcome.Accepted -> resultLog.info("taxihub accepted $id (job ${outcome.jobId})\n  ${outcome.page}")
      }
   }

   /**
    * Taxi's own folder in the project holds what it keeps between runs, such as converted files and its log.
    * It shouldn't be committed, so is never published. A self-contained load (as taxihub does) never reads it.
    */
   private fun warnIfTaxiFolderNotIgnored(projectRoot: Path) {
      if (!projectRoot.resolve(PROJECT_TAXI_FOLDER).isDirectory()) return
      if (GitCheckout.isIgnored(projectRoot, PROJECT_TAXI_FOLDER) == false) {
         log().warn(
            "$PROJECT_TAXI_FOLDER/ isn't ignored by git. It's where taxi keeps converted files and its log, which shouldn't " +
               "be committed. Add $PROJECT_TAXI_FOLDER/ to .gitignore."
         )
      }
   }

   /** One line for each of the compiler's messages in a failed job's error */
   private fun compileErrors(e: PublishException, projectRoot: Path): String {
      val error = (e as? PublishJobFailedException)?.error ?: return ""
      return TaxihubPublisher.compileDiagnostics(error).joinToString("") { diagnostic ->
         // A message about a dependency names the package its file is in
         val inPackage = diagnostic["package"]?.let { "$it: " } ?: ""
         "\n  " + inPackage + CompilerMessages.format(compilationError(diagnostic), projectRoot)
      }
   }

   /** One of the compiler's messages in a failed job's error */
   private fun compilationError(diagnostic: Map<*, *>) = CompilationError(
      line = (diagnostic["line"] as? Number)?.toInt() ?: 0,
      char = (diagnostic["char"] as? Number)?.toInt() ?: 0,
      detailMessage = diagnostic["message"].toString(),
      sourceName = diagnostic["sourceName"]?.toString(),
      severity = Severity.entries.firstOrNull { it.name == diagnostic["severity"] } ?: Severity.ERROR,
   )

   /** Reads a timeout such as `90s`, `10m` or `1h` */
   private fun parseTimeout(value: String): Duration {
      val match = Regex("""(\d+)([smh])""").matchEntire(value)
         ?: throw UsageException("--timeout '$value' isn't a length of time. Use eg: 90s, 10m or 1h.", name)
      val amount = match.groupValues[1].toLong()
      return when (match.groupValues[2]) {
         "s" -> Duration.ofSeconds(amount)
         "m" -> Duration.ofMinutes(amount)
         else -> Duration.ofHours(amount)
      }
   }
}
