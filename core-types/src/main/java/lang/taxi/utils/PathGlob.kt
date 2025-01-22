package lang.taxi.utils

import java.io.File
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path

data class PathGlob(val basePath: Path, val glob: String) {
   companion object {
      fun normalizeGlobPattern(glob: String): String {
         // For a pattern like ts/**/*.taxi, we want to match both:
         // - ts/*.taxi (direct files)
         // - ts/**/*.taxi (nested files)
         // This is the "normal" glob behaviour, but the JVM's PathMAtcher doesn't seem to
         // work this way - ts/**/*.taxi wouldn't match ts/foo.taxi
         return if (glob.contains("**")) {
            val pathSeperator = FileSystems.getDefault().separator
            val beforeDoubleStar = glob.substringBefore("**").removeSuffix(pathSeperator)
            val afterDoubleStar = glob.substringAfter("**").removePrefix(pathSeperator)

            // Create a version of the glob that removes the **, so that we search in the target
            // directory as well
            // eg ts/**/*.taxi becomes ts/*.taxi
            val normalized = listOf(beforeDoubleStar,afterDoubleStar)
               .filter { it.isNotEmpty() }
               .joinToString(pathSeperator)

            "{$glob,$normalized}"
         } else {
            glob
         }
      }
   }


   fun <T> mapEachDirectoryEntry(action: (Path) -> T): Map<Path, T> {
      val result = mutableMapOf<Path, T>()
      val normalizedGlob = normalizeGlobPattern(glob)
      if (normalizedGlob != glob) {
         println("Using normalized glob of: $normalizedGlob")
      }

      val pathMatcher = FileSystems.getDefault().getPathMatcher("glob:$normalizedGlob")

      Files.walk(basePath)
         .filter { path ->
            val relativePath = basePath.relativize(path)
            val matches = pathMatcher.matches(relativePath)
            matches
         }
         .forEach { path ->
            try {
               result[path] = action(path)
            } catch (e: Exception) {
               log().error("Failed to process path at $path: ${e.message}", e)
            }

         }
      return result
   }
}


fun File.glob(glob: String): PathGlob {
   return PathGlob(this.toPath(), glob)
}

fun Path.glob(glob: String): PathGlob = PathGlob(this, glob)
