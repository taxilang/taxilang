package lang.taxi.packages

import lang.taxi.CompilationMessage
import lang.taxi.generators.SourceMap
import lang.taxi.sources.SourceCode
import java.nio.file.Path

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
    * The files the project's transpilers keep in it, with the content this load gives them
    * (see [TranspileResult.stateFiles]). Only the project's own, not its dependencies'.
    */
   val stateFiles: List<StateFile> = emptyList(),
   /**
    * What loading did with [stateFiles], and whether [writeStateFiles] writes them.
    */
   val stateFileUse: StateFileUse = StateFileUse.READ,
   /**
    * Compiler warnings that [messages] already report, so compiling these sources leaves them out: their codes, by
    * the name of the source they're about (see [TranspileResult.reportedWarnings]). For the project and its
    * dependencies.
    */
   val reportedWarnings: Map<String, Set<String>> = emptyMap()
) {
   /**
    * When the project was loaded with [StateFileUse.WRITE], writes each of [stateFiles] whose content on disk
    * isn't what this load gave it. Otherwise does nothing. Call it once the project compiles without errors.
    *
    * Each file is written in one step, so anything reading it at the same time sees the old content or the new.
    * Returns the files written.
    */
   fun writeStateFiles(): List<Path> {
      if (stateFileUse != StateFileUse.WRITE) return emptyList()
      return StateFiles.writeChanged(stateFiles)
   }
}
