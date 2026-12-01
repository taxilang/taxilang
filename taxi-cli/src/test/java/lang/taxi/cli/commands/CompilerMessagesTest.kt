package lang.taxi.cli.commands

import io.kotest.matchers.shouldBe
import lang.taxi.CompilationError
import lang.taxi.messages.Severity
import org.junit.jupiter.api.Test
import java.nio.file.Paths

class CompilerMessagesTest {
   private val projectRoot = Paths.get("/work/my project")

   @Test
   fun `prints the path relative to the project, the line and column from 1, and the severity`() {
      val error = CompilationError(3, 8, "Nme is not a defined type", "file:///work/my%20project/src/a.taxi")
      CompilerMessages.format(error, projectRoot) shouldBe "src/a.taxi:3:9: error: Nme is not a defined type"
   }

   @Test
   fun `files outside the project keep their full path`() {
      val warning = CompilationError(1, 0, "Deprecated", "/home/me/.taxi/repository/lib.taxi", Severity.WARNING)
      CompilerMessages.format(warning, projectRoot) shouldBe "/home/me/.taxi/repository/lib.taxi:1:1: warning: Deprecated"
   }

   @Test
   fun `a message without a position or file says what it can`() {
      CompilationError(0, 0, "Something broke", "file:///work/my%20project/src/a.taxi").let {
         CompilerMessages.format(it, projectRoot) shouldBe "src/a.taxi: error: Something broke"
      }
      CompilationError(0, 0, "Something broke", null).let {
         CompilerMessages.format(it, projectRoot) shouldBe "error: Something broke"
      }
   }

   @Test
   fun `summarises errors and warnings`() {
      val messages = listOf(
         CompilationError(1, 0, "a"),
         CompilationError(2, 0, "b"),
         CompilationError(3, 0, "c", severity = Severity.WARNING),
      )
      CompilerMessages.summary(messages) shouldBe "2 errors, 1 warning"
      CompilerMessages.summary(messages.drop(2)) shouldBe "1 warning"
   }
}
