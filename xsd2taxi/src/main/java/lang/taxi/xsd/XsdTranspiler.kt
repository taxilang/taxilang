package lang.taxi.xsd

import com.typesafe.config.ConfigFactory
import io.github.config4k.extract
import lang.taxi.CompilationError
import lang.taxi.generators.combined
import lang.taxi.generators.toTranspileResult
import lang.taxi.generators.transpileError
import lang.taxi.packages.SourceTranspiler
import lang.taxi.packages.SourcesTypes
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TranspileResult
import lang.taxi.packages.fileName
import lang.taxi.packages.isSettingsFile
import lang.taxi.packages.nameInProject
import lang.taxi.sources.SourceCode
import lang.taxi.utils.PathGlob
import org.xml.sax.SAXParseException

/**
 * Converts the XSD files a project names under `@taxi/xsd` (or the older `@orbital/xsd`) to Taxi.
 *
 * The XSDs can have a settings file named `xsd.taxi.conf` in the directory the project's pattern starts from
 * (`xsd/` for `xsd/**/*.xsd`), read as an [XsdReaderConfig]. The settings apply to every XSD the pattern finds.
 * File paths in it are relative to that directory, so a settings file that sets `xsdImportOverrides` must be in a
 * project on disk. A settings file can't include other files.
 *
 * Each XSD is converted on its own. The Taxi generated from `src/xsd/orders.xsd` is named
 * `GeneratedFrom_src/xsd/orders.xsd_<n>.taxi` (the file's path from the project root), in the project's source
 * directory, though no such file is written.
 * An XSD that can't be converted gives an error on that file, and the other files are still converted.
 *
 * Note: unlike other transpilers, converting an XSD can still read files that weren't passed in:
 * - An `xs:import` whose namespace is listed in the settings' `xsdImportOverrides` is read from the file
 *   given there, on disk.
 * - Any other `xs:import` or `xs:include` with a full url (`http://...`, `file:...`) in its `schemaLocation`
 *   is read from that url.
 * - An `xs:import` or `xs:include` with a relative `schemaLocation` (such as `common.xsd`) can't be found,
 *   as the XSD is read from its content, not its location, so the file fails to convert.
 * The other files passed in aren't used to resolve these.
 */
class XsdTranspiler : SourceTranspiler {
   companion object {
      const val SETTINGS_FILE_NAME = "xsd.taxi.conf"
   }

   override val sourcesTypes = setOf(SourcesTypes.XSD, SourcesTypes.XSD_LEGACY)

   override val settingsFileNames = setOf(SETTINGS_FILE_NAME)

   override fun transpile(project: TaxiPackageProject, files: List<SourceCode>): TranspileResult {
      val (settingsFiles, xsds) = files.partition { isSettingsFile(it.fileName) }
      if (xsds.isEmpty()) return TranspileResult.EMPTY
      val settingsFile = settingsFile(project, settingsFiles)
      val config = settingsFile?.let { readSettings(it) } ?: Result.success(XsdReaderConfig.EMPTY)
      // When the settings file has an error, no XSD is converted. The error is reported once, on the settings file.
      config.exceptionOrNull()?.let { e ->
         return transpileError(
            settingsFile!!,
            "The XSD settings file $SETTINGS_FILE_NAME couldn't be used, so the XSDs weren't converted: ${e.message ?: e.toString()}",
            e
         )
      }
      return xsds.map { xsd -> transpile(project, xsd, config.getOrThrow()) }.combined()
   }

   /**
    * The settings file in the directory the project's pattern starts from. In a project on disk, any other file
    * named [SETTINGS_FILE_NAME] that the pattern matches is ignored.
    */
   private fun settingsFile(project: TaxiPackageProject, settingsFiles: List<SourceCode>): SourceCode? {
      val root = project.packageRootPath ?: return settingsFiles.firstOrNull()
      val expected = sourcesTypes.mapNotNull { project.additionalSources[it] }
         .map { glob -> PathGlob(root, glob).fixedBaseDirectory.resolve(SETTINGS_FILE_NAME) }
      return settingsFiles.firstOrNull { file ->
         val path = file.path
         path == null || path.toAbsolutePath().normalize() in expected
      }
   }

   private fun transpile(project: TaxiPackageProject, xsd: SourceCode, config: XsdReaderConfig): TranspileResult {
      val generated = try {
         TaxiGenerator(config = config).generateAsStrings(xsd.content.byteInputStream())
      } catch (e: Exception) {
         // A problem in the XSD itself has its line. A problem in a file it imports doesn't.
         val line = (e as? SAXParseException)?.takeIf { it.systemId == null && it.lineNumber > 0 }
         val message = CompilationError(
            line?.lineNumber ?: 1,
            // The parser counts columns from 1, the compiler from 0
            line?.columnNumber?.minus(1)?.coerceAtLeast(0) ?: 0,
            "The XSD ${xsd.fileName} couldn't be converted to Taxi: ${e.message ?: e.toString()}",
            xsd.sourceName,
            throwable = e
         )
         return TranspileResult(emptyList(), listOf(message))
      }
      return generated.toTranspileResult(project, "GeneratedFrom_${project.nameInProject(xsd)}", xsd)
   }

   /**
    * Reads a settings file from its content. File paths in it are made relative to its directory, so when it
    * wasn't loaded from disk, it can't set any.
    */
   private fun readSettings(settingsFile: SourceCode): Result<XsdReaderConfig> {
      val config = try {
         ConfigFactory.parseString(settingsFile.content).resolve().extract<XsdReaderConfig>()
      } catch (e: Exception) {
         return Result.failure(e)
      }
      val directory = settingsFile.path?.toAbsolutePath()?.parent
      return when {
         directory != null -> Result.success(config.makeFilePathsRelativeTo(directory))
         config.xsdImportOverrides.isNotEmpty() -> Result.failure(
            IllegalArgumentException(
               "xsdImportOverrides can only be used in a project on disk, as the files it names are found relative to the settings file."
            )
         )
         else -> Result.success(config)
      }
   }
}
