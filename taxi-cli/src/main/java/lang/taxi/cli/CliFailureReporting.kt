package lang.taxi.cli

import org.slf4j.LoggerFactory
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer
import org.springframework.boot.diagnostics.FailureAnalysis
import org.springframework.boot.diagnostics.FailureAnalysisReporter
import org.springframework.boot.diagnostics.FailureAnalyzer
import org.springframework.core.Ordered
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.UndeclaredThrowableException

/**
 * Reports a [CliException] (wherever it is in the chain of causes) as its message and hint.
 *
 * Spring Boot runs the failure analyzers (registered in META-INF/spring.factories) when the CLI fails,
 * whether while starting (eg., reading taxi.conf) or while running a command, and prints the result
 * with [CliFailureReporter].
 */
class CliFailureAnalyzer : AbstractFailureAnalyzer<CliException>(), Ordered {
   override fun analyze(rootFailure: Throwable, cause: CliException): FailureAnalysis {
      return FailureAnalysis(cause.message, cause.hint, rootFailure)
   }

   override fun getOrder(): Int = Ordered.HIGHEST_PRECEDENCE
}

/**
 * Reports any other failure as the message of the exception that best explains it, skipping the
 * exceptions Spring wraps it in. Runs after every other analyzer, so that more specific ones win.
 */
class UnexpectedFailureAnalyzer : FailureAnalyzer, Ordered {
   override fun analyze(failure: Throwable): FailureAnalysis {
      val cause = mostRelevantCause(failure)
      val message = cause.message?.takeIf { it.isNotBlank() } ?: "taxi failed with a ${cause::class.java.name}."
      return FailureAnalysis(message, "Run the command again with --debug to see the full error.", failure)
   }

   override fun getOrder(): Int = Ordered.LOWEST_PRECEDENCE

   companion object {
      /**
       * The first exception in the chain of causes that isn't one Spring (or reflection) wrapped the real
       * failure in, or the root cause if they all are.
       */
      fun mostRelevantCause(failure: Throwable): Throwable {
         return generateSequence(failure) { it.cause.takeIf { cause -> cause !== it } }
            .firstOrNull { !isWrapper(it) }
            ?: generateSequence(failure) { it.cause.takeIf { cause -> cause !== it } }.last()
      }

      private fun isWrapper(exception: Throwable): Boolean {
         return exception.cause != null && (
            exception::class.java.name.startsWith("org.springframework.") ||
               exception is InvocationTargetException ||
               exception is UndeclaredThrowableException ||
               // How Spring Boot wraps an exception thrown by a CommandLineRunner
               (exception is IllegalStateException && exception.message.orEmpty().startsWith("Failed to execute "))
            )
      }
   }
}

/**
 * Prints the result of a [FailureAnalysis] as plain lines on stderr: what went wrong, and what to do about it.
 * Replaces Spring Boot's own report, which surrounds them with "APPLICATION FAILED TO START".
 */
class CliFailureReporter : FailureAnalysisReporter {
   override fun report(analysis: FailureAnalysis) {
      CliErrorOutput.print(analysis.description, analysis.action, analysis.cause)
   }
}

/**
 * Prints errors for the user. The stack trace is only printed with --debug, but is always written to the
 * log file (.taxi/debug.log).
 */
object CliErrorOutput {
   private val console = LoggerFactory.getLogger("lang.taxi.cli.Errors")

   /** Writes only to the log file. See logback.xml */
   private val stackTraces = LoggerFactory.getLogger("lang.taxi.cli.StackTraces")

   fun print(message: String, hint: String?, cause: Throwable?) {
      if (console.isDebugEnabled && cause != null) {
         console.error(message, cause)
      } else {
         console.error(message)
         cause?.let { stackTraces.error(message, it) }
      }
      hint?.let { console.error(it) }
   }

   fun print(exception: CliException) = print(exception.message.orEmpty(), exception.hint, exception)
}
