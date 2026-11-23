package lang.taxi.generators.rdf

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.writeText

/**
 * Writes an import's packages to an output directory: one directory per package, holding its `taxi.conf`
 * and its sources under `src/`.  The package holding the RDF annotations is written alongside them.
 *
 * Generated sources are overwritten on every run, so a package's `src/` directory is cleared before it's written.
 */
object RdfImportWriter {
   /**
    * Writes the packages, and returns the paths of the files written.
    */
   fun writePackages(result: RdfImportResult, outputDirectory: Path): List<Path> {
      val packages = listOfNotNull(result.annotationsPackage) + result.packages
      return packages.flatMap { generatedPackage -> writePackage(generatedPackage, outputDirectory) }
   }

   private fun writePackage(generatedPackage: GeneratedPackage, outputDirectory: Path): List<Path> {
      val packageDirectory = outputDirectory.resolve(generatedPackage.directoryName)
      val sourceDirectory = packageDirectory.resolve(GeneratedPackage.SOURCE_ROOT)
      if (sourceDirectory.exists()) {
         sourceDirectory.toFile().deleteRecursively()
      }
      sourceDirectory.createDirectories()
      val taxiConf = packageDirectory.resolve("taxi.conf")
      taxiConf.writeText(generatedPackage.taxiConf)
      val sources = generatedPackage.sources.map { (fileName, content) ->
         sourceDirectory.resolve(fileName).also { it.writeText(content) }
      }
      return listOf(taxiConf) + sources
   }

   const val REPORT_TEXT_FILE = "import-report.txt"
   const val REPORT_JSON_FILE = "import-report.json"

   /**
    * Writes the import report, as text and as JSON, to the output directory.
    */
   fun writeReport(result: RdfImportResult, outputDirectory: Path): List<Path> {
      return listOf(
         writeFile(outputDirectory.resolve(REPORT_TEXT_FILE), result.report.toText(expand = true) + "\n"),
         writeFile(outputDirectory.resolve(REPORT_JSON_FILE), result.report.toJson())
      )
   }

   internal fun writeFile(path: Path, content: String): Path {
      path.parent?.let { Files.createDirectories(it) }
      path.writeText(content)
      return path
   }
}
