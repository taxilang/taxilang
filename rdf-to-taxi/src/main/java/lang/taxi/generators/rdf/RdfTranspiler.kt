package lang.taxi.generators.rdf

import lang.taxi.CompilationMessage
import lang.taxi.ErrorCodes
import lang.taxi.messages.Severity
import lang.taxi.packages.SourceTranspiler
import lang.taxi.packages.StateFile
import lang.taxi.packages.SourcesType
import lang.taxi.packages.SourcesTypes
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TranspileResult
import lang.taxi.packages.generatedSourceName
import lang.taxi.packages.nameInProject
import lang.taxi.packages.projectMessage
import lang.taxi.sources.SourceCode

/**
 * Converts the RDF files a project names under `@taxi/rdf` (see [RdfProjectImport]) to Taxi, so they compile
 * with the rest of the project.
 *
 * Each generated source is named `GeneratedFromRdf_<n>.taxi`, in the project's source directory. The annotations the
 * generated Taxi uses are declared in the [RdfAnnotations.PACKAGE] package, so a project with RDF files must depend on
 * it.
 *
 * For a project on disk, the lock file, holding the names this conversion gave, is returned as a state file
 * (see [TranspileResult.stateFiles]). Whoever loads the project decides whether it's written. Nothing is written here.
 *
 * Problems are returned as messages:
 * - A project with RDF files that doesn't depend on that package is an error on taxi.conf, giving the line to add.
 *   The generated Taxi is still returned. The compiler accepts annotations it has no declaration for, so leaving the
 *   package out causes no other errors.
 * - A file that can't be read is an error on that file. The files must be UTF-8: an RDF/XML file that declares
 *   another encoding is an error.
 * - Removing, renaming or changing the kind of a declaration the lock file records is an error on the lock file,
 *   unless the profile sets `allowBreakingChanges`. This includes deleting every RDF file while the lock file
 *   remains. As the lock file is only written when the project compiles, it stays as it was.
 * - Each term that needs a decision is a warning, on the profile, or on the first RDF file when there's no profile.
 *   A relationship no concept takes part in is one of these (`DOMAIN_MISSING`), so the compiler's own warning about
 *   it in the generated Taxi is left out: the decision says how to settle it in the profile.
 */
class RdfTranspiler : SourceTranspiler {
   override val sourcesTypes: Set<SourcesType> = setOf(SourcesTypes.RDF)

   override val settingsFileNames = setOf(RdfProjectSettings.PROFILE_FILE_NAME)

   override val stateFileNames = setOf(NameLock.FILE_NAME)

   override fun transpile(project: TaxiPackageProject, files: List<SourceCode>): TranspileResult {
      val import = try {
         RdfProjectImport.of(project, files)
      } catch (e: RdfImportException) {
         val sourceName = e.fileName ?: files.first().sourceName
         return TranspileResult(emptyList(), listOf(CompilationMessage(e.location, e.message.orEmpty(), sourceName, Severity.ERROR)))
      } ?: return TranspileResult.EMPTY
      val generated = if (import.files.isEmpty()) emptyList() else {
         import.result.taxi.mapIndexed { index, taxi ->
            SourceCode(project.generatedSourceName("GeneratedFromRdf_$index.taxi"), taxi)
         }
      }
      val lockFile = import.settings.lockPath?.let { path -> StateFile(path, import.result.lock.toJson()) }
      return TranspileResult(
         generated,
         missingAnnotationsPackage(project, import) + needsDecisionWarnings(project, import) + breakingChangesError(project, import),
         stateFiles = listOfNotNull(lockFile),
         reportedWarnings = generated.associate { it.sourceName to setOf(ErrorCodes.RELATIONSHIP_WITHOUT_PARTICIPANTS.errorCode) }
      )
   }

   /**
    * An error, placed in taxi.conf, when the project has RDF files but doesn't depend on the package declaring the
    * annotations the generated Taxi uses. Any version of the package will do.
    */
   private fun missingAnnotationsPackage(project: TaxiPackageProject, import: RdfProjectImport): List<CompilationMessage> {
      if (import.files.isEmpty() || RdfAnnotations.PACKAGE in project.dependencies) {
         return emptyList()
      }
      return listOf(project.projectMessage(
         "This project has RDF files, so it needs the ${RdfAnnotations.PACKAGE} package, which declares the annotations " +
            "on the Taxi converted from them. Add this line to taxi.conf:\n" +
            "  dependencies: { \"${RdfAnnotations.PACKAGE}\": \"${RdfAnnotations.PACKAGE_VERSION}\" }"
      ))
   }

   private fun needsDecisionWarnings(project: TaxiPackageProject, import: RdfProjectImport): List<CompilationMessage> {
      val sourceName = (import.settings.profileFile ?: import.files.firstOrNull())?.sourceName
      val settledIn = "Most decisions are settled with a setting in ${profileName(project, import.settings)}."
      return import.result.report.entries(ReportBucket.NEEDS_DECISION).map { entry ->
         CompilationMessage(1, 0, "${entry.toText()}. $settledIn", sourceName, Severity.WARNING)
      }
   }

   /**
    * One error, on the lock file, listing the changes to names it records that break anything using them.
    */
   private fun breakingChangesError(project: TaxiPackageProject, import: RdfProjectImport): List<CompilationMessage> {
      val settings = import.settings
      val breaking = import.result.changes?.changes.orEmpty().filter { it.change.breaking }
      val lockFile = settings.lockFile
      if (breaking.isEmpty() || lockFile == null || settings.profile.allowBreakingChanges) {
         return emptyList()
      }
      val changes = breaking.joinToString("\n") { change ->
         val names = listOfNotNull(change.previousName, change.name?.takeIf { it != change.previousName }).joinToString(" -> ")
         "  ${change.change} ${change.key} $names" + (change.detail?.let { " ($it)" } ?: "")
      }
      return listOf(CompilationMessage(
         1, 0,
         "The RDF files change names that ${project.nameInProject(lockFile)} records, which breaks anything that uses them:\n" +
            changes + "\n" +
            "To allow it, set allowBreakingChanges: true in ${profileName(project, settings)}, and run taxi build " +
            "to record the new names in the lock file.",
         lockFile.sourceName,
         Severity.ERROR
      ))
   }

   /**
    * The profile's path from the project root, or where one would be found when there isn't one.
    */
   private fun profileName(project: TaxiPackageProject, settings: RdfProjectSettings): String {
      settings.profileFile?.let { return project.nameInProject(it) }
      val expected = settings.lockPath?.resolveSibling(RdfProjectSettings.PROFILE_FILE_NAME)
         ?: return RdfProjectSettings.PROFILE_FILE_NAME
      return project.nameInProject(expected)
   }
}
