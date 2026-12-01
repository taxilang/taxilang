package lang.taxi.cli

import org.springframework.boot.ExitCodeGenerator

/**
 * The exit codes of the taxi CLI.
 */
object ExitCodes {
   const val SUCCESS = 0

   /** The command ran, but failed (including a build with compilation errors) */
   const val COMMAND_FAILED = 1

   /** The command line was wrong: an unknown command or option, or a missing or invalid argument */
   const val USAGE_ERROR = 2
}

/**
 * A failure to report to the user as a plain message (and an optional [hint] saying what to do next),
 * without a stack trace. The process exits with [exitCode].
 *
 * Spring Boot reads the exit code (through [ExitCodeGenerator]) when one of these ends the run,
 * and [CliFailureAnalyzer] turns it into the message printed.
 */
abstract class CliException(
   message: String,
   val hint: String?,
   private val exitCode: Int,
   cause: Throwable?
) : RuntimeException(message, cause), ExitCodeGenerator {
   override fun getExitCode(): Int = exitCode
}

/**
 * The command line was wrong. Exits with [ExitCodes.USAGE_ERROR].
 * [command] is the command being run, if known, and is used to point at its help.
 */
class UsageException(message: String, val command: String? = null, hint: String? = helpHint(command), cause: Throwable? = null) :
   CliException(message, hint, ExitCodes.USAGE_ERROR, cause) {
   companion object {
      fun helpHint(command: String?): String {
         return if (command == null) {
            "Run 'taxi --help' to see the commands."
         } else {
            "Run 'taxi $command --help' for usage."
         }
      }
   }
}

/**
 * The command ran and failed. Exits with [ExitCodes.COMMAND_FAILED], unless another [exitCode] is given
 * (eg., to pass on the exit code of a script the command ran).
 */
open class CommandFailedException(
   message: String,
   hint: String? = null,
   cause: Throwable? = null,
   exitCode: Int = ExitCodes.COMMAND_FAILED
) : CliException(message, hint, exitCode, cause)
