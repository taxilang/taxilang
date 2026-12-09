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
    * user's own files are read with [readUsersOwnConfig].
    *
    * When [selfContained], the project's taxi.conf is read as a published package's is: its `include`s add nothing too,
    * and a `${...}` that doesn't name a key in the file is an empty string. [TaxiSourcesLoader.loadSelfContained]
    * reports each as an error. When it's a link to a file outside its directory, it isn't read, and
    * [MalformedTaxiConfFileException] is thrown. Only `repositories` and `credentials` are taken from the user's own
    * files, which are read as usual: anything else the package's taxi.conf leaves out takes its default, as it does
    * where the package is loaded without them, such as taxihub.
    */
   fun load(selfContained: Boolean = false): TaxiPackageProject {

      log().debug("Searching for config files at ${pathsToSearch.joinToString(" , ")}")
      val pathsToLoad = pathsToSearch.filter { it.toFile().exists() }

      val read: Map<Path, Config> = pathsToLoad
         .associateWith { path ->
            log().debug("Reading config at $path")
            val config = try {
               if (path != taxiConfFilePath) {
                  val usersOwn = readUsersOwnConfig(path)
                  if (selfContained) {
                     usersOwn.withOnlyPath("repositories").withFallback(usersOwn.withOnlyPath("credentials"))
                  } else {
                     usersOwn
                  }
               } else if (selfContained) {
                  // A link to a file outside the package isn't read
                  if (isLinkOutsideItsDirectory(path)) {
                     throw MalformedTaxiConfFileException(path, linkOutsideThePackage("taxi.conf"), 1)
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
         }
      val config = (read.values + ConfigFactory.load()).reduceRight(Config::withFallback)

      val loaded: TaxiPackageProject = try {
         config.extract()
      } catch (e: ConfigException.NotResolved) {
         val (file, message) = unreadSubstitution(e, taxiConfFilePath, read)
         throw MalformedTaxiConfFileException(file ?: taxiConfFilePath ?: pathsToLoad.first(), message)
      } catch (e: ConfigException) {
         throw MalformedTaxiConfFileException(
            // A file read from its content, as taxi.conf is in a self-contained load, has no URL
            e.origin()?.url()?.toURI()?.toPath() ?: taxiConfFilePath ?: pathsToLoad.first(),
            e.message ?: e::class.simpleName!!,
            lineNumber = e.origin()?.lineNumber()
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
