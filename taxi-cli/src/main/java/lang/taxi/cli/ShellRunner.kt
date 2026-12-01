package lang.taxi.cli

import com.beust.jcommander.JCommander
import com.beust.jcommander.ParameterException
import lang.taxi.cli.commands.ProjectShellCommand
import lang.taxi.cli.commands.ProjectlessShellCommand
import lang.taxi.cli.commands.ShellCommand
import lang.taxi.cli.utils.log
import lang.taxi.generators.TaxiEnvironment
import lang.taxi.generators.TaxiProjectEnvironment
import org.springframework.boot.CommandLineRunner
import org.springframework.boot.info.BuildProperties
import org.springframework.boot.info.GitProperties
import org.springframework.stereotype.Component
import java.nio.file.Files

@Component
class ShellRunner(
   val commander: JCommander,
   val env: TaxiEnvironment,
   val cliOptions: CliOptions,
   val topLevelOptions: TopLevelOptions,
   val helpCommand: HelpCommand,
   shellCommands: List<ShellCommand<*>>,
   val buildInfo: BuildProperties?,
   val gitProperties: GitProperties?
) : CommandLineRunner {

   private val help = HelpPrinter(commander, cliOptions, shellCommands.associateBy { it.name })

   override fun run(vararg args: String) {
      log().debug(versionText())
      try {
         // When help was asked for, a command's required options don't need to be given.
         // cliOptions hasn't been read yet, so this uses what was read when taxi started
         if (TaxiCli.bootOptions.options.help) {
            commander.parseWithoutValidation(*args)
            // Without validation, JCommander also skips over a command it doesn't know, rather than failing.
            // When no command was recognised, anything left that isn't an option is that unknown command
            if (commander.parsedCommand == null) {
               TaxiCli.bootOptions.otherArgs.firstOrNull { !it.startsWith("-") }?.let { unknown ->
                  throw UsageErrors.unknownCommand(unknown, commander)
               }
            }
         } else {
            commander.parse(*args)
         }
      } catch (e: ParameterException) {
         throw UsageErrors.describe(e, commander)
      }

      val commandName = commander.parsedCommand
      when {
         topLevelOptions.version || commandName == VERSION_COMMAND -> println(versionText())
         commandName == null -> print(help.topLevelHelp())
         commandName == HELP_COMMAND -> printHelpFor(helpCommand.command)
         cliOptions.help -> print(help.commandHelp(commandName))
         else -> execute(commandName)
      }
   }

   private fun printHelpFor(commands: List<String>) {
      when {
         commands.isEmpty() -> print(help.topLevelHelp())
         commands.size > 1 -> throw UsageException("'taxi help' shows help for one command at a time.", HELP_COMMAND)
         commands.single() !in commander.commands -> throw UsageErrors.unknownCommand(commands.single(), commander)
         else -> print(help.commandHelp(commands.single()))
      }
   }

   private fun execute(commandName: String) {
      val shellCommand = commander.commands.getValue(commandName).objects[0] as ShellCommand<*>
      when (shellCommand) {
         is ProjectShellCommand -> {
            val projectEnvironment = env as? TaxiProjectEnvironment ?: throw noProjectFound(shellCommand)
            shellCommand.execute(projectEnvironment)
         }

         is ProjectlessShellCommand -> {
            log().debug("Running ${shellCommand.name} outside of a project")
            shellCommand.execute(env)
         }

         else -> error("${shellCommand::class.simpleName} must be a ProjectShellCommand or a ProjectlessShellCommand")
      }
   }

   private fun noProjectFound(command: ShellCommand<*>): CommandFailedException {
      val directory = cliOptions.getProjectHome().toAbsolutePath().normalize()
      val hint = "Run it in a project's directory, point to one with -p <directory>, or create a project with 'taxi init'."
      return if (!Files.isDirectory(directory)) {
         CommandFailedException("The '${command.name}' command needs a taxi project, but the directory $directory doesn't exist.", hint)
      } else {
         CommandFailedException("The '${command.name}' command needs a taxi project, but no ${cliOptions.taxiFile} was found in $directory.", hint)
      }
   }

   private fun versionText(): String {
      val version = buildInfo?.version ?: "(development version)"
      val commit = gitProperties?.shortCommitId?.let { " @$it" } ?: ""
      return "taxi $version$commit"
   }
}
