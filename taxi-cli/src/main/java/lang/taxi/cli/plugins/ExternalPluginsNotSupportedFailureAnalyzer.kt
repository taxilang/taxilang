package lang.taxi.cli.plugins

import org.springframework.boot.diagnostics.AbstractFailureAnalyzer
import org.springframework.boot.diagnostics.FailureAnalysis
import org.springframework.core.Ordered

/**
 * Reports [ExternalPluginsNotSupportedException] as a short message saying what to do,
 * rather than the stack trace Spring would otherwise print when the CLI fails to start.
 *
 * Registered in META-INF/spring.factories.
 */
class ExternalPluginsNotSupportedFailureAnalyzer : AbstractFailureAnalyzer<ExternalPluginsNotSupportedException>(), Ordered {
   override fun analyze(rootFailure: Throwable, cause: ExternalPluginsNotSupportedException): FailureAnalysis {
      return FailureAnalysis(
         cause.message,
         "Run the Java (JVM) version of the taxi CLI to use these plugins, or remove them from taxi.conf.",
         cause
      )
   }

   // Before UnexpectedFailureAnalyzer, which reports any failure
   override fun getOrder(): Int = Ordered.HIGHEST_PRECEDENCE
}
