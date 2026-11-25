package lang.taxi.generators.rdf

import java.nio.file.Path
import kotlin.io.path.readText

/**
 * Options for one run of the importer.
 *
 * [lockFile] defaults to the profile's lock file.  [baselineReport] is a JSON report from an earlier run:
 * when given, the run fails if more lines need a decision than it had.
 */
data class RdfImportOptions(
   val outputDirectory: Path,
   val lockFile: Path? = null,
   val baselineReport: Path? = null,
   val allowBreakingChanges: Boolean = false
)

/**
 * What a run of the importer did.
 *
 * [blockedByBreakingChanges] is true when the ontology changed in a way that breaks the generated packages
 * (a term was removed, renamed or changed kind) and breaking changes weren't allowed.  The packages and lock file
 * weren't written: only the report was.
 * [needsDecision] compares the lines needing a decision with the baseline report, when one was given.
 */
data class RdfImportOutcome(
   val result: RdfImportResult,
   val writtenFiles: List<Path>,
   val blockedByBreakingChanges: Boolean,
   val needsDecision: NeedsDecisionComparison?
) {
   val succeeded: Boolean
      get() = !blockedByBreakingChanges && needsDecision?.increased != true

   /**
    * Why the run failed, in a sentence each.  Empty when it succeeded.
    */
   val problems: List<String>
      get() = listOfNotNull(
         if (blockedByBreakingChanges) {
            "The ontology has breaking changes since the last import, so nothing but the report was written. " +
               "Allow breaking changes (allowBreakingChanges in the profile, or --allow-breaking) to write them."
         } else null,
         needsDecision?.takeIf { it.increased }?.describe()
      )
}

/**
 * Runs an import from start to finish: reads the profile's source files and the previous lock file,
 * generates the packages, and writes the packages, the report and the new lock file.
 *
 * Writing the same ontology with the same profile and lock file always gives byte-identical files.
 */
class RdfImportRunner(private val profile: RdfImportProfile) {

   fun run(options: RdfImportOptions): RdfImportOutcome {
      val lockFile = options.lockFile ?: profile.lockFilePath
      val previousLock = NameLock.readIfPresent(lockFile)
      val result = RdfTaxiGenerator(profile, previousLock = previousLock).generate()

      // Read before anything is written, as the baseline may be the report this run is about to replace
      val baselineReport = options.baselineReport?.let { importReportFromJson(it.readText()) }

      val breaking = result.changes?.breaking == true
      val blocked = breaking && !(options.allowBreakingChanges || profile.allowBreakingChanges)
      val written = buildList {
         addAll(RdfImportWriter.writeReport(result, options.outputDirectory))
         if (!blocked) {
            RdfImportWriter.removeObsoletePackages(previousLock, result, options.outputDirectory)
            addAll(RdfImportWriter.writePackages(result, options.outputDirectory))
            add(RdfImportWriter.writeFile(lockFile, result.lock.toJson()))
         }
      }
      val comparison = baselineReport?.let { result.report.compareNeedsDecision(it) }
      return RdfImportOutcome(result, written, blocked, comparison)
   }
}
