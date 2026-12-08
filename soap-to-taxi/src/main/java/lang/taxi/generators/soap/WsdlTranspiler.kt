package lang.taxi.generators.soap

import lang.taxi.CompilationMessage
import lang.taxi.generators.SourceMap
import lang.taxi.generators.combined
import lang.taxi.generators.compilationMessages
import lang.taxi.generators.transpileError
import lang.taxi.packages.SourceTranspiler
import lang.taxi.packages.SourcesTypes
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TranspileResult
import lang.taxi.packages.fileName
import lang.taxi.messages.Severity
import lang.taxi.packages.generatedSourceName
import lang.taxi.packages.nameInProject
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
      val result = files.filter { it.fileName.endsWith(".wsdl") }.map { convert(project, it, files) }.combined()
      val sources = result.sources.mapIndexed { index, source ->
         source.copy(sourceName = project.generatedSourceName("GeneratedFromWsdl__$index.taxi"))
      }
      return result.copy(sources = sources)
   }

   /**
    * Converts one WSDL. Its sources are named in [transpile], as the names are numbered across all the WSDLs.
    *
    * The source map names the WSDL, and the XSD files it imports, by their paths from the project root, which is
    * how a project's files are known. An imported file that isn't among [files] (the project's pattern doesn't
    * match it) is a warning, as it isn't kept with the project's other files.
    */
   private fun convert(project: TaxiPackageProject, file: SourceCode, files: List<SourceCode>): TranspileResult {
      val path = file.path ?: return transpileError(
         file,
         "The WSDL ${file.fileName} can only be converted from a project on disk, as the files it imports are found relative to where it is."
      )
      val (generated, wsdlAndImports) = try {
         TaxiGenerator().wsdlToGeneratedSources(path.toUri())
      } catch (e: Exception) {
         return transpileError(file, "This WSDL couldn't be converted to Taxi: ${e.message ?: e.toString()}", e)
      }
      val namesInProject = wsdlAndImports.associate { it.sourceName to project.nameInProject(it) }
      val sourceMap = generated.sourceMap.let { map ->
         SourceMap(
            map.types.mapValues { (_, names) -> names.map { namesInProject[it] ?: it } },
            map.services.mapValues { (_, names) -> names.map { namesInProject[it] ?: it } },
            map.locations
         )
      }
      val given = files.mapNotNull { it.path?.toAbsolutePath()?.normalize() }.toSet()
      val notGiven = wsdlAndImports.filter { it.path?.toAbsolutePath()?.normalize() !in given }.map { imported ->
         CompilationMessage(
            1, 0,
            "${file.fileName} imports ${imported.fileName}, which the project's WSDL pattern in taxi.conf doesn't match. " +
               "Add it to the pattern (eg: wsdl/*.{wsdl,xsd}), so it's kept with the project's other files.",
            file.sourceName,
            Severity.WARNING
         )
      }
      return TranspileResult(
         generated.taxi.map { SourceCode("", it) },
         generated.compilationMessages(file.sourceName) + notGiven,
         sourceMap
      )
   }
}
