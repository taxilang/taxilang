package lang.taxi.packages

import lang.taxi.messages.Severity
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class CompilerOptionsTest {

   @Test
   fun `lowestSeverityWins returns INFO when one is INFO`() {
      assertEquals(Severity.INFO, CompilerOptions.lowestSeverityWins(Severity.INFO, Severity.WARNING))
      assertEquals(Severity.INFO, CompilerOptions.lowestSeverityWins(Severity.WARNING, Severity.INFO))
      assertEquals(Severity.INFO, CompilerOptions.lowestSeverityWins(Severity.INFO, Severity.ERROR))
      assertEquals(Severity.INFO, CompilerOptions.lowestSeverityWins(Severity.ERROR, Severity.INFO))
   }

   @Test
   fun `lowestSeverityWins returns WARNING when comparing WARNING and ERROR`() {
      assertEquals(Severity.WARNING, CompilerOptions.lowestSeverityWins(Severity.WARNING, Severity.ERROR))
      assertEquals(Severity.WARNING, CompilerOptions.lowestSeverityWins(Severity.ERROR, Severity.WARNING))
   }

   @Test
   fun `lowestSeverityWins returns same severity when both are equal`() {
      assertEquals(Severity.INFO, CompilerOptions.lowestSeverityWins(Severity.INFO, Severity.INFO))
      assertEquals(Severity.WARNING, CompilerOptions.lowestSeverityWins(Severity.WARNING, Severity.WARNING))
      assertEquals(Severity.ERROR, CompilerOptions.lowestSeverityWins(Severity.ERROR, Severity.ERROR))
   }

   @Test
   fun `merge takes lowest severity for duplicateDefinitionSeverity`() {
      val optionsWithError = CompilerOptions(duplicateDefinitionSeverity = Severity.ERROR)
      val optionsWithWarning = CompilerOptions(duplicateDefinitionSeverity = Severity.WARNING)
      val optionsWithInfo = CompilerOptions(duplicateDefinitionSeverity = Severity.INFO)

      val merged1 = optionsWithError.merge(optionsWithWarning)
      assertEquals(Severity.WARNING, merged1.duplicateDefinitionSeverity)

      val merged2 = optionsWithWarning.merge(optionsWithError)
      assertEquals(Severity.WARNING, merged2.duplicateDefinitionSeverity)

      val merged3 = optionsWithError.merge(optionsWithInfo)
      assertEquals(Severity.INFO, merged3.duplicateDefinitionSeverity)

      val merged4 = optionsWithWarning.merge(optionsWithInfo)
      assertEquals(Severity.INFO, merged4.duplicateDefinitionSeverity)
   }

   @Test
   fun `merge with same options returns equivalent options`() {
      val options = CompilerOptions(duplicateDefinitionSeverity = Severity.WARNING)
      val merged = options.merge(options)
      assertEquals(Severity.WARNING, merged.duplicateDefinitionSeverity)
   }

   @Test
   fun `merge with default options works correctly`() {
      val defaultOptions = CompilerOptions.DEFAULT
      val customOptions = CompilerOptions(duplicateDefinitionSeverity = Severity.WARNING)

      val merged = defaultOptions.merge(customOptions)
      assertEquals(Severity.WARNING, merged.duplicateDefinitionSeverity)
   }
}
