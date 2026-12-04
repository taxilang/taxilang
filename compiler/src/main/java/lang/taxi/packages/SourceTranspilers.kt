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
import java.nio.file.Files
import java.nio.file.Path
import java.util.ServiceLoader
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name

/**
 * Runs the [SourceTranspiler]s on the classpath, converting a project's files in other formats to Taxi.
 */
object SourceTranspilers : SourceTranspilerRunner(
   ServiceLoader.load(SourceTranspiler::class.java, SourceTranspiler::class.java.classLoader).toList()
)

/**
 * Runs [transpilers] over a project's files in other formats (named under `additionalSources` in its `taxi.conf`).
 *
 * Each transpiler is given the files under every key it reads, in one call, and is skipped when there are none.
 * What it returns is kept in memory, and reused while the project and the content of the files are unchanged.
 * Only the latest result for each transpiler and project is kept.
 *
 * Use [SourceTranspilers], which runs the transpilers on the classpath.
 */
open class SourceTranspilerRunner(private val transpilers: List<SourceTranspiler>) {

   companion object {
      private const val TAXI_PREFIX = "@taxi/"

      /**
       * Keys under `@taxi/` that hold Taxi's own files, rather than files to convert.
       */
      private val notConverted = setOf(SourcesTypes.ORIGINAL_SOURCE, SourcesTypes.SOURCE_MAP)

      /**
       * The module whose transpiler reads each key, to say what's missing when it isn't on the classpath.
       */
      private val modulesByKey = mapOf(
         SourcesTypes.RDF to "rdf-to-taxi",
         SourcesTypes.AVRO to "avro-to-taxi",
         SourcesTypes.OPENAPI to "swagger2taxi",
         SourcesTypes.PROTOBUF to "protobuf-to-taxi",
         SourcesTypes.XSD to "xsd2taxi",
         SourcesTypes.WSDL to "soap-to-taxi"
      )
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
    * [files] is empty when there's nothing to convert, though settings files were found.
    */
   private data class FoundFiles(
      val files: List<SourceCode>,
      val warnings: List<CompilationMessage> = emptyList(),
      val settingsFiles: List<SourceCode> = emptyList()
   )

   private val cache: Cache<CacheKey, CachedResult> = CacheBuilder.newBuilder()
      .maximumSize(500)
      .build()

   /**
    * Converts the files of a project on disk. Each `additionalSources` glob is found relative to the directory
    * holding `taxi.conf`. The settings files a transpiler reads are found in the directories holding the matched
    * files, the directory each glob starts from (before any wildcard), and each directory above them up to the
    * project root.
    * A key whose glob matches no files is a warning.
    */
   fun transpile(project: TaxiPackageProject): TranspileResult {
      val projectRoot = project.packageRootPath
      return run(project) { transpiler ->
         if (projectRoot == null) FoundFiles(emptyList()) else readFiles(transpiler, project, projectRoot)
      }
   }

   /**
    * The files a project on disk holds for [sourcesType], as its transpiler is given them, for a caller that needs
    * more from them than the Taxi (such as `taxi build`, which records the names given to RDF terms).
    * Unlike [transpile], when the glob matches no files, this still gives the settings files.
    * Empty when the project wasn't loaded from disk, or doesn't name files of this type.
    */
   fun files(project: TaxiPackageProject, sourcesType: SourcesType): List<SourceCode> {
      val projectRoot = project.packageRootPath ?: return emptyList()
      val transpiler = transpilers.firstOrNull { sourcesType in it.sourcesTypes } ?: return emptyList()
      return readFiles(transpiler, project, projectRoot).let { it.files.ifEmpty { it.settingsFiles } }
   }

   /**
    * Converts the files of a project held as content, such as one sent to a server. [files] holds the files
    * under each `additionalSources` key, including any settings files the transpiler for that key reads.
    */
   fun transpile(project: TaxiPackageProject, files: Map<SourcesType, List<SourceCode>>): TranspileResult {
      return run(project) { transpiler ->
         FoundFiles(transpiler.sourcesTypes.flatMap { files[it].orEmpty() }.distinctBy { it.sourceName })
      }
   }

   private fun run(project: TaxiPackageProject, filesFor: (SourceTranspiler) -> FoundFiles): TranspileResult {
      val converted = transpilers.fold(TranspileResult.EMPTY) { result, transpiler ->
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
      return converted + TranspileResult(emptyList(), keysWithoutTranspiler(project))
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
      val directories = (matched.map { it.parent } + globs.values.map { PathGlob(root, it).fixedBaseDirectory })
         .flatMap { directory -> generateSequence(directory) { it.parent }.takeWhile { it.startsWith(root) } }
         .distinct()
         .filter { it.isDirectory() }
      val settingsFiles = directories
         .flatMap { directory -> Files.list(directory).use { entries -> entries.toList() } }
         .filter { it.isRegularFile() && transpiler.isSettingsFile(it.name) && it !in matched }
         .distinct()
         .sorted()
         .map { readFile(it) }
      if (matched.isEmpty()) {
         return FoundFiles(emptyList(), warnings, settingsFiles)
      }
      return FoundFiles(matched.map { readFile(it) } + settingsFiles, warnings, settingsFiles)
   }

   /**
    * Reads a file, without the byte order mark some editors put at the start, which the transpilers' parsers reject.
    */
   private fun readFile(path: Path): SourceCode {
      val source = SourceCode.from(path)
      return source.copy(content = source.content.removePrefix("\uFEFF"))
   }

   /**
    * An error for each `@taxi/` key the project names that no transpiler here reads.
    * Keys with another prefix belong to whatever runs the project (such as Orbital), so they're left alone.
    */
   private fun keysWithoutTranspiler(project: TaxiPackageProject): List<CompilationMessage> {
      val readKeys = transpilers.flatMap { it.sourcesTypes }.toSet()
      return project.additionalSources.keys
         .filter { it.startsWith(TAXI_PREFIX) && it !in notConverted && it !in readKeys }
         .sorted()
         .map { key ->
            val module = modulesByKey[key]
            val message = if (module != null) {
               "taxi.conf names $key files, but nothing here can convert them. The $module module, which converts them, isn't on the classpath."
            } else {
               "taxi.conf names $key files, but $key isn't a kind of source Taxi knows. Known kinds are ${modulesByKey.keys.joinToString(", ")}."
            }
            projectMessage(project, message)
         }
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
