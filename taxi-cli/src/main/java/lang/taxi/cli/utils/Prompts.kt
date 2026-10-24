package lang.taxi.cli.utils

import org.jline.reader.EndOfFileException
import org.jline.reader.LineReader

/**
 * Reads a line from the terminal, returning null when stdin has been exhausted.
 *
 * JLine throws [EndOfFileException] when there is nothing left to read, which is the normal
 * case whenever stdin is not an interactive terminal - `taxi init < /dev/null`, a CI job, or a
 * script piping a handful of answers. Callers treat null as "no answer" and fall back to their
 * defaults instead of crashing with a stack trace.
 */
fun LineReader.readLineOrNull(prompt: String): String? {
   return try {
      readLine(prompt)
   } catch (e: EndOfFileException) {
      null
   }
}
