package lang.taxi.cli.config

import com.google.common.base.Throwables
import com.typesafe.config.ConfigException
import lang.taxi.cli.CommandFailedException
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TaxiProjectLoader
import java.nio.file.Path

/**
 * Reads the project file (taxi.conf), and reports a file that can't be read as a [CommandFailedException]
 * naming the file, the line (when the parser knows it) and what's wrong, rather than as a stack trace.
 */
object ProjectFileReader {
   private val missingSetting = Regex("""Parameter specified as non-null is null: method .*TaxiPackageProject\.<init>, parameter (\w+)""")

   /**
    * @param loader reads the file. By default it also reads the user's own settings (~/.taxi/taxi.conf),
    * which fill in anything the project file leaves out
    */
   fun read(taxiConf: Path, loader: TaxiProjectLoader = TaxiProjectLoader(taxiConf)): TaxiPackageProject {
      return try {
         loader.load()
      } catch (e: ConfigException) {
         throw invalidFile(e, taxiConf)
      } catch (e: Exception) {
         throw invalidFile(e, taxiConf)
      }
   }

   private fun invalidFile(e: ConfigException, taxiConf: Path): CommandFailedException {
      val origin = e.origin()
      // The message starts with where the error is ("<file>: <line>: "). It's said separately here
      val description = origin?.description()
      val reason = e.message.orEmpty().let { message ->
         if (description != null && message.startsWith("$description: ")) message.removePrefix("$description: ") else message
      }
      val file = origin?.filename() ?: taxiConf.toString()
      val line = origin?.lineNumber()?.takeIf { it > 0 }?.let { " (line $it)" } ?: ""
      return CommandFailedException("Invalid project file $file$line: $reason", cause = e)
   }

   private fun invalidFile(e: Exception, taxiConf: Path): CommandFailedException {
      val rootCause = Throwables.getRootCause(e)
      val message = rootCause.message.orEmpty()
      val missing = missingSetting.find(message)?.groupValues?.get(1)
      return if (missing != null) {
         CommandFailedException("Invalid project file $taxiConf: the '$missing' setting is missing, and is required.", cause = e)
      } else {
         CommandFailedException("Invalid project file $taxiConf: ${message.ifEmpty { rootCause::class.simpleName }}", cause = e)
      }
   }
}
