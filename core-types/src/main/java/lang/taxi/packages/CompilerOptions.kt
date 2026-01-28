package lang.taxi.packages

import lang.taxi.messages.Severity

/**
 * Configuration options for the Taxi compiler.
 *
 * These options control various aspects of compilation behavior,
 * including error severity levels and validation rules.
 */
data class CompilerOptions(
   /**
    * Specifies the severity level for duplicate type and service definitions.
    *
    * When multiple declarations of the same type or service (by fully qualified name)
    * are found, this setting determines how the compiler should respond:
    * - ERROR (default): Compilation fails with an error
    * - WARNING: Compilation continues with a warning message
    * - INFO: Compilation continues with an informational message
    *
    * Note: Service extensions are always allowed regardless of this setting.
    * This only affects duplicate declarations, not extensions.
    */
   val duplicateDefinitionSeverity: Severity = Severity.ERROR
) {
   companion object {
      /**
       * Default compiler options with standard settings.
       */
      val DEFAULT = CompilerOptions()

      /**
       * Returns the lowest (least severe) of two severity levels.
       * Severity ordering: INFO < WARNING < ERROR
       *
       * @param a First severity level
       * @param b Second severity level
       * @return The lowest severity between a and b
       */
      fun lowestSeverityWins(a: Severity, b: Severity): Severity {
         return if (a.ordinal < b.ordinal) a else b
      }
   }

   /**
    * Merges this CompilerOptions with another, taking the lowest severity for each option.
    *
    * When merging options from multiple sources (e.g., project config and imported packages),
    * this method ensures the most permissive (lowest severity) setting wins for each option.
    *
    * @param other The other CompilerOptions to merge with
    * @return A new CompilerOptions with the merged settings
    */
   fun merge(other: CompilerOptions): CompilerOptions {
      return CompilerOptions(
         duplicateDefinitionSeverity = lowestSeverityWins(
            this.duplicateDefinitionSeverity,
            other.duplicateDefinitionSeverity
         )
      )
   }
}
