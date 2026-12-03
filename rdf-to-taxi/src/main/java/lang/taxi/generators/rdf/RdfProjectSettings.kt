package lang.taxi.generators.rdf

import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile

/**
 * The import profile and lock file for the RDF files stored in a Taxi project.
 *
 * The profile is the `ontology-import.conf` file nearest to the RDF files. We look in the directory that holds
 * all of them, then in each parent directory up to the project root (the directory holding `taxi.conf`).
 * When the files are all under `rdf/`, that's usually `rdf/ontology-import.conf`.
 * When there's no profile, the default profile is used.
 *
 * The lock file keeps names stable between versions of the ontology. It's the one the profile names (by default
 * `ontology-import.lock.json`, beside the profile). With no profile, it's `ontology-import.lock.json` in the
 * directory that holds all the RDF files. `taxi build` writes it. Loading a project only reads it.
 *
 * Import the files with `RdfTaxiGenerator(settings.profile, previousLock = settings.lock)`.
 */
data class RdfProjectSettings(
   val profile: RdfImportProfile,
   /**
    * The profile file that was read. Null when there's no profile, and the default profile is used.
    */
   val profileFile: Path?,
   /**
    * The names from the previous import. Null when there's no lock file yet.
    */
   val lock: NameLock?,
   /**
    * Where the lock file is, or will be written.
    */
   val lockFile: Path
) {
   companion object {
      const val PROFILE_FILE_NAME = "ontology-import.conf"
      private const val TAXI_CONF_FILE_NAME = "taxi.conf"

      /**
       * Finds the profile and lock file for RDF files at these paths. There must be at least one.
       */
      fun find(rdfFiles: List<Path>): RdfProjectSettings {
         require(rdfFiles.isNotEmpty()) { "There are no RDF files to find the import profile for" }
         val sharedDirectory = rdfFiles
            .map { it.toAbsolutePath().normalize().parent }
            .reduce { a, b -> sharedParent(a, b) }
         val profileFile = findProfile(sharedDirectory)
         val profile = profileFile?.let { RdfImportProfile.load(it) } ?: RdfImportProfile()
         // Without a profile to name it, the lock file is looked for beside the RDF files
         val lockFile = if (profileFile != null) profile.lockFilePath else sharedDirectory.resolve(NameLock.DEFAULT_FILE_NAME)
         return RdfProjectSettings(profile, profileFile, NameLock.readIfPresent(lockFile), lockFile)
      }

      private fun sharedParent(a: Path, b: Path): Path {
         var candidate: Path? = a
         while (candidate != null && !b.startsWith(candidate)) {
            candidate = candidate.parent
         }
         return candidate ?: a.root
      }

      /**
       * Looks for the profile in [directory], then in each parent, stopping at the project root.
       */
      private fun findProfile(directory: Path): Path? {
         var candidate: Path? = directory
         while (candidate != null) {
            val profileFile = candidate.resolve(PROFILE_FILE_NAME)
            if (profileFile.isRegularFile()) {
               return profileFile
            }
            if (candidate.resolve(TAXI_CONF_FILE_NAME).exists()) {
               return null
            }
            candidate = candidate.parent
         }
         return null
      }
   }
}
