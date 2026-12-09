package lang.taxi.packages

import java.nio.file.Path
import kotlin.io.path.exists

/**
 * Why a self-contained load refuses something, said at the end of each of its errors.
 */
const val SELF_CONTAINED =
   "A published package must be self-contained: it can only use its own files and the packages it depends on."

/**
 * [path] with symbolic links and `..` followed as the file system follows them, as far as it exists. The part that
 * doesn't exist is added as it is, with its `..` removed.
 *
 * A `..` after a link goes up from where the link points, not back to the directory the link is in: if `lnk` points
 * to `/data/x`, `lnk/..` is `/data`.
 */
fun realPath(path: Path): Path {
   val absolute = path.toAbsolutePath()
   var existing: Path? = absolute
   while (existing != null && !existing.exists()) {
      existing = existing.parent
   }
   if (existing == null) return absolute.normalize()
   val real = existing.toRealPath()
   if (existing.nameCount == absolute.nameCount) return real
   return real.resolve(absolute.subpath(existing.nameCount, absolute.nameCount)).normalize()
}

/**
 * True when [file] is, through a symbolic link, outside the directory it's in.
 */
fun isLinkOutsideItsDirectory(file: Path): Boolean =
   !realPath(file).startsWith(realPath(file.toAbsolutePath().parent))

/**
 * The error when [name] is a symbolic link to something outside the package, and what to do about it. Where the link
 * goes isn't said, as it's somewhere on the machine loading the package.
 */
fun linkOutsideThePackage(name: String): String =
   "$name is outside the package, through a symbolic link. $SELF_CONTAINED Copy what it links to into the package, in place of the link."
