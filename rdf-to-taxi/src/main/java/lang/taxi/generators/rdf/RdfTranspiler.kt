package lang.taxi.generators.rdf

import lang.taxi.CompilationMessage
import lang.taxi.messages.Severity
import lang.taxi.packages.SourceTranspiler
import lang.taxi.packages.SourcesType
import lang.taxi.packages.SourcesTypes
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TranspileResult
import lang.taxi.packages.generatedSourceName
import lang.taxi.packages.nameInProject
import lang.taxi.sources.SourceCode
import lang.taxi.types.SourceNames

/**
 * Converts the RDF files a project names under `@taxi/rdf` (see [RdfProjectImport]) to Taxi, so they compile
 * with the rest of the project.
 *
 * Each generated source is named `GeneratedFromRdf_<n>.taxi`, in the project's source directory. The declarations
 * of the annotations the generated Taxi uses come with them, named [RdfAnnotations.SOURCE_NAME].
 *
 * For a project on disk, the lock file, holding the names this conversion gave, is returned to be kept in the
 * project (see [TranspileResult.filesToKeep]). `taxi build` writes it. Nothing is written here.
 *
 * Problems are returned as messages:
 * - A file that can't be read is an error on that file. The files must be UTF-8: an RDF/XML file that declares
 *   another encoding is an error.
 * - Removing, renaming or changing the kind of a declaration the lock file records is an error on the lock file,
 *   unless the profile sets `allowBreakingChanges`. This includes deleting every RDF file while the lock file
 *   remains. As the lock file is only written when the project compiles, it stays as it was.
 * - Each term that needs a decision is a warning, on the profile, or on the first RDF file when there's no profile.
 */
class RdfTranspiler : SourceTranspiler {
   override val sourcesTypes: List<SourcesType> = listOf(SourcesTypes.RDF)

   override fun isSettingsFile(fileName: String): Boolean = RdfProjectSettings.isSettingsFile(fileName)

   override fun transpile(project: TaxiPackageProject, files: List<SourceCode>): TranspileResult {
      val import = try {
         RdfProjectImport.of(project, files)
      } catch (e: RdfImportException) {
         val sourceName = e.fileName ?: files.first().sourceName
         return TranspileResult(emptyList(), listOf(CompilationMessage(e.location, e.message.orEmpty(), sourceName, Severity.ERROR)))
      } ?: return TranspileResult.EMPTY
      val sources = if (import.files.isEmpty()) emptyList() else {
         import.result.taxi.mapIndexed { index, taxi ->
            SourceCode(project.generatedSourceName("GeneratedFromRdf_$index.taxi"), taxi)
         } + SourceCode(RdfAnnotations.SOURCE_NAME, RdfAnnotations.taxi)
      }
      val lockFile = import.settings.lockPath?.let { path ->
         SourceCode(SourceNames.normalize(path.toUri()), import.result.lock.toJson(), path)
      }
      return TranspileResult(
         sources,
         needsDecisionWarnings(import) + breakingChangesError(project, import),
         filesToKeep = listOfNotNull(lockFile)
      )
   }

   private fun needsDecisionWarnings(import: RdfProjectImport): List<CompilationMessage> {
      val sourceName = (import.settings.profileFile ?: import.files.firstOrNull())?.sourceName
      return import.result.report.entries(ReportBucket.NEEDS_DECISION).map { entry ->
         CompilationMessage(1, 0, entry.toText(), sourceName, Severity.WARNING)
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
            "To build anyway, and record the new names in the lock file, set allowBreakingChanges: true in " +
            "${profileName(project, settings)}.",
         lockFile.sourceName,
         Severity.ERROR
      ))
   }

   /**
    * The profile's path from the project root, or where one would be found when there isn't one.
    */
   private fun profileName(project: TaxiPackageProject, settings: RdfProjectSettings): String {
      settings.profileFile?.let { return project.nameInProject(it) }
      val root = project.packageRootPath?.toAbsolutePath()?.normalize()
      val expected = settings.lockPath?.resolveSibling(RdfProjectSettings.PROFILE_FILE_NAME)
      if (root == null || expected == null || !expected.startsWith(root)) {
         return RdfProjectSettings.PROFILE_FILE_NAME
      }
      return root.relativize(expected).joinToString("/")
   }
}
