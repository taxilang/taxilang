package lang.taxi.packages

import com.google.common.base.Throwables
import com.typesafe.config.Config
import com.typesafe.config.ConfigException
import com.typesafe.config.ConfigFactory
import com.typesafe.config.ConfigResolveOptions
import io.github.config4k.extract
import lang.taxi.sources.SourceCode
import lang.taxi.utils.log
import org.apache.commons.lang3.SystemUtils
import java.lang.reflect.InvocationTargetException
import java.nio.file.Path
import kotlin.io.path.name
import kotlin.io.path.toPath

// Note : I've made the path mandatory here, but may
// want to relax that for cli-style projects where there
// is no package yet.
class TaxiPackageLoader(val taxiConfFilePath: Path? = null) {

   companion object {
      fun forDirectoryContainingTaxiFile(path: Path): TaxiPackageLoader {
         return TaxiPackageLoader(path.resolve("taxi.conf"))
      }

      fun forPathToTaxiFile(path: Path): TaxiPackageLoader {
         return TaxiPackageLoader(path)
      }

      fun forDirectoryOrFilePath(path: Path): TaxiPackageLoader {
         return if (path.name.endsWith(".conf")) {
            forPathToTaxiFile(path)
         } else {
            forDirectoryContainingTaxiFile(path)
         }
      }
   }

   private val pathsToSearch = listOfNotNull(
      taxiConfFilePath,
      SystemUtils.getUserHome().toPath().resolve(".taxi/taxi.conf")
   ).toMutableList()


   fun withConfigFileAt(path: Path): TaxiPackageLoader {
      pathsToSearch.add(path)
      return this
   }

   /**
    * Reads the project from its taxi.conf, with the user's own `~/.taxi/taxi.conf` (and any file given to
    * [withConfigFileAt]) filling in what it leaves out.
    *
    * The project's taxi.conf never reads system properties or environment variables: a `${...}` is only read when it
    * names a key in the same file, and anything else it names is an error when the setting it's in is read. The
    * user's own files can read them, such as a token. A `${...}` there that can't be found is left, and is only an
    * error when the setting it's in is read.
    *
    * When [selfContained], the project's taxi.conf is read as a published package's is: its `include`s add nothing too,
    * and a `${...}` that doesn't name a key in the file is an empty string. [TaxiSourcesLoader.loadSelfContained]
    * reports each as an error. When it's a link to a file outside its directory, it isn't read, and
    * [MalformedTaxiConfFileException] is thrown. The user's own files are read as usual.
    */
   fun load(selfContained: Boolean = false): TaxiPackageProject {

      log().debug("Searching for config files at ${pathsToSearch.joinToString(" , ")}")
      val pathsToLoad = pathsToSearch.filter { it.toFile().exists() }

      val configs: MutableList<Config> = pathsToLoad
         .map { path ->
            log().debug("Reading config at $path")
            val config = try {
               if (path != taxiConfFilePath) {
                  ConfigFactory.parseFile(path.toFile()).resolve(ConfigResolveOptions.defaults().setAllowUnresolved(true))
               } else if (selfContained) {
                  // A link to a file outside the package isn't read
                  if (!PackageBoundary.realPath(path).startsWith(PackageBoundary.realPath(path.toAbsolutePath().parent))) {
                     throw MalformedTaxiConfFileException(path, PackageBoundary.outsideThroughLink("taxi.conf", path).detailMessage, 1)
                  }
                  val read = HoconFiles.read(SourceCode.from(path), "taxi.conf", selfContained = true)
                  read.config ?: throw MalformedTaxiConfFileException(path, read.messages.joinToString(" ") { it.detailMessage }, read.messages.firstOrNull()?.line)
               } else {
                  ConfigFactory.parseFile(path.toFile()).resolve(ConfigResolveOptions.noSystem().setAllowUnresolved(true))
               }
            } catch (e: MalformedTaxiConfFileException) {
               throw e
            } catch (e: ConfigException) {
               throw MalformedTaxiConfFileException(
                  path,
                  e.message ?: e::class.simpleName!!,
                  lineNumber = e.origin()?.lineNumber()
               )
            } catch (e: Exception) {
               throw MalformedTaxiConfFileException(path, e.message ?: e::class.simpleName!!)
            }

            config
         }.toMutableList()
      configs.add(ConfigFactory.load())
      val config = configs.reduceRight(Config::withFallback)

      val loaded: TaxiPackageProject = try {
         config.extract()
      } catch (e: ConfigException.NotResolved) {
         throw MalformedTaxiConfFileException(taxiConfFilePath ?: pathsToLoad.first(), unreadSubstitution(e))
      } catch (e: ConfigException) {
         throw MalformedTaxiConfFileException(
            e.origin().url().toURI().toPath(),
            e.message ?: e::class.simpleName!!,
            lineNumber = e.origin().lineNumber()
         )
      } catch (e: InvocationTargetException) {
         // This is thrown when the TaxiPackageProject couldn't be instantiated -
         // normally a field that is required wasn't provided.
         // This can also be thrown if there was no valid taxi.conf cound
         // If there were multiple files, it's difficult to know which one was the erroring one.
         val pathPart = if (pathsToLoad.size > 1) {
            "The error may have occurred in any of the following files: ${pathsToLoad.joinToString(", ")}"
         } else {
            "File with error: ${pathsToLoad.single()}"
         }
         val rootCause = Throwables.getRootCause(e)
         val message = "An error occurred reading the Taxi project file - ${rootCause.message ?: "A ${rootCause::class.simpleName} exception was thrown"} - $pathPart"
         throw MalformedTaxiConfFileException(
            pathsToLoad.first(),
            message
         )
      }
      // If we were explicitly given a root path, use that.
      // The "root path" concept is tricky, as the config is actally composed of many locations
      return if (taxiConfFilePath != null) {
         loaded.copy(taxiConfFile = taxiConfFilePath)
      } else loaded
   }
}


class MalformedTaxiConfFileException(val path: Path, override val message: String, val lineNumber: Int? = null) :
   RuntimeException(message)
