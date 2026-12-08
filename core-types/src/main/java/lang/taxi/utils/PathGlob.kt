package lang.taxi.utils

import java.io.File
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path

data class PathGlob(val basePath: Path, val glob: String) {
   /**
    * The directory every match is in, or below: [basePath] with the glob's leading path segments that have no
    * wildcard (`*`, `?`, `[` or `{`). It doesn't change as files are added or removed.
    *
    * For example, `rdf/**/*.ttl` gives `<basePath>/rdf`, and `*.ttl` gives [basePath].
    * A glob with no wildcard names one file, so it gives that file's directory: `ontology/fi.ttl` gives `<basePath>/ontology`.
    */
   val fixedBaseDirectory: Path
      get() {
         val segments = glob.split('/').filter { it.isNotEmpty() }
         val fixedSegments = segments.takeWhile { segment -> segment.none { it in WILDCARD_CHARACTERS } }
            // With no wildcard at all, the last segment is the file itself
            .let { if (it.size == segments.size) it.dropLast(1) else it }
         return fixedSegments.fold(basePath) { directory, segment -> directory.resolve(segment) }
            .toAbsolutePath()
            .normalize()
      }

   /**
    * Whether [relativePath], a path from [basePath], matches the glob.
    * In Java, `rdf/**/*.ttl` only matches files in a directory below `rdf/`, so not `rdf/a.ttl`.
    * Here it does: a path also matches when it matches the glob without its first `**` and the `/` after it.
    */
   fun matches(relativePath: Path): Boolean = matchers.any { it.matches(relativePath) }

   private val matchers by lazy {
      listOfNotNull(glob, glob.replaceFirst("**/", "").takeIf { it != glob })
         .map { FileSystems.getDefault().getPathMatcher("glob:$it") }
   }

   companion object {
      private const val WILDCARD_CHARACTERS = "*?[{"

      //  Expands a glob pattern containing `**` to also match files in the base directory.
      //
      //  Java's glob matcher treats `**` as "zero or more directories", but in practice
      //  `**/*.txt` only matches files in subdirectories, not in the current directory.
      // This function expands such patterns to also include direct matches.
      //
      // Examples:
      // - `**/*.txt` → `{*.txt,**/*.txt}` (matches both `file.txt` and `dir/file.txt`)
      // - `src/**/*.java` → `{src/*.java,src/**/*.java}` (matches both `src/A.java` and `src/pkg/B.java`)
      // - `**/*{.txt,.md}` → `{*.txt,**/*.txt,*.md,**/*.md}` (expands brace groups to avoid nesting)
      // - `wsdl/*.xsd` → `wsdl/*.xsd` (no `**`, returned unchanged)
      //
      // @param glob The glob pattern to expand
      // @return An expanded glob pattern that matches files in both the base directory and subdirectories
      fun expandGlobWithBaseDirectory(glob: String): String {
         // If the glob doesn't contain **, return it as-is
         if (!glob.contains("**")) {
            return glob
         }

         // Extract the base directory (everything before **)
         val baseDir = if (glob.startsWith("**")) {
            ""
         } else {
            glob.substringBefore("**").trimEnd('/')
         }

         // Extract the pattern after **
         val patternAfterDoubleStar = glob.substringAfter("**").removePrefix("/")

         // If the pattern contains braces, we need to expand manually
         if (patternAfterDoubleStar.contains('{')) {
            // Extract the brace content: "*{.txt,.md}" -> ".txt,.md"
            val braceContent = patternAfterDoubleStar.substringAfter('{').substringBefore('}')
            val prefix = patternAfterDoubleStar.substringBefore('{')
            val suffix = patternAfterDoubleStar.substringAfter('}')

            // Split the brace content and create individual patterns
            val options = braceContent.split(',')
            val expandedPatterns = options.flatMap { option ->
               val pattern = "$prefix$option$suffix"
               listOf(
                  if (baseDir.isEmpty()) pattern else "$baseDir/$pattern",  // base dir version
                  if (baseDir.isEmpty()) "**/$pattern" else "$baseDir/**/$pattern"  // recursive version
               )
            }

            return expandedPatterns.joinToString(",", prefix = "{", postfix = "}")
         }

         // No braces, simple expansion
         val baseFilesGlob = if (baseDir.isEmpty()) {
            patternAfterDoubleStar
         } else {
            "$baseDir/$patternAfterDoubleStar"
         }

         return "{$baseFilesGlob,$glob}"
      }
   }

      fun <T> mapEachDirectoryEntry(action: (Path) -> T): Map<Path, T> {
         val result = mutableMapOf<Path, T>()
         Files.walk(basePath)
            .filter { path ->
               val relativePath = basePath.relativize(path)
               // Skip 'node_modules' directory
               if (relativePath.toString().contains("node_modules")) {
                  return@filter false
               }
               matches(relativePath)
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
