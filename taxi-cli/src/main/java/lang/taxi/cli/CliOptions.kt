package lang.taxi.cli

import com.beust.jcommander.Parameter
import com.beust.jcommander.ParametersDelegate
import org.apache.commons.lang3.SystemUtils
import org.springframework.util.StringUtils
import java.io.File
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Options for the CLI as a whole. They can be given before or after the command
 * (`taxi -d build` and `taxi build -d` are the same).
 */
open class CliOptions {

   @Parameter(names = ["-p", "--project"], order = 0, description = "The directory of the taxi project", defaultValueDescription = "the current directory")
   var projectHome: String = System.getProperty("user.dir")

   @Parameter(names = ["-f", "--file"], order = 1, description = "The project file, in the project directory")
   var taxiFile = "taxi.conf"

   @Parameter(names = ["-d", "--debug"], order = 2, description = "Print debug logging, and the full stack trace when something fails")
   var debug: Boolean = false

   @Parameter(names = ["-q", "--quiet"], order = 3, description = "Don't prompt for input, and only print warnings, errors and the result")
   var quietMode: Boolean = false

   @Parameter(names = ["-h", "--help"], order = 4, description = "Show help. 'taxi <command> --help' shows help for a command", help = true)
   var help: Boolean = false

   fun getProjectHome(): Path {
      return if (StringUtils.isEmpty(projectHome)) {
         SystemUtils.getUserDir().toPath()
      } else {
         Paths.get(projectHome)
      }
   }

   fun getTaxiFile(): File {
      return getProjectHome().resolve(taxiFile).toFile()
   }

   val taxiFileExists: Boolean
      get() {
         return getTaxiFile().exists()
      }
}

/**
 * Options that only make sense before a command. `--version` after `init` or `orbital` is an option of
 * that command, so it can't be one of the [CliOptions].
 */
class TopLevelOptions {
   @Parameter(names = ["--version"], order = 5, description = "Print the version of taxi")
   var version: Boolean = false
}

/**
 * Reads the [CliOptions] before the commands have been set up, so that debug logging and the project
 * directory are known from the start. Everything that isn't one of the [CliOptions] is collected in [otherArgs],
 * in order: the command, its options and their values.
 */
internal class BootOptions {
   @ParametersDelegate
   val options = CliOptions()

   @Parameter(description = "The command and its options")
   var otherArgs = ArrayList<String>()

   /** The command to run, or null if none was given */
   val commandName: String?
      get() = otherArgs.firstOrNull()?.takeUnless { it.startsWith("-") }

   /**
    * True when only help or the version was asked for, so the project doesn't need to be read.
    * This lets `taxi --help` work in a directory with a broken taxi.conf.
    */
   val onlyWantsHelpOrVersion: Boolean
      get() = options.help || commandName == null || commandName in setOf(HELP_COMMAND, VERSION_COMMAND)
}
