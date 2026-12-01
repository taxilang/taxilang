package lang.taxi.cli.smoke

import org.junit.jupiter.api.extension.ConditionEvaluationResult
import org.junit.jupiter.api.extension.ExecutionCondition
import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.jupiter.api.extension.ParameterContext
import org.junit.jupiter.api.extension.ParameterResolver
import org.junit.platform.commons.support.AnnotationSupport
import java.nio.file.Paths

/**
 * Gives each smoke test a [TaxiCli] with its own empty directories, and skips tests marked
 * [OnlyOn] another distribution. Installed by [SmokeTest].
 */
class TaxiCliExtension : ParameterResolver, ExecutionCondition {

   override fun evaluateExecutionCondition(context: ExtensionContext): ConditionEvaluationResult {
      val onlyOn = context.element
         .flatMap { AnnotationSupport.findAnnotation(it, OnlyOn::class.java) }
         .orElse(null)
         ?: return ConditionEvaluationResult.enabled("Runs on every distribution")
      val distribution = Distribution.underTest
      return if (onlyOn.distribution == distribution) {
         ConditionEvaluationResult.enabled("Runs on the ${distribution.displayName} distribution")
      } else {
         ConditionEvaluationResult.disabled("Only runs on the ${onlyOn.distribution.displayName} distribution: ${onlyOn.reason}")
      }
   }

   override fun supportsParameter(parameterContext: ParameterContext, extensionContext: ExtensionContext): Boolean {
      return parameterContext.parameter.type == TaxiCli::class.java
   }

   override fun resolveParameter(parameterContext: ParameterContext, extensionContext: ExtensionContext): Any {
      val distribution = Distribution.underTest
      // Kept after the test (and cleared before the next run), so a failure can be looked into
      val directory = Paths.get(System.getProperty(WORK_DIRECTORY_PROPERTY, "target/smoke-tests"))
         .resolve(distribution.displayName)
         .resolve(extensionContext.requiredTestClass.simpleName)
         .resolve(fileSafe(extensionContext.requiredTestMethod.name))
         .toAbsolutePath()
      return TaxiCli(distribution, directory)
   }

   private fun fileSafe(name: String) = name.replace(Regex("[^A-Za-z0-9.-]+"), "-").trim('-')

   companion object {
      const val WORK_DIRECTORY_PROPERTY = "taxi.cli.smoke.workDirectory"
   }
}
