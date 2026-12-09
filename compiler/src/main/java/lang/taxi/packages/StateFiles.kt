package lang.taxi.packages

import lang.taxi.CompilationMessage
import lang.taxi.messages.Severity
import lang.taxi.types.SourceNames
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.io.path.createParentDirectories
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Checking and writing the files transpilers keep in a project (see [TranspileResult.stateFiles]).
 */
internal object StateFiles {

   /**
    * True when [file] exists with its content. Line endings aren't compared, as git can check a file out with
    * different ones from those it was written with.
    */
   fun isCurrent(file: StateFile): Boolean =
      file.path.isRegularFile() && file.path.readText().replace("\r\n", "\n") == file.content.replace("\r\n", "\n")

   /** Writes each of [files] that isn't current. Returns the files written */
   fun writeChanged(files: List<StateFile>): List<Path> {
      return files.filterNot { isCurrent(it) }.map { file ->
         writeAtomically(file.path, file.content)
         file.path
      }
   }

   /**
    * An error, placed in the file, for each of [files] that's missing or isn't current. Each file is named by its
    * path in [project].
    */
   fun check(files: List<StateFile>, project: TaxiPackageProject): List<CompilationMessage> {
      return files.filterNot { isCurrent(it) }.map { file ->
         val name = project.nameInProject(file.path)
         val problem = if (file.path.exists()) {
            "$name doesn't hold what converting the project's files gives now."
         } else {
            "$name doesn't exist yet."
         }
         CompilationMessage(
            1, 0,
            "$problem It's kept in the project so its files convert the same way every time, and it's published " +
               "with them. Run taxi build to write it, then commit it, and tag that commit.",
            SourceNames.normalize(file.path.toUri()),
            Severity.ERROR
         )
      }
   }

   /**
    * Deletes the temporary files [writeAtomically] left next to [target] when the process writing it was stopped
    * part way. Only those last changed more than [olderThan] ago, as a newer one may be another process writing
    * [target] now.
    */
   fun removeLeftBehind(target: Path, olderThan: Duration) {
      val folder = target.parent
      if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) return
      val before = Instant.now() - olderThan
      Files.newDirectoryStream(folder, ".${target.fileName}.*.tmp").use { files ->
         files.filter { Files.getLastModifiedTime(it, LinkOption.NOFOLLOW_LINKS).toInstant() < before }
            .forEach { Files.deleteIfExists(it) }
      }
   }

   /**
    * Writes [content] to [target] in one step, so anything reading the file at the same time (an editor, or Orbital
    * loading the project) sees either the old content or the new, never part of it.
    */
   fun writeAtomically(target: Path, content: String) {
      target.createParentDirectories()
      // Not Files.createTempFile, which would make the file readable only by its owner
      val tempFile = target.resolveSibling(".${target.fileName}.${UUID.randomUUID()}.tmp")
      try {
         tempFile.writeText(content)
         try {
            Files.move(tempFile, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
         } catch (e: AtomicMoveNotSupportedException) {
            Files.move(tempFile, target, StandardCopyOption.REPLACE_EXISTING)
         }
      } finally {
         Files.deleteIfExists(tempFile)
      }
   }
}
