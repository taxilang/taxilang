package lang.taxi.cli

import com.beust.jcommander.JCommander
import com.beust.jcommander.MissingCommandException
import com.beust.jcommander.ParameterException

/**
 * Turns the errors JCommander raises while reading the command line into messages that say what was wrong
 * in plain words, and suggest what was probably meant.
 *
 * JCommander only describes its errors as text, so the known messages are matched here. Anything else
 * is passed on as JCommander worded it.
 */
object UsageErrors {
   private val unexpectedMainParameter = Regex("""^Was passed main parameter '(.*)' but no main parameter was defined.*""", RegexOption.DOT_MATCHES_ALL)
   private val requiredOptions = Regex("""^The following options? (?:is|are) required: (.*)$""", RegexOption.DOT_MATCHES_ALL)
   private val requiredArgument = Regex("""^Main parameters are required \("(.*)"\)$""", RegexOption.DOT_MATCHES_ALL)
   private val tooManyArguments = Regex("""^Only one main parameter allowed but found several: "(.*)" and "(.*)"$""", RegexOption.DOT_MATCHES_ALL)
   private val missingValue = Regex("""^Expected a value after parameter (.*)$""")
   private val bracketed = Regex("""\[([^\]]+)]""")

   /**
    * @param commander the JCommander that was parsing. Its parsed command (if any) was being read when the error happened
    */
   fun describe(error: ParameterException, commander: JCommander): UsageException {
      val command = commander.parsedCommand
      if (error is MissingCommandException) {
         return unknownCommand(error.unknownCommand, commander)
      }
      val message = error.message ?: return UsageException("The command line isn't valid.", command, cause = error)
      val commandLabel = command?.let { "'taxi $it'" } ?: "taxi"

      unexpectedMainParameter.matchEntire(message)?.let { match ->
         val argument = match.groupValues[1]
         return if (argument.startsWith("-")) {
            val options = command?.let { commander.commands[it] }?.let { optionNames(it) } ?: optionNames(commander)
            val suggestion = suggest(argument, options)?.let { " Did you mean '$it'?" } ?: ""
            UsageException("Unknown option '$argument' for $commandLabel.$suggestion", command, cause = error)
         } else {
            UsageException("Unexpected argument '$argument' for $commandLabel.", command, cause = error)
         }
      }
      requiredOptions.matchEntire(message)?.let { match ->
         val options = bracketed.findAll(match.groupValues[1]).map { it.groupValues[1].replace(" | ", " or ") }.toList().sorted()
         val label = if (options.size == 1) "option" else "options"
         return UsageException("Missing required $label for $commandLabel: ${options.joinToString(", ")}.", command, cause = error)
      }
      requiredArgument.matchEntire(message)?.let { match ->
         val description = match.groupValues[1].replaceFirstChar { it.lowercase() }
         return UsageException("Missing argument for $commandLabel: $description.", command, cause = error)
      }
      tooManyArguments.matchEntire(message)?.let { match ->
         return UsageException("Unexpected argument '${match.groupValues[2]}' for $commandLabel. It takes only one.", command, cause = error)
      }
      missingValue.matchEntire(message)?.let { match ->
         return UsageException("Option ${match.groupValues[1]} needs a value.", command, cause = error)
      }
      return UsageException(message, command, cause = error)
   }

   fun unknownCommand(name: String, commander: JCommander): UsageException {
      if (name.startsWith("-")) {
         val suggestion = suggest(name, optionNames(commander))?.let { " Did you mean '$it'?" } ?: ""
         return UsageException("Unknown option '$name'.$suggestion")
      }
      val suggestion = suggest(name, commander.commands.keys)?.let { " Did you mean '$it'?" } ?: ""
      return UsageException("Unknown command '$name'.$suggestion")
   }

   private fun optionNames(commander: JCommander): List<String> {
      return commander.parameters.flatMap { it.parameter.names().toList() }
   }

   /**
    * The candidate closest to [given], if any is close enough to be a likely typo.
    */
   internal fun suggest(given: String, candidates: Collection<String>): String? {
      return candidates
         .map { it to editDistance(given.lowercase(), it.lowercase()) }
         .filter { (candidate, score) -> score <= maxOf(1, minOf(candidate.length, given.length) / 3) }
         .minByOrNull { it.second }
         ?.first
   }

   /** The number of single character insertions, deletions or substitutions needed to turn [a] into [b] */
   private fun editDistance(a: String, b: String): Int {
      var previous = IntArray(b.length + 1) { it }
      a.forEachIndexed { i, charOfA ->
         val current = IntArray(b.length + 1)
         current[0] = i + 1
         b.forEachIndexed { j, charOfB ->
            val substitution = previous[j] + if (charOfA == charOfB) 0 else 1
            current[j + 1] = minOf(substitution, previous[j + 1] + 1, current[j] + 1)
         }
         previous = current
      }
      return previous[b.length]
   }
}
