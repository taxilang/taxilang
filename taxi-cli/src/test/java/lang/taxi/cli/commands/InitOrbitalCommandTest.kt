package lang.taxi.cli.commands

import com.beust.jcommander.JCommander
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.maps.shouldContainExactly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import lang.taxi.cli.CliOptions
import lang.taxi.cli.UsageException
import org.jline.reader.EndOfFileException
import org.jline.reader.LineReader
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions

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

   // The start script comes from the internet and starts Docker containers, so without a terminal to confirm
   // on it isn't run unless --yes was given. (This used to carry on without confirmation, to avoid an
   // EndOfFileException - ORB-1252.)
   @Test
   fun `without a terminal, refuses to run the start script, and says to pass --yes`() {
      val reader: LineReader = mock { }
      val command = InitOrbitalCommand(reader, CliOptions())

      shouldThrow<UsageException> { command.confirm(inTerminal = false) }
         .message!!.shouldContain("there's no terminal to confirm on")

      verifyNoInteractions(reader)
   }

   @Test
   fun `refuses to run the start script when stdin closes before it's confirmed`() {
      val reader: LineReader = mock {
         on { readLine(any<String>()) } doThrow EndOfFileException()
      }
      val command = InitOrbitalCommand(reader, CliOptions())

      shouldThrow<UsageException> { command.confirm(inTerminal = true) }
      verify(reader).readLine(any<String>())
   }

   @Test
   fun `in quiet mode, doesn't prompt, and refuses to run the start script`() {
      val reader: LineReader = mock { }
      val command = InitOrbitalCommand(reader, CliOptions().apply { quietMode = true })

      shouldThrow<UsageException> { command.confirm(inTerminal = true) }
         .message!!.shouldContain("--quiet")
      verifyNoInteractions(reader)
   }

   @Test
   fun `runs once confirmed in a terminal`() {
      val reader: LineReader = mock {
         on { readLine(any<String>()) } doReturn ""
      }
      InitOrbitalCommand(reader, CliOptions()).confirm(inTerminal = true) // must not throw
   }

   @Test
   fun `-y skips the confirmation prompt`() {
      parse("-y").skipConfirmation shouldBe true
      parse().skipConfirmation shouldBe false
   }

   private fun parse(vararg args: String): InitOrbitalCommand {
      val command = InitOrbitalCommand(mock { }, CliOptions())
      JCommander.newBuilder()
         .addCommand("orbital", command)
         .build()
         .parse("orbital", *args)
      return command
   }
}
