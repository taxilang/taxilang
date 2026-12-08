package lang.taxi.generators.rdf

import lang.taxi.packages.SourcesTypes
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.fileName
import lang.taxi.sources.SourceCode
import lang.taxi.utils.PathGlob
import java.net.URI
import java.net.URISyntaxException
import java.nio.file.Path
import kotlin.io.path.exists

/**
 * The import profile and lock file for the RDF files stored in a Taxi project.
 *
 * Both have fixed names, in the RDF directory: the directory at the start of the `@taxi/rdf` glob, before any
 * wildcard (see [PathGlob.fixedBaseDirectory]). For `rdf/**/*.ttl` that's `rdf/`. It stays the same as RDF files
 * are added or removed, so the lock file doesn't move. When the files weren't read from disk, it's the directory
 * that holds all the RDF files.
 *
 * - The profile is [PROFILE_FILE_NAME]. When there's none, the default profile is used.
 * - The lock file is [NameLock.FILE_NAME]. It keeps names stable between versions of the ontology.
 *   [RdfTranspiler] returns the content it should have, and whoever loads the project decides whether to write it.
 *
 * They're found among the files given with the RDF files. For a project on disk, both must be inside the project's
 * directory, following symbolic links, as they come with a package that anyone may have written.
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

      /**
       * The names of the profile and the lock file.
       */
      val FILE_NAMES = setOf(PROFILE_FILE_NAME, NameLock.FILE_NAME)

      /**
       * Whether a file with this name may be the profile or the lock file.
       */
      fun isSettingsFile(fileName: String): Boolean = fileName in FILE_NAMES

      /**
       * Finds the profile and lock file for [rdfFiles], which are [project]'s, among [settingsFiles].
       * Throws [RdfImportException], naming the file, when the profile or lock file can't be read, or is outside
       * the project.
       */
      fun find(project: TaxiPackageProject, rdfFiles: List<SourceCode>, settingsFiles: List<SourceCode>): RdfProjectSettings {
         val rdfDirectory = rdfDirectory(project, rdfFiles)
            ?: return RdfProjectSettings(RdfImportProfile(), null, null, null)
         fun inRdfDirectory(name: String) = settingsFiles.firstOrNull { uriOf(it) == rdfDirectory.resolve(name) }
         val lockLocation = rdfDirectory.resolve(NameLock.FILE_NAME)
         val lockPath = lockLocation.takeIf { it.scheme == "file" }?.let { Path.of(it) }
         val profileFile = inRdfDirectory(PROFILE_FILE_NAME)
         val lockFile = inRdfDirectory(NameLock.FILE_NAME)
         val projectRoot = project.packageRootPath
         if (projectRoot != null) {
            // Checked before either is read
            profileFile?.path?.let { requireInProject(it, projectRoot, profileFile.sourceName) { path -> "The import profile $path" } }
            lockPath?.let { requireInProject(it, projectRoot, lockFile?.sourceName ?: profileFile?.sourceName) { path -> "The lock file $path" } }
         }
         val profile = profileFile?.let { readProfile(it) } ?: RdfImportProfile()
         val lock = lockFile?.let { readLock(it) }
         return RdfProjectSettings(profile, profileFile, lock, lockFile, lockPath)
      }

      /**
       * [path] must be in the project's directory: `..` or a symbolic link can't make Taxi read or write a file
       * elsewhere. Throws [RdfImportException] on [fileName] when it isn't.
       */
      private fun requireInProject(path: Path, projectRoot: Path, fileName: String?, describe: (Path) -> String) {
         val root = realPath(projectRoot)
         if (!realPath(path).startsWith(root)) {
            throw RdfImportException(
               "${describe(path)} is outside the project ($root). The profile and lock file must be in the project's directory.",
               fileName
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
       * The RDF directory, ending in `/`. Null when it can't be known: the project wasn't loaded from disk,
       * and there are no RDF files.
       */
      private fun rdfDirectory(project: TaxiPackageProject, rdfFiles: List<SourceCode>): URI? {
         val projectRoot = project.packageRootPath
         val glob = project.additionalSources[SourcesTypes.RDF]
         // Files given as content, rather than read from disk, can't be matched to a directory on disk
         if (projectRoot != null && glob != null && rdfFiles.all { it.path != null }) {
            return directoryUri(PathGlob(projectRoot, glob).fixedBaseDirectory)
         }
         if (rdfFiles.isEmpty()) {
            return null
         }
         // The directory holding all the RDF files: the longest start, up to a `/`, that their directories share
         return URI(rdfFiles.map { uriOf(it).resolve(".").toString() }
            .reduce { a, b -> a.commonPrefixWith(b).let { it.substring(0, it.lastIndexOf('/') + 1) } })
      }

      /**
       * A directory on disk as a URI ending in `/`. Written as the directory of a file in it, so it reads the same
       * as the directories of the files given, whether or not the directory exists.
       */
      private fun directoryUri(directory: Path): URI =
         directory.toAbsolutePath().normalize().resolve(PROFILE_FILE_NAME).toUri().resolve(".")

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
