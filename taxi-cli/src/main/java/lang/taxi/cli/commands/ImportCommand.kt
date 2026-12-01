package lang.taxi.cli.commands

import com.beust.jcommander.Parameter
import com.beust.jcommander.Parameters
import lang.taxi.cli.CommandFailedException
import lang.taxi.cli.UsageException
import lang.taxi.cli.utils.log
import lang.taxi.cli.utils.resultLog
import lang.taxi.generators.TaxiEnvironment
import lang.taxi.generators.rdf.RdfImportException
import lang.taxi.generators.rdf.RdfImportOptions
import lang.taxi.generators.rdf.RdfImportProfile
import lang.taxi.generators.rdf.RdfImportRunner
import org.springframework.stereotype.Component
import java.nio.file.Path

/**
 * Imports a schema from another format as Taxi packages.  Only RDF / OWL ontologies are supported so far:
 *
 * ```
 * taxi import rdf --profile ontology-import.conf --output generated/
 * ```
 *
 * Writes one directory per package, the import report (as text, also printed, and as JSON), and the lock file.
 * Exits with a non-zero code when the ontology has breaking changes since the last import (unless they're allowed),
 * or when more lines need a decision than in a baseline report.
 */
@Component
@Parameters(commandDescription = "Imports an ontology from another format as Taxi packages. Supported formats: rdf", separators = "=")
class ImportCommand : ProjectlessShellCommand {
   override val name: String = "import"

   @Parameter(description = "The format to import. Supported formats: rdf")
   var format: MutableList<String> = mutableListOf()

   @Parameter(names = ["--profile"], required = true, description = "The import profile (a HOCON file). Relative paths in it are read relative to the profile")
   lateinit var profile: String

   @Parameter(names = ["--output"], required = true, description = "The directory to write the packages and the import report to")
   lateinit var output: String

   @Parameter(names = ["--lock"], required = false, description = "The lock file. Defaults to the profile's lockFile setting (ontology-import.lock.json, next to the profile)")
   var lockFile: String? = null

   @Parameter(
      names = ["--baseline-report"],
      required = false,
      description = "A JSON report from an earlier import. The import fails if more lines need a decision than it had"
   )
   var baselineReport: String? = null

   @Parameter(names = ["--allow-breaking"], required = false, description = "Write the packages even when the ontology has breaking changes since the last import")
   var allowBreakingChanges: Boolean = false

   override val examples = listOf("taxi import rdf --profile ontology-import.conf --output generated/")

   override fun execute(environment: TaxiEnvironment) {
      val exitCode = run()
      if (exitCode != 0) {
         throw CommandFailedException("The import failed.")
      }
   }

   /**
    * Runs the import, and returns the process exit code: 0 when it succeeded.
    */
   fun run(): Int {
      when {
         format.isEmpty() -> throw UsageException("Missing argument for 'taxi import': the format to import. Supported formats: rdf.", name)
         format.size > 1 -> throw UsageException("Unexpected argument '${format[1]}' for 'taxi import'. It takes one format.", name)
         format.single().lowercase() != "rdf" -> throw UsageException("Unsupported format '${format.single()}' for 'taxi import'. Supported formats: rdf.", name)
      }
      val outcome = try {
         // Read inside the try, so a profile that is missing or can't be read is reported like any other import error
         val importProfile = RdfImportProfile.load(Path.of(profile))
         RdfImportRunner(importProfile).run(
            RdfImportOptions(
               outputDirectory = Path.of(output),
               lockFile = lockFile?.let { Path.of(it) },
               baselineReport = baselineReport?.let { Path.of(it) },
               allowBreakingChanges = allowBreakingChanges
            )
         )
      } catch (e: RdfImportException) {
         log().error(e.message)
         return 1
      }

      println(outcome.result.report.toText())
      outcome.problems.forEach { log().error(it) }
      resultLog.info("Wrote ${outcome.writtenFiles.size} files to $output")
      return if (outcome.succeeded) 0 else 1
   }
}
