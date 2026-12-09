package lang.taxi.generators

import lang.taxi.CompilationError
import lang.taxi.CompilationMessage
import lang.taxi.messages.Severity
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TranspileResult
import lang.taxi.packages.generatedSourceName
import lang.taxi.sources.SourceCode

data class GeneratedTaxiCode(
   val taxi: List<String>,
   val messages: List<Message>,
   val suggestedFileName: String? = null,
   val sourceMap: SourceMap = SourceMap.EMPTY,
   /**
    * How each generated member was typed: what the generator used ([TypeRecommendation.selected],
    * always set here), why, and what else was considered. Recorded for members whose type the
    * generator had to decide (via a [TypeRecommender]) and for members the source declared
    * explicitly, so a UI can show where every field's type came from and offer the alternatives.
    */
   val typeRecommendations: Map<MemberRef, TypeRecommendation> = emptyMap()
) {
   val successful = taxi.isNotEmpty()
   val hasErrors = messages.hasErrors()
   val hasWarnings = messages.hasWarnings()
   val errorCount = messages.errorCount
   val warningCount = messages.warningCount
   val concatenatedSource = taxi.joinToString("\n")

   companion object {
      val DEFAULT_EXCLUDED_NAMESPACES = listOf(
         "org.w3",
         "taxi.stdlib",
         "lang.taxi.xml",
         "taxi.http"
      )
   }

   fun mergeWith(other: GeneratedTaxiCode, suggestedFileName: String? = null): GeneratedTaxiCode {
      return GeneratedTaxiCode(
         this.taxi + other.taxi,
         this.messages + other.messages,
         suggestedFileName,
         this.sourceMap.combine(other.sourceMap),
         this.typeRecommendations + other.typeRecommendations
      )
   }

   fun concatenatedSourceExcludingNamespaces(namespacesToExclude: List<String> = DEFAULT_EXCLUDED_NAMESPACES): String {
      return taxi.filterNot { source ->
         namespacesToExclude.any { namespace ->
            source.contains("namespace $namespace {")
         }
      }.joinToString("\n")
   }


}

fun List<Message>.hasErrors(): Boolean {
   return this.any { it.level == Level.ERROR }
}

fun List<Message>.hasWarnings(): Boolean {
   return this.any { it.level == Level.WARN }
}

val List<Message>.errorCount: Int
   get() {
      return this.count { it.level == Level.ERROR }
   }

val List<Message>.warningCount: Int
   get() {
      return this.count { it.level == Level.WARN }
   }

data class Message(val level: Level, val message: String, val link: String? = null)
enum class Level {
   INFO,
   WARN,
   ERROR;
}

/**
 * The messages a generator reported, as compiler messages about the file that was converted.
 * A generator's messages don't say where in the file they apply, so each is placed at its start.
 */
fun GeneratedTaxiCode.compilationMessages(sourceName: String): List<CompilationMessage> = messages.map { message ->
   val severity = when (message.level) {
      Level.INFO -> Severity.INFO
      Level.WARN -> Severity.WARNING
      Level.ERROR -> Severity.ERROR
   }
   CompilationMessage(1, 0, message.message, sourceName, severity)
}

/**
 * The Taxi generated from [file], as a transpiler returns it: sources named `<fileNameSeed>_<n>.taxi` in the
 * project's source directory, the generator's messages placed on [file], and its source map.
 */
fun GeneratedTaxiCode.toTranspileResult(project: TaxiPackageProject, fileNameSeed: String, file: SourceCode): TranspileResult {
   val sources = taxi.mapIndexed { index, taxi -> SourceCode(project.generatedSourceName("${fileNameSeed}_$index.taxi"), taxi) }
   return TranspileResult(sources, compilationMessages(file.sourceName), sourceMap)
}

/**
 * A transpiler's result when [file] couldn't be converted: no Taxi, and an error at the start of [file].
 */
fun transpileError(file: SourceCode, message: String, cause: Throwable? = null): TranspileResult =
   TranspileResult(emptyList(), listOf(CompilationError(1, 0, message, file.sourceName, throwable = cause)))

/**
 * These results as one, with all their sources and messages.
 */
fun List<TranspileResult>.combined(): TranspileResult = fold(TranspileResult.EMPTY, TranspileResult::plus)

class Logger(val logName: String = "lang.taxi.CodeGenerationLogger") {
   constructor(logClass: Class<*>) : this(logClass.simpleName)

   private val _messages: MutableList<Message> = mutableListOf()

   val messages: List<Message>
      get() {
         return _messages.toList()
      }

   fun info(message: String, link: String? = null) = append(Level.INFO, message, link)
   fun warn(message: String, link: String? = null) = append(Level.WARN, message, link)
   fun error(message: String, link: String? = null) = append(Level.ERROR, message, link)

   private fun append(level: Level, message: String, link: String?) {
      _messages.add(Message(level, message, link))
   }

   fun failure(message: String, link: String? = null): GeneratedTaxiCode {
      error(message, link)
      return GeneratedTaxiCode(emptyList(), this.messages)
   }
}

