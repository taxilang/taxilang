package lang.taxi.packages

import com.google.common.cache.Cache
import com.google.common.cache.CacheBuilder
import com.google.common.hash.Hashing
import com.typesafe.config.ConfigRenderOptions
import lang.taxi.CompilationMessage
import lang.taxi.messages.Severity
import lang.taxi.sources.SourceCode
import lang.taxi.types.SourceNames
import lang.taxi.utils.PathGlob
import lang.taxi.utils.log
import java.nio.file.Path
import java.util.ServiceLoader
import kotlin.io.path.isRegularFile
import kotlin.io.path.nameWithoutExtension

/**
 * How a settings file is given to a transpiler once it's read: as JSON, which has no `include` or `${...}`.
 */
private val SETTINGS_AS_READ: ConfigRenderOptions = ConfigRenderOptions.concise().setFormatted(true)

/**
 * Runs the [SourceTranspiler]s on the classpath, converting a project's files in other formats to Taxi.
 */
object SourceTranspilers : SourceTranspilerRunner(
   ServiceLoader.load(SourceTranspiler::class.java, SourceTranspiler::class.java.classLoader).toList()
)

/**
 * Runs [transpilers] over a project's files in other formats (named under `additionalSources` in its `taxi.conf`).
 *
 * Each transpiler is given the files under every key it reads, with its settings files and state files, in one call.
 * It's skipped when there are none. Entries no transpiler reads are left alone: they're for something else, such as
 * Orbital. Settings files are read here, by the rules `taxi.conf` follows (see [HoconFiles]), and given to the
 * transpiler already read. In a normal load of the project's own files, a settings file that can't be read is given to
 * the transpiler as it is, and the transpiler says what's wrong with it. In a self-contained load, or for a
 * dependency, it's an error on that file, as is one that reaches outside the package, and its transpiler isn't run.
 *
 * What a transpiler returns is kept in memory, and reused while the project and the content of the files are
 * unchanged. Only the latest result for each transpiler and project is kept. A self-contained load neither uses nor
 * keeps it.
 *
 * Use [SourceTranspilers], which runs the transpilers on the classpath.
 */
open class SourceTranspilerRunner(val transpilers: List<SourceTranspiler>) {
   init {
      // Each entry is converted by one transpiler, so two can't read the same key
      transpilers.flatMap { transpiler -> transpiler.sourcesTypes.map { it to transpiler } }
         .groupBy({ it.first }, { it.second::class.java.name })
         .filterValues { it.size > 1 }
         .forEach { (key, readers) ->
            error("More than one transpiler reads $key from additionalSources: ${readers.joinToString(" and ")}. Only one of them can be on the classpath.")
         }
   }

   /**
    * One entry per transpiler per project: the project's taxi.conf file when it has one, otherwise its identifier.
    */
   private data class CacheKey(val transpilerClass: String, val project: Any)

   /**
    * What's needed to know a transpiler's earlier result is still right: everything it may read from the project,
    * and the name and content of each file it's given.
    * The version of the transpiler's module isn't part of it, as it can't change while the process runs.
    */
   private data class Fingerprint(val project: TaxiPackageProject, val fileHashes: List<Pair<String, String>>)

   private data class CachedResult(val fingerprint: Fingerprint, val result: TranspileResult)

   /**
    * The files to give a transpiler, and any messages about finding and reading them. When one is an error, the
    * transpiler isn't run.
    */
   private data class FoundFiles(
      val files: List<SourceCode>,
      val messages: List<CompilationMessage> = emptyList()
   )

   /**
    * Each transpiler's latest result for each project, reused while the project and the files it's given are
    * unchanged.
    *
    * Known gap: the WSDL and XSD converters also read files their files import, from disk. A change to an imported
    * file that the project's pattern doesn't match isn't noticed, so the old result is used until something
    * else changes.
    */
   private val cache: Cache<CacheKey, CachedResult> = CacheBuilder.newBuilder()
      .maximumSize(500)
      .build()

   /**
    * Converts the files of a project on disk. Each `additionalSources` glob is found relative to the directory
    * holding `taxi.conf`. Each transpiler is also given whichever of its settings files and state files exist: those
    * named [SourceTranspiler.settingsFileNames] and [SourceTranspiler.stateFileNames] in the directory each glob
    * starts from (before any wildcard), and the one beside each matched file, ending
    * [SourceTranspiler.settingsFileSuffix].
    * A key whose glob matches no files is a warning. Its transpiler is still given any settings files found.
    *
    * When [selfContained], the project may only use its own files: a glob that reaches outside the project's
    * directory, a file that's a link to one outside it, and a settings file that reads the environment or includes
    * another file are each an error, and aren't read. The cache isn't used.
    *
    * When [dependency], the project is a package someone else wrote: its settings files are read as in a self-contained
    * load, never reading the environment or an `include`, whatever [selfContained] is.
    */
   fun transpile(project: TaxiPackageProject, selfContained: Boolean = false, dependency: Boolean = false): TranspileResult {
      val projectRoot = project.packageRootPath
      val boundary = if (selfContained && projectRoot != null) PackageBoundary(project, projectRoot) else null
      return run(project, useCache = !selfContained) { transpiler ->
         if (projectRoot == null) FoundFiles(emptyList()) else readFiles(transpiler, project, projectRoot, boundary, readSelfContained = selfContained || dependency)
      }
   }

   /**
    * Converts the files of a project held as content, such as one sent to a server. [files] holds the files
    * under each `additionalSources` key, including any settings files and state files the transpiler for that key
    * declares.
    */
   fun transpile(project: TaxiPackageProject, files: Map<SourcesType, List<SourceCode>>): TranspileResult {
      return run(project, useCache = true) { transpiler ->
         readSettings(transpiler, project, transpiler.sourcesTypes.flatMap { files[it].orEmpty() }.distinctBy { it.sourceName }, selfContained = false)
      }
   }

   private fun run(project: TaxiPackageProject, useCache: Boolean, filesFor: (SourceTranspiler) -> FoundFiles): TranspileResult {
      return transpilers.fold(TranspileResult.EMPTY) { result, transpiler ->
         val found = try {
            filesFor(transpiler)
         } catch (e: Exception) {
            val message = "Couldn't read the ${keysOf(transpiler, project)} files in ${project.identifier.id}: ${reason(e)}"
            log().warn(message, e)
            return@fold result + TranspileResult(emptyList(), listOf(projectMessage(project, message)))
         }
         val withMessages = result + TranspileResult(emptyList(), found.messages)
         val cantRun = found.files.isEmpty() || found.messages.any { it.severity == Severity.ERROR }
         if (cantRun) withMessages else withMessages + transpileCached(transpiler, project, found.files, useCache)
      }
   }

   private fun transpileCached(
      transpiler: SourceTranspiler,
      project: TaxiPackageProject,
      files: List<SourceCode>,
      useCache: Boolean
   ): TranspileResult {
      val key = CacheKey(transpiler::class.java.name, project.taxiConfFile ?: project.identifier)
      val fingerprint = Fingerprint(
         project,
         files.map { it.sourceName to Hashing.sha256().hashString(it.content, Charsets.UTF_8).toString() }
      )
      if (useCache) {
         cache.getIfPresent(key)?.takeIf { it.fingerprint == fingerprint }?.let { return it.result }
      }
      val result = try {
         transpiler.transpile(project, files)
      } catch (e: Exception) {
         // Not cached, so the next load tries again
         val message = "Couldn't convert the ${keysOf(transpiler, project)} files in ${project.identifier.id}: ${reason(e)}"
         log().warn(message, e)
         return TranspileResult(emptyList(), listOf(projectMessage(project, message)))
      }
      if (useCache) {
         // Replaces the result for any earlier version of the files
         cache.put(key, CachedResult(fingerprint, result))
      }
      return result
   }

   /**
    * The keys [transpiler] reads that the project names, for messages.
    */
   private fun keysOf(transpiler: SourceTranspiler, project: TaxiPackageProject): String {
      return project.additionalSources.keys.filter { it in transpiler.sourcesTypes }
         .ifEmpty { transpiler.sourcesTypes.take(1) }
         .joinToString(", ")
   }

   private fun reason(e: Exception): String = e.message ?: e::class.java.simpleName

   /**
    * The files [transpiler] reads from a project on disk: those its keys' globs match, then its settings files and
    * state files. With a [boundary], only those in the project's directory. When [readSelfContained], settings files
    * are read as in a self-contained load.
    */
   private fun readFiles(
      transpiler: SourceTranspiler,
      project: TaxiPackageProject,
      projectRoot: Path,
      boundary: PackageBoundary?,
      readSelfContained: Boolean
   ): FoundFiles {
      val root = projectRoot.toAbsolutePath().normalize()
      val messages = mutableListOf<CompilationMessage>()
      val globs = project.additionalSources.filterKeys { it in transpiler.sourcesTypes }
         .filter { (key, glob) ->
            val problem = boundary?.checkGlob(key, glob, PathGlob(root, glob).fixedBaseDirectory)
            problem?.let { messages += it }
            problem == null
         }
      val matchedByKey = globs.mapValues { (_, glob) ->
         // A recursive glob also matches directories
         PathGlob(root, glob).mapEachDirectoryEntry { it }.keys.filter { it.isRegularFile() }
      }
      messages += matchedByKey.filterValues { it.isEmpty() }.keys.map { key ->
         projectMessage(project, "taxi.conf names $key files (${globs.getValue(key)}), but none were found.", Severity.WARNING)
      }
      val matched = matchedByKey.values.flatten().distinct().sorted()
      val forEntries = globs.values.flatMap { glob ->
         val directory = PathGlob(root, glob).fixedBaseDirectory
         (transpiler.settingsFileNames + transpiler.stateFileNames).map { directory.resolve(it) }
      }
      val besideFiles = transpiler.settingsFileSuffix?.let { suffix ->
         matched.map { it.resolveSibling(it.nameWithoutExtension + suffix) }
      }.orEmpty()
      val settingsAndStateFiles = (forEntries + besideFiles)
         .map { it.normalize() }
         .filter { it.isRegularFile() && it !in matched }
         .distinct()
         .sorted()
      val inProject = (matched + settingsAndStateFiles).filter { file ->
         val problem = boundary?.checkFile(file)
         problem?.let { messages += it }
         problem == null
      }
      val read = readSettings(transpiler, project, inProject.map { readFile(it) }, readSelfContained)
      return read.copy(messages = messages + read.messages)
   }

   /**
    * [files], with each of [transpiler]'s settings files among them read (see [HoconFiles]) and given as the settings
    * it holds. A settings file that can't be read is given as it is in a normal load, so its transpiler reports on it.
    * When [selfContained], it's left out, with a message saying why, as is one that reaches outside the package.
    */
   private fun readSettings(
      transpiler: SourceTranspiler,
      project: TaxiPackageProject,
      files: List<SourceCode>,
      selfContained: Boolean
   ): FoundFiles {
      val messages = mutableListOf<CompilationMessage>()
      val read = files.mapNotNull { file ->
         // A state file is given as it is on disk, even when its name ends as a settings file's does
         if (transpiler.isStateFile(file.fileName) || !transpiler.isSettingsFile(file.fileName)) return@mapNotNull file
         val settings = HoconFiles.read(file, project.nameInProject(file), selfContained)
         if (settings.config == null && !selfContained) return@mapNotNull file
         messages += settings.messages
         settings.config?.let { config -> file.copy(content = config.root().render(SETTINGS_AS_READ)) }
      }
      return FoundFiles(read, messages)
   }

   /**
    * Reads a file, without the byte order mark some editors put at the start, which the transpilers' parsers reject.
    */
   private fun readFile(path: Path): SourceCode {
      val source = SourceCode.from(path)
      return source.copy(content = source.content.removePrefix("\uFEFF"))
   }

   /**
    * A message about the project as a whole, placed at the start of its taxi.conf.
    */
   private fun projectMessage(
      project: TaxiPackageProject,
      message: String,
      severity: Severity = Severity.ERROR
   ): CompilationMessage {
      val sourceName = project.taxiConfFile?.let { SourceNames.normalize(it.toUri()) }
      return CompilationMessage(1, 0, message, sourceName, severity)
   }
}
