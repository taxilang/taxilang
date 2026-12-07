package lang.taxi.generators.rdf

import lang.taxi.utils.PathGlob
import java.nio.file.Path
import kotlin.io.path.exists

/**
 * The files a project names (its RDF files, the import profile and the lock file) must be in the project's directory.
 * They come with a package, which may have been written by anyone, so an absolute path, `..` or a symbolic link mustn't
 * make Taxi read or write a file elsewhere on the machine that loads the package.
 *
 * Every check here runs before the file it's about is read, wherever the project is loaded.
 */
internal object ProjectPaths {
   /**
    * Refuses an `additionalSources` [glob] under [key] whose files aren't all in the project: an absolute glob,
    * one with a `..` segment, or one whose directory (see [PathGlob.fixedBaseDirectory]) is outside the project,
    * including through a symbolic link.
    */
   fun requireGlobInProject(key: String, glob: PathGlob) {
      val segments = glob.glob.split('/', '\\')
      val absolute = glob.glob.startsWith("/") || glob.glob.startsWith("\\") || Regex("^[A-Za-z]:").containsMatchIn(glob.glob)
      val outside = absolute || ".." in segments || !isInProject(glob.fixedBaseDirectory, glob.basePath)
      if (outside) {
         throw RdfImportException(
            "The additionalSources entry \"$key\" = \"${glob.glob}\" in taxi.conf names files outside the project " +
               "(${realPath(glob.basePath)}). Files a project names must be in its directory."
         )
      }
   }

   /** Refuses [path], described by [describe], when it's outside the project at [projectRoot] */
   fun requireInProject(path: Path, projectRoot: Path, describe: (Path) -> String) {
      if (!isInProject(path, projectRoot)) {
         throw RdfImportException(
            "${describe(path)} is outside the project (${realPath(projectRoot)}). Files a project names must be in its directory."
         )
      }
   }

   private fun isInProject(path: Path, projectRoot: Path) = realPath(path).startsWith(realPath(projectRoot))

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
}
