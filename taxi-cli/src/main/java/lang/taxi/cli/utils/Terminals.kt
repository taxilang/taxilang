package lang.taxi.cli.utils

import ch.qos.logback.classic.pattern.color.HighlightingCompositeConverter
import ch.qos.logback.classic.spi.ILoggingEvent
import java.io.Console

object Terminals {
   /**
    * True when taxi is being run from a terminal: stdin and stdout are both a terminal, rather than
    * a pipe, a file or nothing (as in a CI job, or when an agent or script runs taxi).
    */
   val isInteractive: Boolean by lazy { consoleIsTerminal() }

   /**
    * True when output should be coloured: it's going to a terminal, and the NO_COLOR environment
    * variable (https://no-color.org) isn't set.
    */
   val useColour: Boolean by lazy { System.getenv("NO_COLOR").isNullOrEmpty() && isInteractive }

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
 * Logback's `%highlight`, which colours messages by their level, but only when [Terminals.useColour].
 * Otherwise colour codes would end up in files and pipes. Registered in logback.xml.
 */
class TerminalHighlightingConverter : HighlightingCompositeConverter() {
   override fun transform(event: ILoggingEvent, `in`: String): String {
      return if (Terminals.useColour) super.transform(event, `in`) else `in`
   }
}
