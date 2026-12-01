package lang.taxi.packages

import com.typesafe.config.ConfigFactory
import com.typesafe.config.ConfigObject
import java.nio.file.Path

/**
 * Finds the line each `dependencies` entry of a taxi.conf sits on, so that a problem with a
 * dependency can be shown against it.
 *
 * Lines are 1-based, as HOCON reports them.
 */
object TaxiConfDependencyLines {
   /**
    * Returns the line of each dependency, keyed by the dependency's `organisation/name`.
    * Returns an empty map if the file can't be parsed, or declares no dependencies.
    * A dependency that is declared in a file the taxi.conf includes has no line here.
    */
   fun read(taxiConfFile: Path): Map<String, Int> {
      val dependencies = try {
         ConfigFactory.parseFile(taxiConfFile.toFile()).root()["dependencies"]
      } catch (e: Exception) {
         return emptyMap()
      }
      return (dependencies as? ConfigObject).orEmpty()
         .filterValues { value -> value.origin().filename() == taxiConfFile.toFile().path }
         .mapValues { (_, value) -> value.origin().lineNumber() }
   }
}
