package lang.taxi.generators.rdf

import lang.taxi.packages.SourceTranspiler
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.sources.SourceCode
import lang.taxi.types.SourceNames
import java.nio.file.Path

/**
 * Transpiles the RDF files a project names under `@taxi/rdf` (see [RdfProjectImport]) whenever the project's
 * sources are loaded, so they compile with the rest of the project.
 *
 * Each generated source is named `GeneratedFromRdf_<n>.taxi`, in the project's source directory. The declarations
 * of the annotations the generated Taxi uses come with them, named [RdfAnnotations.SOURCE_NAME].
 *
 * Nothing is written to disk. `taxi build` also shows the terms that need a decision, and updates the lock file.
 */
class RdfTranspiler : SourceTranspiler {
   override fun transpile(project: TaxiPackageProject): List<SourceCode> {
      val import = RdfProjectImport.of(project)
      if (import == null || import.files.isEmpty()) {
         return emptyList()
      }
      // Set when the project names RDF files, as they're found relative to it
      val sourceRoot = project.sourceRootPath!!
      return import.result.taxi.mapIndexed { index, taxi ->
         SourceCode(generatedSourceName(sourceRoot, index), taxi)
      } + SourceCode(RdfAnnotations.SOURCE_NAME, RdfAnnotations.taxi)
   }

   companion object {
      /** The name of the [index]th source converted from a project's RDF files, whose source directory is [sourceRoot] */
      fun generatedSourceName(sourceRoot: Path, index: Int): String =
         SourceNames.normalize(sourceRoot.resolve("GeneratedFromRdf_$index.taxi").normalize().toUri())
   }
}
