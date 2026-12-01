package lang.taxi.cli.plugins

import org.springframework.boot.diagnostics.AbstractFailureAnalyzer
import org.springframework.boot.diagnostics.FailureAnalysis

/**
 * Reports [ExternalPluginsNotSupportedException] as a short message saying what to do,
 * rather than the stack trace Spring would otherwise print when the CLI fails to start.
 *
 * Registered in META-INF/spring.factories.
 */
class ExternalPluginsNotSupportedFailureAnalyzer : AbstractFailureAnalyzer<ExternalPluginsNotSupportedException>() {
   override fun analyze(rootFailure: Throwable, cause: ExternalPluginsNotSupportedException): FailureAnalysis {
      return FailureAnalysis(
         cause.message,
         "Run the Java (JVM) version of the taxi CLI to use these plugins, or remove them from taxi.conf.",
         cause
      )
   }
}
