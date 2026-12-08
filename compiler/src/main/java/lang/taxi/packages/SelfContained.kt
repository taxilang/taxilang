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
import com.typesafe.config.ConfigResolver
import com.typesafe.config.ConfigValue
import com.typesafe.config.ConfigValueFactory
import lang.taxi.CompilationMessage
import lang.taxi.ErrorCodes
import lang.taxi.messages.Severity
import lang.taxi.sources.SourceCode
import lang.taxi.types.SourceNames
import java.io.File
import java.net.URL
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText

/**
 * Why a self-contained load refuses something, said at the end of each of its errors.
 */
private const val SELF_CONTAINED =
   "A published package must be self-contained: it can only use its own files and the packages it depends on."

/**
 * An error from a self-contained load, placed in the file that reaches for something outside the package.
 */
internal fun notSelfContained(sourceName: String?, line: Int, problem: String, whatToDo: String): CompilationMessage =
   CompilationMessage(line, 0, "$problem $SELF_CONTAINED $whatToDo", sourceName, Severity.ERROR, ErrorCodes.NOT_SELF_CONTAINED.errorCode)

/**
 * Reads the HOCON files Taxi evaluates when it loads a project: `taxi.conf`, and the settings files transpilers
 * declare (see [SourceTranspiler.settingsFileNames]). Both follow the same rules.
 */
internal object HoconFiles {

   /** A HOCON file, read. [config] is null when it couldn't be read, and [messages] say why */
   data class Read(val config: Config?, val messages: List<CompilationMessage>)

   /**
    * Reads [file], which messages call [name].
    *
    * Normally it's read as Typesafe Config reads any file: an `include` is read (relative to the file, when it's on
    * disk), and a `${...}` that doesn't name a key in the file is read from system properties and environment
    * variables. A `${...}` that can't be resolved is an error.
    *
    * When [selfContained], neither is read: an `include` adds nothing, and a `${...}` that doesn't name a key in the
    * file is an empty string. Each is an error, placed in the file.
    */
   fun read(file: SourceCode, name: String, selfContained: Boolean): Read {
      return if (selfContained) readSelfContained(file, name) else readNormally(file, name)
   }

   private fun readNormally(file: SourceCode, name: String): Read {
      return try {
         val path = file.path
         val parsed = if (path != null) {
            ConfigFactory.parseFile(path.toFile(), ConfigParseOptions.defaults().setAllowMissing(false))
         } else {
            ConfigFactory.parseString(file.content, ConfigParseOptions.defaults().setOriginDescription(name))
         }
         Read(parsed.resolve(), emptyList())
      } catch (e: ConfigException) {
         Read(null, listOf(unreadable(file, name, e)))
      }
   }

   private fun readSelfContained(file: SourceCode, name: String): Read {
      val includes = mutableListOf<String>()
      val lookups = mutableListOf<String>()
      val parseOptions = ConfigParseOptions.defaults()
         .setOriginDescription(name)
         .setIncluder(IncludesNothing(includes))
      val resolveOptions = ConfigResolveOptions.noSystem().appendResolver(ReadsNothing(lookups))
      val config = try {
         ConfigFactory.parseString(file.content, parseOptions).resolve(resolveOptions)
      } catch (e: ConfigException) {
         null.also {
            // A substitution read as an empty string can make the file unreadable. Then the substitution is the problem
            if (lookups.isEmpty()) return Read(null, listOf(unreadable(file, name, e)))
         }
      }
      val includeLines = linesStartingWith(file.content, "include")
      val messages = includes.mapIndexed { index, what ->
         notSelfContained(
            file.sourceName, includeLines.getOrElse(index) { 1 },
            "$name includes $what.",
            "Copy the settings it needs into $name."
         )
      } + lookups.distinct().map { key ->
         notSelfContained(
            file.sourceName, lineOfSubstitution(file.content, key),
            "$name reads `$key` from the environment.",
            "Write the value into $name instead. Keep credentials in ~/.taxi/taxi.conf, which is never part of a package."
         )
      }
      return Read(config, messages.sortedBy { it.line })
   }

   private fun unreadable(file: SourceCode, name: String, e: ConfigException): CompilationMessage {
      val line = e.origin()?.lineNumber()?.takeIf { it > 0 } ?: 1
      // The message starts with where the problem is, which the message's position already says
      val reason = e.message.orEmpty().replace(Regex("""^.*?: \d+: """), "")
      return CompilationMessage(line, 0, "Can't read $name: $reason", file.sourceName, Severity.ERROR)
   }

   /** Records what's included, and includes nothing */
   private class IncludesNothing(private val includes: MutableList<String>) :
      ConfigIncluder, ConfigIncluderFile, ConfigIncluderURL, ConfigIncluderClasspath {
      private fun record(what: String): ConfigObject {
         includes += what
         return ConfigFactory.empty().root()
      }

      override fun withFallback(fallback: ConfigIncluder): ConfigIncluder = this
      override fun include(context: ConfigIncludeContext, what: String): ConfigObject = record("\"$what\"")
      override fun includeFile(context: ConfigIncludeContext, what: File): ConfigObject = record("file(\"$what\")")
      override fun includeURL(context: ConfigIncludeContext, what: URL): ConfigObject = record("url(\"$what\")")
      override fun includeResources(context: ConfigIncludeContext, what: String): ConfigObject = record("classpath(\"$what\")")
   }

   /**
    * Asked for each `${...}` that doesn't name a key in the file, which would otherwise be read from the environment.
    * Records the key, and gives an empty string.
    */
   private class ReadsNothing(private val lookups: MutableList<String>) : ConfigResolver {
      override fun lookup(path: String): ConfigValue {
         lookups += path
         return ConfigValueFactory.fromAnyRef("")
      }

      override fun withFallback(fallback: ConfigResolver): ConfigResolver = this
   }

   /** The line number of each line of [content] that starts with [word], in order */
   private fun linesStartingWith(content: String, word: String): List<Int> =
      content.lines().mapIndexedNotNull { index, line -> if (line.trimStart().startsWith(word)) index + 1 else null }

   /** The line number of the first `${key}` or `${?key}` in [content], or 1 when it can't be found */
   private fun lineOfSubstitution(content: String, key: String): Int {
      val substitution = Regex("""\$\{\??\s*"?${Regex.escape(key)}"?\s*}""")
      return content.lines().indexOfFirst { substitution.containsMatchIn(it) }.let { if (it < 0) 1 else it + 1 }
   }
}

/**
 * A package's directory, as a self-contained load sees it: a file is in the package when it's in the directory,
 * after following `..` and symbolic links.
 */
internal class PackageBoundary(private val project: TaxiPackageProject, packageRoot: Path) {
   private val root: Path = realPath(packageRoot)

   /** True when [path] is in the package, following symbolic links */
   fun contains(path: Path): Boolean = realPath(path).startsWith(root)

   /**
    * An error, placed in [file] itself, when it's a symbolic link to something outside the package (or in a directory
    * that is). Null when it's in the package.
    */
   fun checkFile(file: Path): CompilationMessage? {
      if (contains(file)) return null
      return notSelfContained(
         SourceNames.normalize(file.toUri()),
         1,
         "${project.nameInProject(file)} is a link to ${realPath(file)}, which is outside the package.",
         "Put the file itself in the package."
      )
   }

   /**
    * An error, placed in taxi.conf, when the directory [setting] names is outside the package. [value] is the
    * setting as taxi.conf writes it. Null when it's in the package.
    */
   fun checkDirectory(directory: Path, setting: String, value: String): CompilationMessage? {
      if (contains(directory)) return null
      return inTaxiConf(
         setting,
         "taxi.conf's $setting (\"$value\") is ${realPath(directory)}, which is outside the package.",
         "Move the files into the package, and change $setting to match."
      )
   }

   /**
    * An error, placed in taxi.conf, when the `additionalSources` entry [key] reaches outside the package: [glob] is an
    * absolute path, has a `..` in it, or starts from a directory outside the package. Null when it doesn't.
    */
   fun checkGlob(key: SourcesType, glob: GlobPattern, startsFrom: Path): CompilationMessage? {
      val parts = glob.split('/', '\\')
      val absolute = glob.startsWith("/") || glob.startsWith("\\") || Regex("^[A-Za-z]:").containsMatchIn(glob)
      if (!absolute && ".." !in parts && contains(startsFrom)) return null
      return inTaxiConf(
         key,
         "taxi.conf names $key files with \"$glob\", which reaches outside the package.",
         "Move the files into the package, and name them with a path from the directory taxi.conf is in."
      )
   }

   private fun inTaxiConf(mentioning: String, problem: String, whatToDo: String): CompilationMessage {
      val taxiConf = project.taxiConfFile
      val line = taxiConf?.takeIf { it.exists() }?.readText()?.lines()?.indexOfFirst { it.contains(mentioning) }
         ?.takeIf { it >= 0 }?.plus(1) ?: 1
      return notSelfContained(taxiConf?.let { SourceNames.normalize(it.toUri()) }, line, problem, whatToDo)
   }

   companion object {
      /**
       * [path] with `..` and symbolic links followed, as far as it exists. The part that doesn't exist is added as it is.
       */
      fun realPath(path: Path): Path {
         val absolute = path.toAbsolutePath().normalize()
         var existing: Path? = absolute
         while (existing != null && !existing.exists()) {
            existing = existing.parent
         }
         if (existing == null) return absolute
         return existing.toRealPath().resolve(existing.relativize(absolute)).normalize()
      }
   }
}
