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
import com.typesafe.config.ConfigRenderOptions
import com.typesafe.config.ConfigResolveOptions
import com.typesafe.config.ConfigResolver
import com.typesafe.config.ConfigValue
import com.typesafe.config.ConfigValueFactory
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
    * When [readIncludes] is false, it also can't be a symbolic link to a file outside its own directory.
    *
    * The user's own files are read with [readUsersOwnConfig].
    */
   fun load(): TaxiPackageProject {

      log().debug("Searching for config files at ${pathsToSearch.joinToString(" , ")}")
      if (!readIncludes && isLinkOutsideItsDirectory(taxiConfPath)) {
         throw ConfigException.Generic(linkOutsideThePackage("taxi.conf"))
      }

      val read: Map<Path, Config> = pathsToSearch.filter { path -> path.toFile().exists() }
         .associateWith { path ->
            log().debug("Reading config at {}", path)
            if (path == taxiConfPath) {
               val parseOptions = if (readIncludes) ConfigParseOptions.defaults() else ConfigParseOptions.defaults().setIncluder(IncludesNothing())
               ConfigFactory.parseFile(path.toFile(), parseOptions)
                  .resolve(ConfigResolveOptions.noSystem().setAllowUnresolved(true))
            } else {
               readUsersOwnConfig(path)
            }
         }
      val config = (read.values + ConfigFactory.load()).reduceRight(Config::withFallback)
      val project = try {
         config.extract<TaxiPackageProject>()
      } catch (e: ConfigException.NotResolved) {
         throw ConfigException.Generic(unreadSubstitution(e, taxiConfPath, read).second, e)
      }
      return project.copy(taxiConfFile = taxiConfPath)
   }
}

/**
 * Reads one of the user's own config files, such as `~/.taxi/taxi.conf`, which isn't part of any project. Unlike a
 * project's taxi.conf, it can read environment variables and system properties, such as a token. A `${...}` is looked
 * for in the file's own keys, then environment variables, then system properties. One that can't be found is left,
 * and is only an error when the setting it's in is read. An optional `${?...}` that can't be found is left out, so a
 * value set before it in the file is kept.
 */
fun readUsersOwnConfig(file: Path): Config {
   val options = ConfigResolveOptions.defaults().setAllowUnresolved(true).appendResolver(SystemProperties)
   return ConfigFactory.parseFile(file.toFile()).resolve(options)
}

/**
 * Gives the system property a `${...}` names, or null when it isn't set. The HOCON library reads environment
 * variables itself, but not system properties.
 */
private object SystemProperties : ConfigResolver {
   override fun lookup(path: String): ConfigValue? = System.getProperty(path)?.let { ConfigValueFactory.fromAnyRef(it) }
   override fun withFallback(fallback: ConfigResolver): ConfigResolver = this
}

/**
 * Which file holds the `${...}` that was left unread when a setting was read, and what to change. [e] is the error
 * from reading the setting. [read] is each file the setting could come from, as it was read: the project's
 * [taxiConf], and the user's own files. The file is null when it can't be told, such as when more than one of the
 * files reads it: then the message says what to do in each.
 */
fun unreadSubstitution(e: ConfigException.NotResolved, taxiConf: Path?, read: Map<Path, Config>): Pair<Path?, String> {
   // The library's message ends with the substitution, eg: "... substitution not resolved: ConfigReference(${HOME})"
   val substitution = e.message.orEmpty().substringAfter("ConfigReference(", "").removeSuffix(")").ifEmpty { "a \${...}" }
   val files = read.filter { (_, config) ->
      !config.isResolved && config.root().render(ConfigRenderOptions.concise()).contains(substitution)
   }.keys
   if (files.size > 1) {
      val whatToDo = files.joinToString(" ") { file ->
         if (file == taxiConf) {
            "In taxi.conf, write the value in: a project's taxi.conf never reads environment variables or system properties."
         } else {
            "In $file, set it as an environment variable or system property, or write the value in."
         }
      }
      return null to "More than one file reads $substitution, which can't be found. $whatToDo"
   }
   val file = files.firstOrNull()
   if (file != null && file != taxiConf) {
      return file to "$file reads $substitution, which isn't set as an environment variable or system property. " +
         "Set it, or write the value into $file."
   }
   return file to "taxi.conf reads $substitution, which isn't a setting in the file. A project's taxi.conf never reads environment " +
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
