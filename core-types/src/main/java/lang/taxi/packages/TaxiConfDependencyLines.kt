package lang.taxi.packages

import com.typesafe.config.ConfigFactory
import com.typesafe.config.ConfigObject
import com.typesafe.config.ConfigValue
import java.nio.file.Path

/**
 * Finds the line each `dependencies` entry of a taxi.conf sits on, so that a problem with a
 * dependency can be shown against it.
 *
 * Lines are 1-based, as HOCON reports them.
 */
object TaxiConfDependencyLines {
   private const val DEPENDENCIES = "dependencies"

   /**
    * Returns the line of each dependency, keyed by the dependency's `organisation/name`.
    * Returns an empty map if the file can't be parsed, or declares no dependencies.
    */
   fun read(taxiConfFile: Path): Map<String, Int> {
      val dependencies = try {
         ConfigFactory.parseFile(taxiConfFile.toFile()).root()[DEPENDENCIES]
      } catch (e: Exception) {
         return emptyMap()
      }
      if (dependencies !is ConfigObject) {
         return emptyMap()
      }
      val lines = mutableMapOf<String, Int>()
      collect(prefix = null, value = dependencies, lines = lines)
      return lines
   }

   // An unquoted key such as org.test/name is read by HOCON as nested objects (org -> test/name),
   // so walk down to the values and join the keys back together.
   private fun collect(prefix: String?, value: ConfigValue, lines: MutableMap<String, Int>) {
      if (value is ConfigObject) {
         value.forEach { (key, child) ->
            collect(if (prefix == null) key else "$prefix.$key", child, lines)
         }
      } else if (prefix != null) {
         val line = value.origin().lineNumber()
         if (line > 0) {
            lines[prefix] = line
         }
      }
   }
}
