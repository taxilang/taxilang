package lang.taxi.packages

import com.google.common.cache.Cache
import com.google.common.cache.CacheBuilder
import com.google.common.hash.Hashing
import lang.taxi.sources.SourceCode
import lang.taxi.utils.log
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.readText

/**
 * The folder at a project's root, next to taxi.conf, that Taxi keeps its own files in, such as the Taxi it converted
 * from the project's other files. It's never published, should be ignored by git, and can be deleted.
 */
const val PROJECT_TAXI_FOLDER = ".taxi"

/**
 * Keeps what each transpiler returned for a project, so files that haven't changed aren't converted again.
 *
 * There's one entry for each transpiler and project, and a new one replaces the last. An entry is used only when
 * its [key] is the same: the same Taxi version, the same project location and `additionalSources` entries, and
 * the same files with the same content.
 *
 * Entries are kept in memory, and, for a project loaded from disk, in the project's `.taxi/transpiled` folder,
 * next to its taxi.conf, so a new process (such as the next `taxi build`) uses them too. A dependency's are in
 * its own folder, in the local repository. Deleting the folder clears them. When it can't be written, such as
 * in a project on a read-only mount, entries are only kept in memory, and that's logged once for the project.
 * An entry on disk that can't be read, or that's for other files or another version of Taxi, is ignored.
 *
 * @param taxiVersion the version of Taxi. Every transpiler is released with Taxi, so a result kept by another
 * version isn't used. Null when it isn't known, and then nothing is kept on disk
 */
internal class TranspilerCache(private val taxiVersion: String?) {
   companion object {
      /**
       * The version of Taxi, from the properties file written when the compiler is built. Null when it can't be
       * read.
       */
      val TAXI_VERSION: String? by lazy {
         try {
            TranspilerCache::class.java.getResourceAsStream("taxi-version.properties")?.use { stream ->
               Properties().apply { load(stream) }.getProperty("version")
            }
         } catch (e: Exception) {
            log().warn("Couldn't read the version of Taxi, so converted files won't be kept on disk: ${e.message}")
            null
         }
      }

      /** Project folders that couldn't be written, and have been logged */
      private val unwritable: MutableSet<Path> = ConcurrentHashMap.newKeySet()

      /** The folder in [projectRoot] that converted files are kept in */
      fun folder(projectRoot: Path): Path = projectRoot.resolve(PROJECT_TAXI_FOLDER).resolve("transpiled")
   }

   /** One entry per transpiler per project: the project's taxi.conf file when it has one, otherwise its identifier */
   private data class EntryId(val transpilerClass: String, val project: Any)

   private data class Entry(val key: String, val result: TranspileResult)

   private val inMemory: Cache<EntryId, Entry> = CacheBuilder.newBuilder()
      .maximumSize(500)
      .build()

   /**
    * What a result depends on: the Taxi version, the transpiler, what the transpiler may use from the project
    * (where it is, its source directory, and the `additionalSources` entries the transpiler reads), and the name,
    * location and content of each of [files].
    * The content counts, not when a file was last changed, so a file saved unchanged gives the same key.
    */
   fun key(transpiler: SourceTranspiler, project: TaxiPackageProject, files: List<SourceCode>): String {
      val hasher = Hashing.sha256().newHasher()
      fun add(value: String?) {
         // Each value's length first, so values can't run into each other
         if (value == null) {
            hasher.putInt(-1)
         } else {
            hasher.putInt(value.length).putString(value, Charsets.UTF_8)
         }
      }
      add(taxiVersion)
      add(transpiler::class.java.name)
      add(project.packageRootPath?.toAbsolutePath()?.normalize()?.toString())
      add(project.sourceRoot)
      val entries = project.additionalSources.filterKeys { it in transpiler.sourcesTypes }.toSortedMap()
      hasher.putInt(entries.size)
      entries.forEach { (sourcesType, glob) ->
         add(sourcesType)
         add(glob)
      }
      hasher.putInt(files.size)
      files.forEach { file ->
         add(file.sourceName)
         add(file.path?.toString())
         add(file.language)
         add(file.content)
      }
      return hasher.hash().toString()
   }

   /**
    * The result kept for [key], or null when there's none. When [onDisk], one kept in the project's folder is
    * used too.
    */
   fun get(transpiler: SourceTranspiler, project: TaxiPackageProject, key: String, onDisk: Boolean): TranspileResult? {
      val id = entryId(transpiler, project)
      inMemory.getIfPresent(id)?.takeIf { it.key == key }?.let { return it.result }
      val root = projectRoot(project).takeIf { onDisk } ?: return null
      val file = entryFile(root, transpiler) ?: return null
      // Not following a link, which could lead outside the project
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null
      val result = try {
         TranspileResultFile.read(file.readText(), root, key)
      } catch (e: Exception) {
         log().debug("Converting again, as the stored conversion in $file can't be read: ${e.message ?: e::class.java.simpleName}")
         null
      } ?: return null
      log().debug("Using the stored conversion in $file")
      inMemory.put(id, Entry(key, result))
      return result
   }

   /**
    * Keeps [result] for [key], replacing what was kept for the transpiler and project. When [onDisk], it's also
    * written to the project's folder.
    */
   fun put(transpiler: SourceTranspiler, project: TaxiPackageProject, key: String, result: TranspileResult, onDisk: Boolean) {
      inMemory.put(entryId(transpiler, project), Entry(key, result))
      val root = projectRoot(project).takeIf { onDisk } ?: return
      val file = entryFile(root, transpiler) ?: return
      val content = try {
         TranspileResultFile.write(result, root, key)
      } catch (e: Exception) {
         // Such as a result naming a file outside the project
         log().debug("Not storing the conversion in $file: ${e.message ?: e::class.java.simpleName}")
         return
      }
      try {
         StateFiles.writeAtomically(file, content)
      } catch (e: Exception) {
         if (unwritable.add(root)) {
            log().info("What's converted from the files in $root won't be kept on disk, so a new process converts them again: ${file.parent} can't be written (${e.message ?: e::class.java.simpleName})")
         }
      }
   }

   private fun entryId(transpiler: SourceTranspiler, project: TaxiPackageProject) =
      EntryId(transpiler::class.java.name, project.taxiConfFile ?: project.identifier)

   /** The project's root, when it's on disk and the Taxi version is known */
   private fun projectRoot(project: TaxiPackageProject): Path? {
      if (taxiVersion == null) return null
      return project.packageRootPath?.toAbsolutePath()?.normalize()
   }

   /**
    * The file the transpiler's entry for the project is kept in. Null when the project's `.taxi` folder, or the
    * folder in it, is a link, which could lead outside the project.
    */
   private fun entryFile(root: Path, transpiler: SourceTranspiler): Path? {
      val folder = folder(root)
      if (Files.isSymbolicLink(folder.parent) || Files.isSymbolicLink(folder)) return null
      val name = transpiler::class.java.name.replace(Regex("[^A-Za-z0-9._$-]"), "_")
      return folder.resolve("$name.json")
   }
}
