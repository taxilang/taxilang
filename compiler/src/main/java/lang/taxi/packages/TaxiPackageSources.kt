package lang.taxi.packages

import lang.taxi.CompilationMessage
import lang.taxi.generators.SourceMap
import lang.taxi.sources.SourceCode

data class TaxiPackageSources(
   val project: TaxiPackageProject,
   val sources: List<SourceCode>,
   val readme: SourceCode?,
   /**
    * Problems found loading the sources, such as files in another format that couldn't be converted to Taxi.
    * Compiling these sources reports them along with the compiler's own messages.
    */
   val messages: List<CompilationMessage> = emptyList(),
   /**
    * The file each type and service converted from another format came from, for the project and its dependencies
    * (see [TranspileResult.sourceMap]).
    */
   val sourceMap: SourceMap = SourceMap.EMPTY,
   /**
    * Files the project's transpilers want written into the project (see [TranspileResult.filesToKeep]).
    * Only the project's own: a dependency's files are never written.
    */
   val filesToKeep: List<SourceCode> = emptyList()
)
