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
    * The RDF files that were read, in path order.
    */
   val files: List<Path>,
   val settings: RdfProjectSettings,
   val result: RdfImportResult
) {
   companion object {
      /**
       * Converts the RDF files the project names under [SourcesTypes.RDF].
       *
       * Null when the project has no RDF files: `taxi.conf` has no `@taxi/rdf` entry, or its glob matches no files.
       */
      fun of(project: TaxiPackageProject): RdfProjectImport? {
         val glob = project.additionalSources[SourcesTypes.RDF] ?: return null
         val projectRoot = requireNotNull(project.packageRootPath) {
            "The project ${project.name} names RDF files, but wasn't loaded from a taxi.conf file, so they can't be found"
         }
         // A recursive glob also matches directories, which aren't RDF files
         val files = PathGlob(projectRoot, glob).mapEachDirectoryEntry { it }.keys
            .filter { it.isRegularFile() }
            .sorted()
         if (files.isEmpty()) {
            return null
         }
         val settings = RdfProjectSettings.find(files)
         val result = RdfTaxiGenerator(settings.profile, previousLock = settings.lock)
            .generate(files.map { RdfSource.fromFile(it) })
         return RdfProjectImport(files, settings, result)
      }
   }
}
