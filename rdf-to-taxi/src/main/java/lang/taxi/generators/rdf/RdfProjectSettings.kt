package lang.taxi.generators.rdf

import lang.taxi.packages.fileName
import lang.taxi.sources.SourceCode
import java.net.URI
import java.net.URISyntaxException

/**
 * The import profile and lock file for the RDF files stored in a Taxi project.
 *
 * They're found among the files given with the RDF files, by name. Nothing is read from disk.
 * When a project is loaded from disk, these are the settings files in the directories holding the RDF files and in
 * each directory above them, up to the project root (the directory holding `taxi.conf`).
 *
 * The profile is the `ontology-import.conf` file nearest to the RDF files: the one in the directory that holds
 * all of them, or else in the closest directory above it. When the files are all under `rdf/`, that's usually
 * `rdf/ontology-import.conf`. When there's no profile, the default profile is used.
 *
 * The RDF files to import are the project's own, so the files the profile lists as its sources aren't used.
 *
 * The lock file keeps names stable between imports. It's the one the profile names (by default
 * `ontology-import.lock.json`, beside the profile). Without a profile, it's `ontology-import.lock.json` beside the
 * RDF files. It's only ever read: `taxi import rdf` writes it.
 * Like the profile, a lock file is only found in the directories holding the RDF files and those above them up to
 * the project root, and only when its name ends `.lock.json` (see [isSettingsFile]). A lock file the profile names
 * anywhere else isn't found.
 *
 * Import the files with `RdfTaxiGenerator(settings.profile, previousLock = settings.lock)`.
 */
data class RdfProjectSettings(
   val profile: RdfImportProfile,
   /**
    * The profile file that was read. Null when there's no profile, and the default profile is used.
    */
   val profileFile: SourceCode?,
   /**
    * The names from the previous import. Null when there's no lock file.
    */
   val lock: NameLock?,
   /**
    * The lock file that was read. Null when there's no lock file.
    */
   val lockFile: SourceCode?
) {
   companion object {
      const val PROFILE_FILE_NAME = "ontology-import.conf"
      private const val LOCK_FILE_SUFFIX = ".lock.json"

      /**
       * Whether a file with this name may be a profile or a lock file.
       */
      fun isSettingsFile(fileName: String): Boolean = fileName == PROFILE_FILE_NAME || fileName.endsWith(LOCK_FILE_SUFFIX)

      /**
       * Finds the profile and lock file for [rdfFiles] among [settingsFiles].
       * Throws [RdfImportException], naming the file, when the profile or lock file can't be read.
       */
      fun find(rdfFiles: List<SourceCode>, settingsFiles: List<SourceCode>): RdfProjectSettings {
         if (rdfFiles.isEmpty()) {
            return RdfProjectSettings(RdfImportProfile(), null, null, null)
         }
         // The directory holding all the RDF files: the longest start, up to a `/`, that their directories share
         val sharedDirectory = rdfFiles.map { directoryOf(it).toString() }
            .reduce { a, b -> a.commonPrefixWith(b).let { it.substring(0, it.lastIndexOf('/') + 1) } }
         // The nearest profile is the one in the deepest directory holding the RDF files
         val profileFile = settingsFiles
            .filter { it.fileName == PROFILE_FILE_NAME && sharedDirectory.startsWith(directoryOf(it).toString()) }
            .maxByOrNull { directoryOf(it).toString().length }
         val profile = profileFile?.let { readProfile(it) } ?: RdfImportProfile()
         // Without a profile, the default profile's lock file is looked for beside the RDF files
         val lockLocation = try {
            (profileFile?.let { directoryOf(it) } ?: URI(sharedDirectory)).resolve(profile.lockFile)
         } catch (e: IllegalArgumentException) {
            // The profile names a lock file that can't be a file name, so it can't be among the files
            null
         }
         val lockFile = settingsFiles.firstOrNull { uriOf(it) == lockLocation }
         val lock = lockFile?.let { readLock(it) }
         return RdfProjectSettings(profile, profileFile, lock, lockFile)
      }

      private fun readProfile(file: SourceCode): RdfImportProfile {
         return try {
            RdfImportProfile.parse(file.content)
         } catch (e: RdfImportException) {
            throw RdfImportException(e.message.orEmpty(), file.sourceName)
         }
      }

      private fun readLock(file: SourceCode): NameLock {
         return try {
            NameLock.fromJson(file.content)
         } catch (e: Exception) {
            throw RdfImportException("Can't read the lock file ${file.fileName}: ${e.message}", file.sourceName)
         }
      }

      /**
       * The directory holding a file, ending in `/`, so a lock file's name can be resolved against it.
       * Empty when the file's name has no directory.
       */
      private fun directoryOf(file: SourceCode): URI = uriOf(file).resolve(".")

      /**
       * A file's name as a URI, so names that point at the same file compare equal (eg: `rdf/./a.ttl` and `rdf/a.ttl`).
       * A name that isn't a URI, such as one with spaces, is read as a path.
       */
      private fun uriOf(file: SourceCode): URI {
         val uri = try {
            URI(file.sourceName)
         } catch (e: URISyntaxException) {
            URI(null, null, file.sourceName, null)
         }
         return uri.normalize()
      }
   }
}
