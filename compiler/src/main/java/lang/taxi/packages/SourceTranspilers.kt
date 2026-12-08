package lang.taxi.packages

import com.google.common.cache.Cache
import com.google.common.cache.CacheBuilder
import com.google.common.hash.Hashing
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
 * Runs the [SourceTranspiler]s on the classpath, converting a project's files in other formats to Taxi.
 */
object SourceTranspilers : SourceTranspilerRunner(
   ServiceLoader.load(SourceTranspiler::class.java, SourceTranspiler::class.java.classLoader).toList()
)

/**
 * Runs [transpilers] over a project's files in other formats (named under `additionalSources` in its `taxi.conf`).
 *
 * Each transpiler is given the files under every key it reads, with its settings files, in one call. It's skipped
 * when there are neither. Entries no transpiler reads are left alone: they're for something else, such as Orbital.
 * What it returns is kept in memory, and reused while the project and the content of the files are unchanged.
 * Only the latest result for each transpiler and project is kept.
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
    * The files to give a transpiler, and any warnings about finding them.
    */
   private data class FoundFiles(
      val files: List<SourceCode>,
      val warnings: List<CompilationMessage> = emptyList()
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
    * holding `taxi.conf`. Each transpiler is also given whichever of its settings files exist: those named
    * [SourceTranspiler.settingsFileNames] in the directory each glob starts from (before any wildcard), and the one
    * beside each matched file, ending [SourceTranspiler.settingsFileSuffix].
    * A key whose glob matches no files is a warning. Its transpiler is still given any settings files found.
    */
   fun transpile(project: TaxiPackageProject): TranspileResult {
      val projectRoot = project.packageRootPath
      return run(project) { transpiler ->
         if (projectRoot == null) FoundFiles(emptyList()) else readFiles(transpiler, project, projectRoot)
      }
   }

   /**
    * Converts the files of a project held as content, such as one sent to a server. [files] holds the files
    * under each `additionalSources` key, including any settings files the transpiler for that key declares.
    */
   fun transpile(project: TaxiPackageProject, files: Map<SourcesType, List<SourceCode>>): TranspileResult {
      return run(project) { transpiler ->
         FoundFiles(transpiler.sourcesTypes.flatMap { files[it].orEmpty() }.distinctBy { it.sourceName })
      }
   }

   private fun run(project: TaxiPackageProject, filesFor: (SourceTranspiler) -> FoundFiles): TranspileResult {
      return transpilers.fold(TranspileResult.EMPTY) { result, transpiler ->
         val found = try {
            filesFor(transpiler)
         } catch (e: Exception) {
            val message = "Couldn't read the ${keysOf(transpiler, project)} files in ${project.identifier.id}: ${reason(e)}"
            log().warn(message, e)
            return@fold result + TranspileResult(emptyList(), listOf(projectMessage(project, message)))
         }
         val withWarnings = result + TranspileResult(emptyList(), found.warnings)
         if (found.files.isEmpty()) withWarnings else withWarnings + transpileCached(transpiler, project, found.files)
      }
   }

   private fun transpileCached(
      transpiler: SourceTranspiler,
      project: TaxiPackageProject,
      files: List<SourceCode>
   ): TranspileResult {
      val key = CacheKey(transpiler::class.java.name, project.taxiConfFile ?: project.identifier)
      val fingerprint = Fingerprint(
         project,
         files.map { it.sourceName to Hashing.sha256().hashString(it.content, Charsets.UTF_8).toString() }
      )
      cache.getIfPresent(key)?.takeIf { it.fingerprint == fingerprint }?.let { return it.result }
      val result = try {
         transpiler.transpile(project, files)
      } catch (e: Exception) {
         // Not cached, so the next load tries again
         val message = "Couldn't convert the ${keysOf(transpiler, project)} files in ${project.identifier.id}: ${reason(e)}"
         log().warn(message, e)
         return TranspileResult(emptyList(), listOf(projectMessage(project, message)))
      }
      // Replaces the result for any earlier version of the files
      cache.put(key, CachedResult(fingerprint, result))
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
    * The files [transpiler] reads from a project on disk: those its keys' globs match, then its settings files.
    */
   private fun readFiles(transpiler: SourceTranspiler, project: TaxiPackageProject, projectRoot: Path): FoundFiles {
      val root = projectRoot.toAbsolutePath().normalize()
      val globs = project.additionalSources.filterKeys { it in transpiler.sourcesTypes }
      val matchedByKey = globs.mapValues { (_, glob) ->
         // A recursive glob also matches directories
         PathGlob(root, glob).mapEachDirectoryEntry { it }.keys.filter { it.isRegularFile() }
      }
      val warnings = matchedByKey.filterValues { it.isEmpty() }.keys.map { key ->
         projectMessage(project, "taxi.conf names $key files (${globs.getValue(key)}), but none were found.", Severity.WARNING)
      }
      val matched = matchedByKey.values.flatten().distinct().sorted()
      val forEntries = globs.values.flatMap { glob ->
         val directory = PathGlob(root, glob).fixedBaseDirectory
         transpiler.settingsFileNames.map { directory.resolve(it) }
      }
      val besideFiles = transpiler.settingsFileSuffix?.let { suffix ->
         matched.map { it.resolveSibling(it.nameWithoutExtension + suffix) }
      }.orEmpty()
      val settingsFiles = (forEntries + besideFiles)
         .map { it.normalize() }
         .filter { it.isRegularFile() && it !in matched }
         .distinct()
         .sorted()
         .map { readFile(it) }
      return FoundFiles(matched.map { readFile(it) } + settingsFiles, warnings)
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
