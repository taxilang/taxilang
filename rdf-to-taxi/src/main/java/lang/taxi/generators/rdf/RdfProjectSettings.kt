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
 * The RDF files to import are the project's own, so the files the profile lists as its sources aren't used.
 *
 * The lock file keeps names stable between imports. It's the one the profile names (by default
 * `ontology-import.lock.json`, beside the profile). It's only ever read: `taxi import rdf` writes it.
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
    * The names from the previous import. Null when there's no lock file.
    */
   val lock: NameLock?,
   /**
    * The lock file that was read. Null when there's no lock file.
    */
   val lockFile: Path?
) {
   companion object {
      const val PROFILE_FILE_NAME = "ontology-import.conf"
      private const val TAXI_CONF_FILE_NAME = "taxi.conf"

      /**
       * Finds the profile and lock file for RDF files at these paths.
       * With no paths (eg: the files were only given as content), the default profile is used, with no lock file.
       */
      fun find(rdfFiles: List<Path>): RdfProjectSettings {
         if (rdfFiles.isEmpty()) {
            return RdfProjectSettings(RdfImportProfile(), null, null, null)
         }
         val sharedDirectory = rdfFiles
            .map { it.toAbsolutePath().normalize().parent }
            .reduce { a, b -> sharedParent(a, b) }
         val profileFile = findProfile(sharedDirectory)
         val profile = profileFile?.let { RdfImportProfile.load(it) } ?: RdfImportProfile()
         // Without a profile to name it, the lock file is looked for beside the RDF files
         val lockFile = if (profileFile != null) profile.lockFilePath else sharedDirectory.resolve(NameLock.DEFAULT_FILE_NAME)
         val lock = NameLock.readIfPresent(lockFile)
         return RdfProjectSettings(profile, profileFile, lock, lockFile.takeIf { lock != null })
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
