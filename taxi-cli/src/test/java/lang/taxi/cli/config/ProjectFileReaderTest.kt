package lang.taxi.cli.config

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import lang.taxi.cli.CommandFailedException
import lang.taxi.cli.ExitCodes
import lang.taxi.packages.TaxiProjectLoader
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText

class ProjectFileReaderTest {
   @TempDir
   lateinit var folder: Path

   /**
    * Reads only the given file. The user's own ~/.taxi/taxi.conf is left out, as settings in it (eg., a name)
    * would change what these tests see
    */
   private fun read(taxiConf: Path) = ProjectFileReader.read(taxiConf, TaxiProjectLoader(taxiConf, searchPaths = emptyList()))

   @Test
   fun `a file that can't be parsed is reported with its line`() {
      val taxiConf = folder.resolve("taxi.conf")
      taxiConf.writeText("name: demo/hello\nversion: 0.1.0\nplugins: {\n  foo = \n")

      val error = shouldThrow<CommandFailedException> { read(taxiConf) }
      error.message shouldBe "Invalid project file $taxiConf (line 5): Expecting a value but got wrong token: end of file"
      error.exitCode shouldBe ExitCodes.COMMAND_FAILED
   }

   @Test
   fun `a missing setting is named`() {
      val taxiConf = folder.resolve("taxi.conf")
      taxiConf.writeText("version: 0.1.0\n")

      shouldThrow<CommandFailedException> { read(taxiConf) }
         .message shouldBe "Invalid project file $taxiConf: the 'name' setting is missing, and is required."
   }

   @Test
   fun `other problems are reported with the file`() {
      val taxiConf = folder.resolve("taxi.conf")
      taxiConf.writeText("name: demo/hello\nversion: [1, 2]\n")

      shouldThrow<CommandFailedException> { read(taxiConf) }
         .message!!.shouldStartWith("Invalid project file $taxiConf")
   }
}
