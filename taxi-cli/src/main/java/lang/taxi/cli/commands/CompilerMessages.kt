package lang.taxi.cli.commands

import lang.taxi.CompilationError
import lang.taxi.messages.Severity
import java.net.URI
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Prints compiler messages the way most compilers do, which terminals, editors and tools recognise:
 *
 * ```
 * src/people.taxi:3:10: error: Nme is not a defined type
 * ```
 *
 * The path is relative to the project's directory (files from dependencies keep their full path),
 * and the line and column both start at 1.
 */
object CompilerMessages {

   fun format(message: CompilationError, projectRoot: Path): String {
      val file = message.sourceName?.takeIf { it.isNotBlank() }?.let { displayPath(it, projectRoot) }
      // The compiler counts columns from 0 (as ANTLR does). Editors count from 1
      val position = if (message.line > 0) ":${message.line}:${message.char + 1}" else ""
      val location = file?.let { "$it$position: " } ?: ""
      return "$location${message.severity.name.lowercase()}: ${message.detailMessage}"
   }

   /**
    * eg: "Build failed: 2 errors, 1 warning"
    */
   fun summary(messages: List<CompilationError>): String {
      val errors = messages.count { it.severity == Severity.ERROR }
      val warnings = messages.count { it.severity == Severity.WARNING }
      return listOfNotNull(
         errors.takeIf { it > 0 }?.let { counted(it, "error") },
         warnings.takeIf { it > 0 }?.let { counted(it, "warning") }
      ).joinToString(", ")
   }

   fun counted(count: Int, thing: String) = if (count == 1) "1 $thing" else "$count ${thing}s"

   /**
    * The file a message is about, as an absolute path. Null when it isn't about a file named by its absolute path
    * (eg., source code compiled from a string, or a name relative to a project).
    */
   fun sourceFile(message: CompilationError): Path? = message.sourceName?.takeIf { it.isNotBlank() }?.let { sourceFile(it) }

   fun sourceFile(sourceName: String): Path? {
      val path = try {
         if (sourceName.startsWith("file:")) Paths.get(URI(sourceName)) else Paths.get(sourceName)
      } catch (e: Exception) {
         return null
      }
      return if (path.isAbsolute) path.normalize() else null
   }

   private fun displayPath(sourceName: String, projectRoot: Path): String {
      // Not a file (eg., source code compiled from a string), or a name already relative to a project
      // (eg., taxihub names files within the package it compiled)
      val absolutePath = sourceFile(sourceName) ?: return sourceName
      val root = projectRoot.toAbsolutePath().normalize()
      return if (absolutePath.startsWith(root)) root.relativize(absolutePath).toString() else absolutePath.toString()
   }
}
