package lang.taxi.cli.commands

import com.beust.jcommander.JCommander
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.maps.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.jline.reader.EndOfFileException
import org.jline.reader.LineReader
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify

class InitOrbitalCommandTest {

   // ORB-1252: taxi orbital and `curl start.sh | bash` must launch the same build, so ORBITAL_VERSION
   // is only set when the user asked for a version explicitly.
   @Test
   fun `does not override ORBITAL_VERSION unless a version was passed`() {
      parse().startScriptEnvironment().shouldBeEmpty()
   }

   @Test
   fun `passes ORBITAL_VERSION when a version is given`() {
      parse("--version", "0.36.0").startScriptEnvironment()
         .shouldContainExactly(mapOf("ORBITAL_VERSION" to "0.36.0"))
      parse("-v", "latest").startScriptEnvironment()
         .shouldContainExactly(mapOf("ORBITAL_VERSION" to "latest"))
   }

   // ORB-1252: without a TTY the enter-to-continue prompt used to die with an EndOfFileException.
   @Test
   fun `confirmation prompt is skipped when stdin is not interactive`() {
      val reader: LineReader = mock {
         on { readLine(any<String>()) } doThrow EndOfFileException()
      }
      val command = InitOrbitalCommand(reader)

      command.confirm() // must not throw

      verify(reader).readLine(any<String>())
   }

   @Test
   fun `-y skips the confirmation prompt`() {
      parse("-y").skipConfirmation shouldBe true
      parse().skipConfirmation shouldBe false
   }

   private fun parse(vararg args: String): InitOrbitalCommand {
      val command = InitOrbitalCommand(mock { })
      JCommander.newBuilder()
         .addCommand("orbital", command)
         .build()
         .parse("orbital", *args)
      return command
   }
}
