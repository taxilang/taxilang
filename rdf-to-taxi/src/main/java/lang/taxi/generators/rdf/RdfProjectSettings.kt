package lang.taxi.generators.rdf

import lang.taxi.packages.SourcesTypes
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.fileName
import lang.taxi.sources.SourceCode
import lang.taxi.utils.PathGlob
import java.net.URI
import java.net.URISyntaxException
import java.nio.file.Path

/**
 * The import profile and lock file for the RDF files stored in a Taxi project.
 *
 * They're found among the files given with the RDF files, by name. Nothing is read from disk.
 * When a project is loaded from disk, these are the settings files in the RDF directory, in the directories
 * holding the RDF files, and in each directory above them, up to the project root (the directory holding `taxi.conf`).
 *
 * Both are found from the RDF directory: the directory at the start of the `@taxi/rdf` glob, before any wildcard
 * (see [PathGlob.fixedBaseDirectory]). For `rdf/**/*.ttl` that's `rdf/`. It stays the same as RDF files are added
 * or removed, so the lock file doesn't move. When the files weren't read from disk, it's the directory that
 * holds all the RDF files.
 *
 * The profile is the `ontology-import.conf` file in the RDF directory, or in the nearest directory above it.
 * When there's no profile, the default profile is used.
 *
 * The lock file keeps names stable between versions of the ontology. It's the one the profile names (by default
 * `ontology-import.lock.json`, beside the profile). With no profile, it's `ontology-import.lock.json` in the
 * RDF directory. `taxi build` writes it. Loading a project only reads it.
 * A lock file is only found when its name ends `.lock.json` (see [isSettingsFile]), and it's in the RDF directory,
 * a directory holding RDF files, or one above them up to the project root. One the profile names anywhere else
 * isn't found.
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
    * The names from the previous build. Null when there's no lock file yet.
    */
   val lock: NameLock?,
   /**
    * The lock file that was read. Null when there's no lock file yet.
    */
   val lockFile: SourceCode?,
   /**
    * Where the lock file is, or will be written. Null when the project wasn't loaded from disk.
    */
   val lockPath: Path? = null
) {
   companion object {
      const val PROFILE_FILE_NAME = "ontology-import.conf"
      private const val LOCK_FILE_SUFFIX = ".lock.json"

      /**
       * Whether a file with this name may be a profile or a lock file.
       */
      fun isSettingsFile(fileName: String): Boolean = fileName == PROFILE_FILE_NAME || fileName.endsWith(LOCK_FILE_SUFFIX)

      /**
       * Finds the profile and lock file for [rdfFiles], which are [project]'s, among [settingsFiles].
       * Throws [RdfImportException], naming the file, when the profile or lock file can't be read.
       */
      fun find(project: TaxiPackageProject, rdfFiles: List<SourceCode>, settingsFiles: List<SourceCode>): RdfProjectSettings {
         val rdfDirectory = rdfDirectory(project, rdfFiles)
            ?: return RdfProjectSettings(RdfImportProfile(), null, null, null)
         // The nearest profile is the one in the deepest directory holding the RDF directory
         val profileFile = settingsFiles
            .filter { it.fileName == PROFILE_FILE_NAME && rdfDirectory.toString().startsWith(directoryOf(it).toString()) }
            .maxByOrNull { directoryOf(it).toString().length }
         val profile = profileFile?.let { readProfile(it) } ?: RdfImportProfile()
         val lockLocation = try {
            (profileFile?.let { directoryOf(it) } ?: rdfDirectory).resolve(profile.lockFile).normalize()
         } catch (e: IllegalArgumentException) {
            // The profile names a lock file that can't be a file name, so it can't be among the files
            null
         }
         val lockFile = settingsFiles.firstOrNull { uriOf(it) == lockLocation }
         val lock = lockFile?.let { readLock(it) }
         val lockPath = lockLocation?.takeIf { it.scheme == "file" }?.let { Path.of(it) }
         return RdfProjectSettings(profile, profileFile, lock, lockFile, lockPath)
      }

      /**
       * The RDF directory, ending in `/`. Null when it can't be known: the project wasn't loaded from disk,
       * and there are no RDF files.
       */
      private fun rdfDirectory(project: TaxiPackageProject, rdfFiles: List<SourceCode>): URI? {
         val projectRoot = project.packageRootPath
         val glob = project.additionalSources[SourcesTypes.RDF]
         // Files given as content, rather than read from disk, can't be matched to a directory on disk
         if (projectRoot != null && glob != null && rdfFiles.all { it.path != null }) {
            // Written as the directory of a file in it, so it reads the same as the directories of the files given
            return PathGlob(projectRoot, glob).fixedBaseDirectory.resolve(PROFILE_FILE_NAME).toUri().resolve(".")
         }
         if (rdfFiles.isEmpty()) {
            return null
         }
         // The directory holding all the RDF files: the longest start, up to a `/`, that their directories share
         return URI(rdfFiles.map { directoryOf(it).toString() }
            .reduce { a, b -> a.commonPrefixWith(b).let { it.substring(0, it.lastIndexOf('/') + 1) } })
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
       * Where a file is, as a URI, so names that point at the same file compare equal (eg: `rdf/./a.ttl` and
       * `rdf/a.ttl`): its path when it was read from disk, otherwise its name.
       * A name that isn't a URI, such as one with spaces, is read as a path.
       */
      private fun uriOf(file: SourceCode): URI {
         val path = file.path
         if (path != null) {
            return path.toAbsolutePath().normalize().toUri()
         }
         val uri = try {
            URI(file.sourceName)
         } catch (e: URISyntaxException) {
            URI(null, null, file.sourceName, null)
         }
         return uri.normalize()
      }
   }
}
