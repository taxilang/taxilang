package lang.taxi.generators.soap

import lang.taxi.generators.combined
import lang.taxi.generators.compilationMessages
import lang.taxi.generators.transpileError
import lang.taxi.packages.SourceTranspiler
import lang.taxi.packages.SourcesTypes
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TranspileResult
import lang.taxi.packages.fileName
import lang.taxi.packages.generatedSourceName
import lang.taxi.sources.SourceCode

/**
 * Converts the WSDL files a project names under `@taxi/wsdl` (or the older `@orbital/wsdl`) to Taxi.
 *
 * Only files ending `.wsdl` are converted. The project's pattern may also match the XSD files a WSDL
 * imports, and those are read when the WSDL that imports them is converted.
 *
 * The Taxi from all the WSDL files is named `GeneratedFromWsdl__0.taxi`, `GeneratedFromWsdl__1.taxi`, and so on,
 * in the project's source directory, though no such file is written.
 * A WSDL that can't be converted gives an error on that file, and the other files are still converted.
 *
 * Note: unlike other transpilers, this one reads files from disk. The WSDL library only reads a WSDL from a
 * location, and finds the files it imports relative to that location. So a WSDL is converted from its
 * [SourceCode.path], not from its content, and a WSDL without a path (a project held only in memory) gives
 * an error.
 */
class WsdlTranspiler : SourceTranspiler {
   override val sourcesTypes = listOf(SourcesTypes.WSDL, SourcesTypes.WSDL_LEGACY)

   override fun transpile(project: TaxiPackageProject, files: List<SourceCode>): TranspileResult {
      val result = files.filter { it.fileName.endsWith(".wsdl") }.map { convert(it) }.combined()
      val sources = result.sources.mapIndexed { index, source ->
         source.copy(sourceName = project.generatedSourceName("GeneratedFromWsdl__$index.taxi"))
      }
      return result.copy(sources = sources)
   }

   /**
    * Converts one WSDL. Its sources are named in [transpile], as the names are numbered across all the WSDLs.
    */
   private fun convert(file: SourceCode): TranspileResult {
      val path = file.path ?: return transpileError(
         file,
         "The WSDL ${file.fileName} can only be converted from a project on disk, as the files it imports are found relative to where it is."
      )
      val generated = try {
         TaxiGenerator().wsdlToGeneratedSources(path.toUri()).first
      } catch (e: Exception) {
         return transpileError(file, "This WSDL couldn't be converted to Taxi: ${e.message ?: e.toString()}", e)
      }
      return TranspileResult(generated.taxi.map { SourceCode("", it) }, generated.compilationMessages(file.sourceName), generated.sourceMap)
   }
}
