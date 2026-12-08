package lang.taxi.packages

import com.typesafe.config.Config
import com.typesafe.config.ConfigFactory
import com.typesafe.config.ConfigResolveOptions
import io.github.config4k.extract
import lang.taxi.utils.log
import org.apache.commons.lang3.SystemUtils
import java.nio.file.Path

// You probably want to use TaxiSourcesLoader,
// which will return the project, and the sources.
class TaxiProjectLoader(
   /**
    * Specify the actual taxi.conf file (not the containing directory)
    */
   private val taxiConfPath: Path,
   searchPaths: List<Path> = listOf(SystemUtils.getUserHome().toPath().resolve(".taxi/taxi.conf"))
) {

   private val pathsToSearch = (listOf(taxiConfPath) + searchPaths)
      .toMutableList()

   fun withConfigFileAt(path: Path):TaxiProjectLoader {
      pathsToSearch.add(path)
      return this
   }


   fun load(): TaxiPackageProject {

      log().debug("Searching for config files at ${pathsToSearch.joinToString(" , ")}")

      val configs: MutableList<Config> = pathsToSearch.filter { path -> path.toFile().exists() }
         .map { path ->
            log().debug("Reading config at {}", path)
            val config: Config = ConfigFactory.parseFile(path.toFile())
            config
         }.toMutableList()
      configs.add(ConfigFactory.load())
      // A ${...} that doesn't name a key is read from system properties and environment variables. One that can't
      // be found is left, and is only an error when the setting it's in is read
      val config = configs.reduceRight(Config::withFallback)
         .resolve(ConfigResolveOptions.defaults().setAllowUnresolved(true))
      return config.extract<TaxiPackageProject>()
         .copy(taxiConfFile = taxiConfPath)
   }
}
