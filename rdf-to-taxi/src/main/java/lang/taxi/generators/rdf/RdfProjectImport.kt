package lang.taxi.generators.rdf

import lang.taxi.packages.SourcesTypes
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.utils.PathGlob
import java.nio.file.Path
import kotlin.io.path.isRegularFile

/**
 * The RDF files stored in a Taxi project, converted to Taxi.
 *
 * A project names its RDF files in `taxi.conf`: the `@taxi/rdf` entry of `additionalSources` is a glob,
 * relative to the directory holding `taxi.conf`. Each file's RDF syntax comes from its extension
 * (see [RdfSource.formatOf]).
 * All the files are converted in one run, because ontologies refer to each other across files.
 * The import profile and lock file are found as [RdfProjectSettings] describes.
 */
data class RdfProjectImport(
   /**
    * The RDF files that were read, in path order. Empty when the glob matches no files, but a lock file records
    * names from an earlier build: every name it records is then reported as removed in [RdfImportResult.changes].
    */
   val files: List<Path>,
   val settings: RdfProjectSettings,
   val result: RdfImportResult
) {
   companion object {
      /** The import [reusing] was given, and the project (its root, and its RDF glob) it was made for */
      private val reused = ThreadLocal<Pair<Pair<Path, String>, RdfProjectImport>?>()

      /**
       * Runs [block] with [import], made by [of] for [project], used in place of converting the project's RDF files
       * again, eg: when the project's sources are loaded to compile them.
       * Only [of] on this thread, for the same project, uses it. Other projects (such as dependencies) are converted
       * as usual.
       */
      fun <T> reusing(project: TaxiPackageProject, import: RdfProjectImport, block: () -> T): T {
         val key = key(project) ?: return block()
         val previous = reused.get()
         reused.set(key to import)
         try {
            return block()
         } finally {
            if (previous == null) reused.remove() else reused.set(previous)
         }
      }

      /** Identifies a project's RDF files: the directory holding its taxi.conf, and its `@taxi/rdf` glob */
      private fun key(project: TaxiPackageProject): Pair<Path, String>? {
         val glob = project.additionalSources[SourcesTypes.RDF] ?: return null
         val projectRoot = project.packageRootPath ?: return null
         return projectRoot.toAbsolutePath().normalize() to glob
      }

      /**
       * Converts the RDF files the project names under [SourcesTypes.RDF].
       *
       * Null when there's nothing to convert or check: `taxi.conf` has no `@taxi/rdf` entry, or its glob matches
       * no files and there's no lock file.
       *
       * @throws RdfImportException when the files can't be converted, or the project names files outside its
       *   directory (see [ProjectPaths])
       */
      fun of(project: TaxiPackageProject): RdfProjectImport? {
         val glob = project.additionalSources[SourcesTypes.RDF] ?: return null
         reused.get()?.let { (key, import) -> if (key == key(project)) return import }
         val projectRoot = requireNotNull(project.packageRootPath) {
            "The project ${project.name} names RDF files, but wasn't loaded from a taxi.conf file, so they can't be found"
         }
         val rdfFiles = PathGlob(projectRoot, glob)
         // Checked before any file is read: see ProjectPaths
         ProjectPaths.requireGlobInProject(SourcesTypes.RDF, rdfFiles)
         // A recursive glob also matches directories, which aren't RDF files
         val files = rdfFiles.mapEachDirectoryEntry { it }.keys
            .filter { it.isRegularFile() }
            .sorted()
         files.forEach { file -> ProjectPaths.requireInProject(file, projectRoot) { "The RDF file $it (a symbolic link)" } }
         val settings = RdfProjectSettings.find(rdfFiles)
         if (files.isEmpty() && settings.lock == null) {
            return null
         }
         val result = RdfTaxiGenerator(settings.profile, previousLock = settings.lock)
            .generate(files.map { RdfSource.fromFile(it) })
         return RdfProjectImport(files, settings, result)
      }
   }
}
