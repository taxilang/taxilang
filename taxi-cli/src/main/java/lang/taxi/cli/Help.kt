package lang.taxi.cli

import com.beust.jcommander.JCommander
import com.beust.jcommander.Parameter
import com.beust.jcommander.ParameterDescription
import com.beust.jcommander.Parameters
import lang.taxi.cli.commands.ShellCommand

const val HELP_COMMAND = "help"
const val VERSION_COMMAND = "version"

/**
 * `taxi help [command]`. Run by [ShellRunner] itself, as it needs the list of commands.
 */
@Parameters(commandDescription = "Shows help for taxi, or for one command")
class HelpCommand {
   @Parameter(description = "The command to show help for")
   var command: MutableList<String> = mutableListOf()
}

/**
 * `taxi version`, the same as `taxi --version`.
 */
@Parameters(commandDescription = "Prints the version of taxi")
class VersionCommand

/**
 * Writes the help for taxi and for each command, from the options and descriptions declared with JCommander.
 *
 * Options and commands are sorted, so the help reads the same however the commands were registered.
 */
class HelpPrinter(
   private val commander: JCommander,
   private val cliOptions: CliOptions,
   private val shellCommands: Map<String, ShellCommand<*>>
) {
   fun topLevelHelp(): String {
      val commands = commander.commands.keys.sorted().map { name -> name to commander.getUsageFormatter().getCommandDescription(name).orEmpty() }
      return buildString {
         appendLine("Usage: taxi [options] <command> [command options]")
         appendLine()
         appendLine("Options:")
         append(optionTable(commander.parameters))
         appendLine()
         appendLine("Commands:")
         append(table(commands))
         appendLine()
         appendLine("Run 'taxi <command> --help' to see a command's options.")
      }
   }

   fun commandHelp(name: String): String {
      val commandCommander = commander.commands[name] ?: error("No command called $name")
      val ownOptions = commandCommander.parameters.filter { it.`object` !== cliOptions && it.parameter.names().isNotEmpty() }
      val argument = commandCommander.mainParameterValue?.let { " <${it.parameterized.name}>" } ?: ""
      val optionsPlaceholder = if (ownOptions.isEmpty()) "" else " [options]"
      val examples = shellCommands[name]?.examples.orEmpty()
      return buildString {
         appendLine("Usage: taxi $name$optionsPlaceholder$argument")
         appendLine()
         appendLine(commander.getUsageFormatter().getCommandDescription(name).orEmpty())
         commandCommander.mainParameterValue?.let { mainParameter ->
            appendLine()
            appendLine("Arguments:")
            append(table(listOf("<${mainParameter.parameterized.name}>" to mainParameter.description)))
         }
         if (ownOptions.isNotEmpty()) {
            appendLine()
            appendLine("Options:")
            append(optionTable(ownOptions))
         }
         if (examples.isNotEmpty()) {
            appendLine()
            appendLine(if (examples.size == 1) "Example:" else "Examples:")
            examples.forEach { appendLine("  $it") }
         }
         appendLine()
         appendLine("The options for taxi as a whole (such as --project and --debug) can also be used. See 'taxi --help'.")
      }
   }

   private fun optionTable(options: List<ParameterDescription>): String {
      val sorted = options
         .filter { !it.parameter.hidden() && it.parameter.names().isNotEmpty() }
         .sortedWith(
            compareBy<ParameterDescription> { if (it.parameter.order() >= 0) it.parameter.order() else Int.MAX_VALUE }
               .thenBy { !it.parameter.required() }
               .thenBy { it.longestName }
         )
      return table(sorted.map { optionLabel(it) to optionDescription(it) })
   }

   private fun optionLabel(option: ParameterDescription): String {
      val names = option.parameter.names().sortedBy { it.length }
      // Line up long names, whether or not there's a short one: "-p, --project" and "    --version"
      val shortName = names.firstOrNull { !it.startsWith("--") }
      val longNames = names.filter { it != shortName }
      val label = listOfNotNull(shortName?.let { "$it," } ?: "   ", longNames.joinToString(", ").ifEmpty { null }).joinToString(" ")
      return label + valuePlaceholder(option)
   }

   private fun valuePlaceholder(option: ParameterDescription): String {
      val type = option.parameterized.type
      val isBoolean = type == Boolean::class.java || type == java.lang.Boolean::class.java
      return when {
         isBoolean && option.parameter.arity() == 1 -> " <true|false>"
         isBoolean -> ""
         else -> " <value>"
      }
   }

   private fun optionDescription(option: ParameterDescription): String {
      val required = if (option.parameter.required()) "Required. " else ""
      val default = option.defaultValueDescription
         ?.toString()
         ?.takeIf { it.isNotBlank() && it != "false" && !option.description.contains("default", ignoreCase = true) }
         ?.let { " (default: $it)" }
         ?: ""
      return required + option.description + default
   }

   private fun table(rows: List<Pair<String, String>>): String {
      val labelWidth = (rows.maxOfOrNull { it.first.length } ?: 0).coerceAtMost(MAX_LABEL_WIDTH)
      return buildString {
         rows.forEach { (label, description) ->
            val lines = wrap(description, LINE_WIDTH - labelWidth - 6)
            if (label.length > labelWidth) {
               appendLine("  $label")
               lines.forEach { appendLine(" ".repeat(labelWidth + 6) + it) }
            } else {
               appendLine("  ${label.padEnd(labelWidth)}    ${lines.firstOrNull().orEmpty()}".trimEnd())
               lines.drop(1).forEach { appendLine(" ".repeat(labelWidth + 6) + it) }
            }
         }
      }
   }

   private fun wrap(text: String, width: Int): List<String> {
      val lines = mutableListOf<String>()
      var line = StringBuilder()
      text.split(" ").filter { it.isNotEmpty() }.forEach { word ->
         if (line.isNotEmpty() && line.length + 1 + word.length > width) {
            lines.add(line.toString())
            line = StringBuilder()
         }
         if (line.isNotEmpty()) line.append(' ')
         line.append(word)
      }
      if (line.isNotEmpty()) lines.add(line.toString())
      return lines
   }

   companion object {
      private const val LINE_WIDTH = 100
      private const val MAX_LABEL_WIDTH = 34
   }
}
