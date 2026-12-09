package lang.taxi.packages

import com.typesafe.config.ConfigFactory
import lang.taxi.CompilationMessage
import lang.taxi.ErrorCodes
import lang.taxi.messages.Severity
import lang.taxi.sources.SourceCode

/**
 * A transpiler for tests, registered in the test resources, so projects loaded by [TaxiSourcesLoader] use it.
 * Each line of a `.words` file named under `@test/words` becomes a type. It keeps the words, sorted, in `words.lock`
 * in the project root. A line `fail` is an error on its file. A line `state:<file>` keeps one more file, `<file>` in the
 * project root holding `kept`, which isn't one of its [stateFileNames].
 *
 * A settings file, `words.conf` in the project root, can set `inherits`: the type each word's type inherits from,
 * `String` when it's not set.
 *
 * A line starting `taxi:` is copied, without the `taxi:`, into the generated Taxi. The compiler's warning about a
 * relationship no concept takes part in is reported as already reported for the generated Taxi.
 */
class WordsTranspiler : SourceTranspiler {
   companion object {
      const val KEY = "@test/words"
      const val LOCK_FILE = "words.lock"
      const val SETTINGS_FILE = "words.conf"
   }

   override val sourcesTypes: Set<SourcesType> = setOf(KEY)

   // Both are in the project root, where the tests' globs start
   override val settingsFileNames: Set<String> = setOf(SETTINGS_FILE)
   override val stateFileNames: Set<String> = setOf(LOCK_FILE)

   override fun transpile(project: TaxiPackageProject, files: List<SourceCode>): TranspileResult {
      val wordFiles = files.filterNot { isSettingsFile(it.fileName) || isStateFile(it.fileName) }
      val inherits = files.firstOrNull { isSettingsFile(it.fileName) }
         ?.let { ConfigFactory.parseString(it.content) }
         ?.takeIf { it.hasPath("inherits") }
         ?.getString("inherits")
         ?: "String"
      val words = wordFiles.flatMap { file -> file.content.lines().filter { it.isNotBlank() }.map { file to it.trim() } }
      val messages = words.filter { it.second == "fail" }.map { (file, _) ->
         CompilationMessage(1, 0, "Asked to fail", file.sourceName, Severity.ERROR)
      }
      val (kept, lines) = words.map { it.second }.filter { it != "fail" }.partition { it.startsWith("state:") }
      val (taxi, names) = lines.partition { it.startsWith("taxi:") }
      val generated = SourceCode(
         project.generatedSourceName("Words.taxi"),
         (names.map { "type $it inherits $inherits" } + taxi.map { it.removePrefix("taxi:") }).joinToString("\n")
      )
      return TranspileResult(
         listOf(generated),
         messages,
         stateFiles = project.packageRootPath?.let { root ->
            listOf(StateFile(root.resolve(LOCK_FILE), names.sorted().joinToString("\n"))) +
               kept.map { StateFile(root.resolve(it.removePrefix("state:")), "kept") }
         }.orEmpty(),
         reportedWarnings = mapOf(generated.sourceName to setOf(ErrorCodes.RELATIONSHIP_WITHOUT_PARTICIPANTS.errorCode))
      )
   }
}
