package lang.taxi.generators.rdf

import lang.taxi.CompilationMessage
import lang.taxi.messages.Severity
import lang.taxi.packages.SourceTranspiler
import lang.taxi.packages.SourcesType
import lang.taxi.packages.SourcesTypes
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TranspileResult
import lang.taxi.packages.fileName
import lang.taxi.packages.generatedSourceName
import lang.taxi.packages.nameInProject
import lang.taxi.sources.SourceCode

/**
 * Converts the RDF files a project names under `@taxi/rdf` (see [RdfProjectImport]) to Taxi, so they compile
 * with the rest of the project.
 *
 * Each generated source is named `GeneratedFromRdf_<n>.taxi`, in the project's source directory. The declarations
 * of the annotations the generated Taxi uses come with them, named [RdfAnnotations.SOURCE_NAME].
 *
 * Nothing is written to disk. `taxi build` also lists the terms that need a decision, and updates the lock file.
 *
 * A file that can't be read is an error on that file. The files must be UTF-8: an RDF/XML file that declares
 * another encoding is an error. Terms that need a decision in the import profile are a warning, not an error,
 * as is a lock file the profile names that wasn't found among the files (see [RdfProjectSettings]).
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
      }
      if (import == null || import.files.isEmpty()) {
         return TranspileResult.EMPTY
      }
      val sources = import.result.taxi.mapIndexed { index, taxi ->
         SourceCode(project.generatedSourceName("GeneratedFromRdf_$index.taxi"), taxi)
      } + SourceCode(RdfAnnotations.SOURCE_NAME, RdfAnnotations.taxi)
      return TranspileResult(sources, needsDecisionWarning(project, import) + lockNotFoundWarning(import.settings))
   }

   private fun needsDecisionWarning(project: TaxiPackageProject, import: RdfProjectImport): List<CompilationMessage> {
      val needsDecision = import.result.report.entries(ReportBucket.NEEDS_DECISION).size
      if (needsDecision == 0) {
         return emptyList()
      }
      return listOf(CompilationMessage(
         1, 0,
         "$needsDecision things in the RDF files need a decision. Most are settled with a setting in " +
            "${profileName(project, import.settings)}. `taxi build` lists them.",
         (import.settings.profileFile ?: import.files.first()).sourceName,
         Severity.WARNING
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

   /**
    * A lock file the profile names itself, that wasn't among the files. Without a profile, or with the default
    * lock file, a missing lock file is normal: there isn't one until `taxi build` first writes it.
    */
   private fun lockNotFoundWarning(settings: RdfProjectSettings): List<CompilationMessage> {
      val profileFile = settings.profileFile
      if (profileFile == null || settings.lockFile != null || settings.profile.lockFile == NameLock.DEFAULT_FILE_NAME) {
         return emptyList()
      }
      return listOf(CompilationMessage(
         1, 0,
         "The import profile names the lock file ${settings.profile.lockFile}, but it wasn't found. Lock files are " +
            "looked for in the directories holding the RDF files and those above them up to the project root, " +
            "and their names must end .lock.json. Without it, the names given to RDF terms won't be kept stable.",
         profileFile.sourceName,
         Severity.WARNING
      ))
   }
}
