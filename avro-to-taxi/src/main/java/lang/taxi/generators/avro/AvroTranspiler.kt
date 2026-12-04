package lang.taxi.generators.avro

import lang.taxi.generators.combined
import lang.taxi.generators.toTranspileResult
import lang.taxi.generators.transpileError
import lang.taxi.packages.SourceTranspiler
import lang.taxi.packages.SourcesTypes
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TranspileResult
import lang.taxi.packages.nameInProject
import lang.taxi.sources.SourceCode

/**
 * Converts the Avro schemas (`.avsc`) a project names under `@taxi/avro` (or the older `@orbital/avro`) to Taxi.
 *
 * Each file is converted on its own. The Taxi generated from `src/avro/person.avsc` is named
 * `GeneratedFrom_src/avro/person.avsc_<n>.taxi` (the file's path from the project root), in the project's
 * source directory, though no such file is written.
 * A file that can't be converted gives an error on that file, and the other files are still converted.
 */
class AvroTranspiler : SourceTranspiler {
   override val sourcesTypes = listOf(SourcesTypes.AVRO, SourcesTypes.AVRO_LEGACY)

   override fun transpile(project: TaxiPackageProject, files: List<SourceCode>): TranspileResult {
      return files.map { file -> transpile(project, file) }.combined()
   }

   private fun transpile(project: TaxiPackageProject, file: SourceCode): TranspileResult {
      val name = project.nameInProject(file)
      val generated = try {
         TaxiGenerator().generate(file.content, name)
      } catch (e: Exception) {
         return transpileError(file, e.message ?: e.toString(), e)
      }
      return generated.toTranspileResult(project, "GeneratedFrom_$name", file)
   }
}
