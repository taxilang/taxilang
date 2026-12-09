package lang.taxi.generators.rdf

import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.fileName
import lang.taxi.packages.isSettingsFile
import lang.taxi.packages.isStateFile
import lang.taxi.sources.SourceCode

/**
 * The RDF files stored in a Taxi project, converted to Taxi.
 *
 * A project names its RDF files in `taxi.conf`: the `@taxi/rdf` entry of `additionalSources` is a glob,
 * relative to the directory holding `taxi.conf`. Each file's RDF syntax comes from the extension of its name
 * (see [RdfSource.formatOf]).
 * All the files are converted in one run, because ontologies refer to each other across files.
 * The import profile and lock file are found among the files given, as [RdfProjectSettings] describes.
 * The files must be UTF-8: an RDF/XML file whose XML declaration names another encoding is an error.
 */
data class RdfProjectImport(
   /**
    * The RDF files that were read, in the order given. Empty when there are none, but a lock file records names
    * from an earlier build: every name it records is then reported as removed in [RdfImportResult.changes].
    */
   val files: List<SourceCode>,
   val settings: RdfProjectSettings,
   val result: RdfImportResult
) {
   companion object {
      /**
       * Converts the RDF files among [files], which also holds the profile and lock file if there are any
       * (see [RdfTranspiler.settingsFileNames] and [RdfTranspiler.stateFileNames]). Works only from the content given: nothing is read from disk.
       *
       * Null when there's nothing to convert or check: there are no RDF files among [files], and no lock file.
       *
       * Throws [RdfImportException], naming the file, when a file can't be read. When the problem isn't in one
       * file (eg: the profile doesn't match the ontology), it names the profile, or the first RDF file when there's
       * no profile.
       */
      fun of(project: TaxiPackageProject, files: List<SourceCode>): RdfProjectImport? {
         val transpiler = RdfTranspiler()
         val (settingsFiles, rdfFiles) = files.partition { transpiler.isSettingsFile(it.fileName) || transpiler.isStateFile(it.fileName) }
         val settings = RdfProjectSettings.find(project, rdfFiles, settingsFiles)
         if (rdfFiles.isEmpty() && settings.lock == null) {
            return null
         }
         val sources = rdfFiles.map { file ->
            val format = try {
               RdfSource.formatOf(file.sourceName)
            } catch (e: IllegalStateException) {
               throw RdfImportException(e.message.orEmpty(), file.sourceName)
            }
            val encoding = xmlEncoding.find(file.content)?.groupValues?.get(1)
            if (encoding != null && !encoding.equals("UTF-8", ignoreCase = true)) {
               throw RdfImportException(
                  "${file.fileName} says it's encoded as $encoding, but files in a Taxi project must be UTF-8. " +
                     "Save it as UTF-8, and change the encoding in its first line.",
                  file.sourceName
               )
            }
            // The file's own address resolves relative IRIs in it
            RdfSource(file.sourceName, file.content, format, file.path?.toUri()?.toString() ?: file.sourceName)
         }
         val result = try {
            RdfTaxiGenerator(settings.profile, previousLock = settings.lock).generate(sources)
         } catch (e: RdfImportException) {
            if (e.fileName != null) throw e
            throw RdfImportException(e.message.orEmpty(), (settings.profileFile ?: rdfFiles.firstOrNull())?.sourceName)
         }
         return RdfProjectImport(rdfFiles, settings, result)
      }

      /**
       * The encoding an XML declaration names, such as `<?xml version="1.0" encoding="ISO-8859-1"?>`.
       */
      private val xmlEncoding = Regex("""^\s*<\?xml[^>]*\sencoding\s*=\s*["']([^"']+)["']""")
   }
}
