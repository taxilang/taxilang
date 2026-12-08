package lang.taxi.packages

import lang.taxi.CompilationMessage
import lang.taxi.messages.Severity
import lang.taxi.sources.SourceCode

/**
 * A transpiler for tests, registered in the test resources, so projects loaded by [TaxiSourcesLoader] use it.
 * Each line of a `.words` file named under `@test/words` becomes a type. It keeps the words, sorted, in `words.lock`
 * in the project root. A line `fail` is an error on its file.
 */
class WordsTranspiler : SourceTranspiler {
   companion object {
      const val KEY = "@test/words"
      const val LOCK_FILE = "words.lock"
   }

   override val sourcesTypes: Set<SourcesType> = setOf(KEY)

   // The lock file is in the project root, where the tests' globs start
   override val settingsFileNames: Set<String> = setOf(LOCK_FILE)

   override fun transpile(project: TaxiPackageProject, files: List<SourceCode>): TranspileResult {
      val wordFiles = files.filterNot { isSettingsFile(it.fileName) }
      val words = wordFiles.flatMap { file -> file.content.lines().filter { it.isNotBlank() }.map { file to it.trim() } }
      val messages = words.filter { it.second == "fail" }.map { (file, _) ->
         CompilationMessage(1, 0, "Asked to fail", file.sourceName, Severity.ERROR)
      }
      val names = words.map { it.second }.filter { it != "fail" }
      return TranspileResult(
         listOf(SourceCode(project.generatedSourceName("Words.taxi"), names.joinToString("\n") { "type $it inherits String" })),
         messages,
         stateFiles = listOfNotNull(project.packageRootPath?.let { StateFile(it.resolve(LOCK_FILE), names.sorted().joinToString("\n")) })
      )
   }
}
