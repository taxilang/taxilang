package lang.taxi.generators.rdf

import lang.taxi.packages.SourceTranspiler
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.sources.SourceCode
import lang.taxi.types.SourceNames
import lang.taxi.utils.log

/**
 * Transpiles the RDF files a project names under `@taxi/rdf` (see [RdfProjectImport]) whenever the project's
 * sources are loaded, so they compile with the rest of the project.
 *
 * Each generated source is named `GeneratedFromRdf_<n>.taxi`, in the project's source directory, though no such
 * file is written. The declarations of the annotations the generated Taxi uses come with them, named
 * [RdfAnnotations.SOURCE_NAME].
 *
 * Terms that need a decision in the import profile are logged as a warning, not treated as a failure.
 */
class RdfTranspiler : SourceTranspiler {
   override fun transpile(project: TaxiPackageProject): List<SourceCode> {
      val import = RdfProjectImport.of(project)
      if (import.files.isEmpty()) {
         return emptyList()
      }
      val needsDecision = import.result.report.entries(ReportBucket.NEEDS_DECISION).size
      if (needsDecision > 0) {
         log().warn(
            "The RDF files in ${project.identifier.id} need a decision in the import profile " +
               "(${RdfProjectSettings.PROFILE_FILE_NAME}). Terms needing a decision: $needsDecision. Run `taxi import rdf` to see the full report."
         )
      }
      // Set when the project names RDF files, as they're found relative to it
      val sourceRoot = project.sourceRootPath!!
      return import.result.taxi.mapIndexed { index, taxi ->
         SourceCode(SourceNames.normalize(sourceRoot.resolve("GeneratedFromRdf_$index.taxi").normalize().toUri()), taxi)
      } + SourceCode(RdfAnnotations.SOURCE_NAME, RdfAnnotations.taxi)
   }
}
