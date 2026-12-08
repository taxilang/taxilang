package lang.taxi.packages

import com.typesafe.config.Config
import com.typesafe.config.ConfigException
import com.typesafe.config.ConfigFactory
import com.typesafe.config.ConfigIncludeContext
import com.typesafe.config.ConfigIncluder
import com.typesafe.config.ConfigIncluderClasspath
import com.typesafe.config.ConfigIncluderFile
import com.typesafe.config.ConfigIncluderURL
import com.typesafe.config.ConfigObject
import com.typesafe.config.ConfigParseOptions
import com.typesafe.config.ConfigResolveOptions
import io.github.config4k.extract
import lang.taxi.utils.log
import org.apache.commons.lang3.SystemUtils
import java.io.File
import java.net.URL
import java.nio.file.Path

// You probably want to use TaxiSourcesLoader,
// which will return the project, and the sources.
class TaxiProjectLoader(
   /**
    * Specify the actual taxi.conf file (not the containing directory)
    */
   private val taxiConfPath: Path,
   searchPaths: List<Path> = listOf(SystemUtils.getUserHome().toPath().resolve(".taxi/taxi.conf")),
   /**
    * Whether the `include`s in taxi.conf are read. False for a package someone else wrote, such as a dependency, as
    * an `include` could read any file on this machine.
    */
   private val readIncludes: Boolean = true
) {

   private val pathsToSearch = (listOf(taxiConfPath) + searchPaths)
      .toMutableList()

   fun withConfigFileAt(path: Path):TaxiProjectLoader {
      pathsToSearch.add(path)
      return this
   }


   /**
    * Reads the project from its taxi.conf, with the user's own files (`~/.taxi/taxi.conf`, and any given to
    * [withConfigFileAt]) filling in what it leaves out.
    *
    * The project's taxi.conf may be a package someone else wrote, so it's read on its own: a `${...}` is only read when
    * it names a key in the same file. Anything else it names is never read from system properties or environment
    * variables, and is an error when the setting it's in is read. Its `include`s are read unless [readIncludes] is false.
    *
    * The user's own files can read system properties and environment variables, such as a token. A `${...}` that can't
    * be found is left, and is only an error when the setting it's in is read.
    */
   fun load(): TaxiPackageProject {

      log().debug("Searching for config files at ${pathsToSearch.joinToString(" , ")}")

      val configs: MutableList<Config> = pathsToSearch.filter { path -> path.toFile().exists() }
         .map { path ->
            log().debug("Reading config at {}", path)
            if (path == taxiConfPath) {
               val parseOptions = if (readIncludes) ConfigParseOptions.defaults() else ConfigParseOptions.defaults().setIncluder(IncludesNothing())
               ConfigFactory.parseFile(path.toFile(), parseOptions)
                  .resolve(ConfigResolveOptions.noSystem().setAllowUnresolved(true))
            } else {
               ConfigFactory.parseFile(path.toFile()).resolve(ConfigResolveOptions.defaults().setAllowUnresolved(true))
            }
         }.toMutableList()
      configs.add(ConfigFactory.load())
      val config = configs.reduceRight(Config::withFallback)
      val project = try {
         config.extract<TaxiPackageProject>()
      } catch (e: ConfigException.NotResolved) {
         throw ConfigException.Generic(unreadSubstitution(e), e)
      }
      return project.copy(taxiConfFile = taxiConfPath)
   }
}

/**
 * What to change when a setting in a project's taxi.conf has a `${...}` that was left unread, as it names something
 * other than a key in the file. [e] is the error from reading the setting.
 */
fun unreadSubstitution(e: ConfigException.NotResolved): String {
   // The library's message ends with the substitution, eg: "... substitution not resolved: ConfigReference(${HOME})"
   val substitution = e.message.orEmpty().substringAfter("ConfigReference(", "").removeSuffix(")").ifEmpty { "a \${...}" }
   return "taxi.conf reads $substitution, which isn't a setting in the file. A project's taxi.conf never reads environment " +
      "variables or system properties. Write the value into taxi.conf, or put the setting in ~/.taxi/taxi.conf, which can read them."
}

/**
 * Parses a HOCON file without reading what its `include`s name: each adds nothing. What each names is added to
 * [included], as it's written in the file, eg: `file("secrets.conf")`.
 *
 * Use it with [ConfigParseOptions.setIncluder].
 */
class IncludesNothing(private val included: MutableList<String> = mutableListOf()) :
   ConfigIncluder, ConfigIncluderFile, ConfigIncluderURL, ConfigIncluderClasspath {
   private fun record(what: String): ConfigObject {
      included += what
      return ConfigFactory.empty().root()
   }

   override fun withFallback(fallback: ConfigIncluder): ConfigIncluder = this
   override fun include(context: ConfigIncludeContext, what: String): ConfigObject = record("\"$what\"")
   override fun includeFile(context: ConfigIncludeContext, what: File): ConfigObject = record("file(\"$what\")")
   override fun includeURL(context: ConfigIncludeContext, what: URL): ConfigObject = record("url(\"$what\")")
   override fun includeResources(context: ConfigIncludeContext, what: String): ConfigObject = record("classpath(\"$what\")")
}
