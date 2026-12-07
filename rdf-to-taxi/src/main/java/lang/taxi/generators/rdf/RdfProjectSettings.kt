package lang.taxi.generators.rdf

import lang.taxi.utils.PathGlob
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile

/**
 * The import profile and lock file for the RDF files stored in a Taxi project.
 *
 * Both are found from the RDF directory: the directory at the start of the `@taxi/rdf` glob, before any wildcard
 * (see [PathGlob.fixedBaseDirectory]). For `rdf/**/*.ttl` that's `rdf/`. It stays the same as RDF files are added
 * or removed, so the lock file doesn't move.
 *
 * The profile is the `ontology-import.conf` file in the RDF directory, or in the nearest parent directory up to
 * the project root (the directory holding `taxi.conf`). When there's no profile, the default profile is used.
 *
 * The lock file keeps names stable between versions of the ontology. It's the one the profile names (by default
 * `ontology-import.lock.json`, beside the profile). With no profile, it's `ontology-import.lock.json` in the
 * RDF directory. `taxi build` writes it. Loading a project only reads it.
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
       * Finds the profile and lock file for the RDF files [rdfFiles] matches, whether or not it matches any.
       */
      fun find(rdfFiles: PathGlob): RdfProjectSettings {
         val projectRoot = rdfFiles.basePath
         val rdfDirectory = rdfFiles.fixedBaseDirectory
         val profileFile = findProfile(rdfDirectory)?.also { profileFile ->
            requireInProject(profileFile, projectRoot) { "The import profile $it" }
         }
         val profile = profileFile?.let { RdfImportProfile.load(it) } ?: RdfImportProfile()
         val lockFile = if (profileFile != null) profile.lockFilePath else rdfDirectory.resolve(NameLock.DEFAULT_FILE_NAME)
         // Checked before the lock file is read
         requireInProject(lockFile, projectRoot) { path ->
            "The lock file $path" + (profileFile?.let { ", named by lockFile in $it," } ?: "")
         }
         return RdfProjectSettings(profile, profileFile, NameLock.readIfPresent(lockFile), lockFile)
      }

      /**
       * The profile and lock file come with a package, which may have been written by anyone, so they must be in the
       * project's directory: an absolute path, `..` or a symbolic link can't make Taxi read or write a file elsewhere.
       */
      private fun requireInProject(path: Path, projectRoot: Path, describe: (Path) -> String) {
         val root = realPath(projectRoot)
         if (!realPath(path).startsWith(root)) {
            throw RdfImportException(
               "${describe(path)} is outside the project ($root). The profile and lock file must be in the project's directory."
            )
         }
      }

      /**
       * [path] with symbolic links followed, as far as it exists. The part that doesn't exist yet is added unchanged.
       */
      private fun realPath(path: Path): Path {
         val absolute = path.toAbsolutePath().normalize()
         var existing: Path? = absolute
         while (existing != null && !existing.exists()) {
            existing = existing.parent
         }
         if (existing == null) return absolute
         return existing.toRealPath().resolve(existing.relativize(absolute)).normalize()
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
