package lang.taxi.cli.commands

import com.orbitalhq.taxihub.contract.JobStep
import lang.taxi.cli.utils.log

/**
 * Prints the steps of taxihub's job as it runs them.
 *
 * On a terminal ([inPlace]), the step that's running is shown on the last line, and replaced by the
 * result when it finishes. Otherwise (eg., in a CI log) each finished step is one plain line.
 * [quiet] prints no steps.
 */
class PublishProgressPrinter(private val inPlace: Boolean, private val quiet: Boolean) {
   /** True while the last line on the terminal is a running step, which the next line replaces */
   private var lineOpen = false

   fun show(step: JobStep) {
      if (quiet) return
      if (step.state == JobStep.RUNNING) {
         if (inPlace) {
            write("$CLEAR_LINE… ${step.name}")
            lineOpen = true
         }
         return
      }
      val line = when (step.state) {
         JobStep.SUCCEEDED -> "✓ ${step.name}"
         JobStep.FAILED -> "✗ ${step.name}" + (step.message?.let { ": $it" } ?: "")
         JobStep.SKIPPED -> "- ${step.name} (skipped)"
         else -> "  ${step.name}"
      }
      if (inPlace) {
         write("$CLEAR_LINE$line\n")
         lineOpen = false
      } else {
         log().info(line)
      }
   }

   /** Clears a running step left on the terminal. Call when publishing has finished */
   fun finish() {
      if (lineOpen) {
         write(CLEAR_LINE)
         lineOpen = false
      }
   }

   private fun write(text: String) {
      System.out.write(text.toByteArray(Charsets.UTF_8))
      System.out.flush()
   }

   private companion object {
      /** Moves to the start of the line and clears it */
      const val CLEAR_LINE = "\r\u001B[2K"
   }
}
