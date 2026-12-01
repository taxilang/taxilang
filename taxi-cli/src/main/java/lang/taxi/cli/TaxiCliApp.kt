package lang.taxi.cli

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import com.beust.jcommander.JCommander
import com.beust.jcommander.ParameterException
import lang.taxi.cli.commands.ShellCommand
import lang.taxi.cli.config.CliTaxiEnvironment
import lang.taxi.cli.config.ProjectFileReader
import lang.taxi.cli.utils.RESULT_LOGGER
import lang.taxi.generators.TaxiEnvironment
import lang.taxi.packages.TaxiPackageProject
import org.jline.reader.LineReader
import org.jline.reader.LineReaderBuilder
import org.slf4j.LoggerFactory
import org.springframework.boot.Banner
import org.springframework.boot.SpringApplication
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.context.annotation.Bean
import java.nio.file.Paths
import kotlin.system.exitProcess

@SpringBootApplication()
class TaxiCli {
   companion object {
      internal lateinit var bootOptions: BootOptions

      @JvmStatic
      fun main(args: Array<String>) {
         bootOptions = try {
            parseBootOptions(args)
         } catch (e: ParameterException) {
            CliErrorOutput.print(UsageErrors.describe(e, JCommander(BootOptions())))
            exitProcess(ExitCodes.USAGE_ERROR)
         }
         val logLevels = logLevels(bootOptions.options)
         // Applied now, for anything logged while starting up, and given to Spring, which resets the levels
         // when it configures logging
         logLevels.forEach { (logger, level) -> (LoggerFactory.getLogger(logger) as Logger).level = Level.toLevel(level) }
         val log = LoggerFactory.getLogger(TaxiCli::class.java)
         if (bootOptions.options.debug) {
            log.debug("Debug logging enabled")
         }
         if (!bootOptions.options.taxiFileExists) {
            log.debug("Running outside of a taxi project")
         }
         val app = SpringApplication(TaxiCli::class.java)
         // Spring works out the main class from the call stack, which finds this companion object
         // rather than TaxiCli. Ahead-of-time processing (used by the native executable) names its
         // generated code after TaxiCli, so set it explicitly.
         app.setMainApplicationClass(TaxiCli::class.java)
         app.setBannerMode(Banner.Mode.OFF)
         // Spring's "Starting TaxiCli..." lines are noise in a CLI
         app.setLogStartupInfo(false)
         app.setDefaultProperties(logLevels.mapKeys { (logger, _) -> "logging.level.$logger" })
         app.run(*args)
      }

      /**
       * Parse options at startup, prior to properly configuring
       * the available commands.  Gives early access to debug
       * flags etc.
       */
      private fun parseBootOptions(args: Array<String>): BootOptions {
         val options = BootOptions()
         JCommander(options).parseWithoutValidation(*args)
         return options
      }

      /**
       * The log levels for --debug and --quiet. In quiet mode only warnings, errors and the result of the
       * command are printed.
       */
      private fun logLevels(options: CliOptions): Map<String, String> {
         return when {
            options.debug -> mapOf("lang.taxi" to "DEBUG", "org.taxilang" to "DEBUG")
            options.quietMode -> mapOf("lang.taxi" to "WARN", "org.taxilang" to "WARN", RESULT_LOGGER to "INFO")
            else -> emptyMap()
         }
      }
   }

   @Bean
   fun lineReader(): LineReader {
      return LineReaderBuilder.builder().build()
   }

   /**
    * The options for taxi as a whole, read again (by [ShellRunner]) along with the command's own options.
    * A new instance rather than the one in [bootOptions]: JCommander sets a flag (eg., --help) to the opposite
    * of the value the field had beforehand, so reading the same command line into the same instance twice
    * would turn the flags off again.
    */
   @Bean
   fun cliOptions(): CliOptions = CliOptions()

   @Bean
   fun topLevelOptions(): TopLevelOptions = TopLevelOptions()

   @Bean
   fun helpCommand(): HelpCommand = HelpCommand()

   @Bean
   internal fun jCommander(shellCommands: List<ShellCommand<*>>, cliOptions: CliOptions, topLevelOptions: TopLevelOptions, helpCommand: HelpCommand): JCommander {
      val jCommander = JCommander.newBuilder()
         .programName("taxi")
         .addObject(cliOptions)
         .addObject(topLevelOptions)
         .build()
      val commands = shellCommands.associateBy { it.name } + mapOf(HELP_COMMAND to helpCommand, VERSION_COMMAND to VersionCommand())
      commands.forEach { (name, command) ->
         // Each command also reads the options for taxi as a whole, so they can come after it: taxi build --debug.
         // The command must be first: JCommander reads the command's description from the first object.
         jCommander.addCommand(name, listOf(command, cliOptions))
      }
      return jCommander
   }

   @Bean
   fun env(): TaxiPackageProject? {
      val options = bootOptions.options
      return if (!bootOptions.onlyWantsHelpOrVersion && options.taxiFileExists) {
         ProjectFileReader.read(options.getTaxiFile().toPath())
      } else {
         null
      }
   }

   @Bean
   fun taxiEnvironment(project: TaxiPackageProject?): TaxiEnvironment {
      return CliTaxiEnvironment.forRoot(Paths.get(bootOptions.options.projectHome), project)
   }

}
