package lang.taxi.packages

import lang.taxi.CompilationMessage
import lang.taxi.sources.SourceCode

data class TaxiPackageSources(
   val project: TaxiPackageProject,
   val sources: List<SourceCode>,
   val readme: SourceCode?,
   /**
    * Problems found loading the sources, such as files in another format that couldn't be converted to Taxi.
    * Compiling these sources reports them along with the compiler's own messages.
    */
   val messages: List<CompilationMessage> = emptyList()
)
