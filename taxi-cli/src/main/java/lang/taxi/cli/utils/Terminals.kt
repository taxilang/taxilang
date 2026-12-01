package lang.taxi.cli.utils

import ch.qos.logback.classic.pattern.color.HighlightingCompositeConverter
import ch.qos.logback.classic.spi.ILoggingEvent
import org.jline.terminal.spi.SystemStream
import org.jline.terminal.spi.TerminalProvider
import java.io.Console

object Terminals {
   /**
    * True when taxi is being run from a terminal: stdin and stdout are both a terminal, rather than
    * a pipe, a file or nothing (as in a CI job, or when an agent or script runs taxi).
    */
   val isInteractive: Boolean by lazy { consoleIsTerminal() }

   /**
    * True when what's printed to stdout should be coloured: stdout is a terminal, and the NO_COLOR
    * environment variable (https://no-color.org) isn't set.
    */
   val colourOnStdout: Boolean by lazy { colourAllowed() && isTerminal(SystemStream.Output) }

   /**
    * True when what's printed to stderr should be coloured: stderr is a terminal, and NO_COLOR isn't set.
    * Checked separately from stdout, as one can go to a file while the other is still a terminal
    * (eg., `taxi build 2> errors.txt`).
    */
   val colourOnStderr: Boolean by lazy { colourAllowed() && isTerminal(SystemStream.Error) }

   private fun colourAllowed() = System.getenv("NO_COLOR").isNullOrEmpty()

   /**
    * Java can only say whether stdin and stdout together are a terminal, so jline is asked instead: it
    * calls isatty for the one stream. It uses the Java foreign function API where it's available (Java 22
    * and later), and its own native library otherwise (Java 21, and the native taxi binary). jline has
    * already loaded these to set up the terminal that prompts are read from.
    *
    * When neither works, the answer is false, so output is left uncoloured rather than risk writing
    * colour codes into a file. jline's other ways of checking (eg., running `test -t`) are slow, so aren't used.
    */
   private fun isTerminal(stream: SystemStream): Boolean {
      return nativeTerminalProvider?.let { provider ->
         try {
            provider.isSystemStream(stream)
         } catch (e: Throwable) {
            false
         }
      } ?: false
   }

   private val nativeTerminalProvider: TerminalProvider? by lazy {
      listOf("ffm", "jni").firstNotNullOfOrNull { name ->
         try {
            TerminalProvider.load(name).also { provider ->
               // Loading succeeds even when the provider can't run here (eg., FFM before Java 22).
               // Using it is what fails
               provider.isSystemStream(SystemStream.Output)
            }
         } catch (e: Throwable) {
            null
         }
      }
   }

   private fun consoleIsTerminal(): Boolean {
      val console = System.console() ?: return false
      // From Java 22 there's always a console, and Console.isTerminal() says whether it's a terminal.
      // Before then, there was only a console when stdin and stdout were a terminal.
      // Called reflectively, as taxi is also built (and run) with Java 21.
      return try {
         Console::class.java.getMethod("isTerminal").invoke(console) as Boolean
      } catch (e: NoSuchMethodException) {
         true
      }
   }
}

/**
 * Logback's `%highlight`, which colours messages by their level, but only when [shouldColour].
 * Otherwise colour codes would end up in files and pipes.
 */
abstract class TerminalHighlightingConverter : HighlightingCompositeConverter() {
   protected abstract val shouldColour: Boolean

   override fun transform(event: ILoggingEvent, `in`: String): String {
      return if (shouldColour) super.transform(event, `in`) else `in`
   }
}

/** `%highlightStdout` in logback.xml: highlighting for messages written to stdout */
class StdoutHighlightingConverter : TerminalHighlightingConverter() {
   override val shouldColour: Boolean get() = Terminals.colourOnStdout
}

/** `%highlightStderr` in logback.xml: highlighting for messages written to stderr */
class StderrHighlightingConverter : TerminalHighlightingConverter() {
   override val shouldColour: Boolean get() = Terminals.colourOnStderr
}
