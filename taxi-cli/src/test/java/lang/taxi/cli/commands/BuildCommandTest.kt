package lang.taxi.cli.commands

import com.google.common.io.Resources
import lang.taxi.cli.plugins.internal.executeBuild
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.apache.commons.io.FileUtils
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText

class BuildCommandTest {

   @TempDir
   lateinit var folder: File

   @Test
   fun `can build a project referencing stdlib types`() {
      folder.deployProject("samples/references-std-lib")
      executeBuild(folder.toPath(), emptyList())
   }

   @Test
   fun `writes a file in one step, replacing what was there and leaving no temporary file`() {
      val target = folder.toPath().resolve("locks/names.lock.json")
      writeAtomically(target, "first")
      writeAtomically(target, "second")
      target.readText().shouldBe("second")
      target.parent.listDirectoryEntries().shouldContainExactly(listOf(target))
   }

}


fun File.deployProject(path: String) {
   val testProject = File(Resources.getResource(path).toURI())
   FileUtils.copyDirectory(testProject, this)
}
