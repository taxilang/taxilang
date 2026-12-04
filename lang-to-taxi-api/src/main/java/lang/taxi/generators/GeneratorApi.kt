package lang.taxi.generators

import lang.taxi.CompilationError
import lang.taxi.CompilationMessage
import lang.taxi.messages.Severity
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TranspileResult
import lang.taxi.packages.generatedSourceName
import lang.taxi.services.Service
import lang.taxi.sources.SourceCode
import lang.taxi.types.CompilationUnit
import lang.taxi.types.ParameterizedName
import lang.taxi.types.Type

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

typealias SourceFileName = String

/**
 * When generating taxi code, this provides a map from the generated members
 * to the original source file they came from - and, for generators that record it,
 * to the element within that file ([locations]).
 *
 * [types] and [services] answer "which file(s) do I re-parse to work with this member"
 * (Protobuf / Avro serde). [locations] answers "where in the source is this member", as the
 * same [CompilationUnit] the generated objects carry (the source's name and language, the
 * element's own text, and its line and column), keyed so a consumer holding only the
 * generated text can look it up. It's what a [SourceAnnotator] needs to write taxi metadata
 * back into the source.
 */
data class SourceMap(
   val types: Map<ParameterizedName, List<SourceFileName>>,
   val services: Map<ParameterizedName, List<SourceFileName>>,
   val locations: Map<MemberRef, CompilationUnit> = emptyMap()
) {

   fun locationOf(member: MemberRef): CompilationUnit? = locations[member]

   fun contains(name: ParameterizedName): Boolean {
      return containsType(name) || containsService(name)
   }

   fun containsType(name: ParameterizedName): Boolean = types.containsKey(name)
   fun containsService(name: ParameterizedName): Boolean = services.containsKey(name)

   fun getSourceFileName(name: ParameterizedName): List<SourceFileName> {
      return types[name] ?: services[name] ?: error("$name not found in this source map")
   }

   fun getSourceFileNameForType(name: ParameterizedName): List<SourceFileName> {
      return types[name] ?: error("$name not found in this source map")
   }

   companion object {
      val EMPTY = SourceMap(emptyMap(), emptyMap())
      fun forMembers(
         fileName: SourceFileName,
         types: Collection<Type> = emptyList(),
         services: Collection<Service> = emptyList()
      ): SourceMap {
         return forMembers(listOf(fileName), types, services)
      }

      fun forMembers(
         fileNames: List<SourceFileName>,
         types: Collection<Type> = emptyList(),
         services: Collection<Service> = emptyList()
      ): SourceMap {
         return SourceMap(
            types = types.associate { it.toQualifiedName().parameterizedName to fileNames },
            services = services.associate { it.toQualifiedName().parameterizedName to fileNames }
         )
      }
   }

   val isEmpty = types.isEmpty() && services.isEmpty()
   val isNotEmpty = !isEmpty

   fun combine(other: SourceMap): SourceMap {
      return SourceMap(
         types + other.types,
         services + other.services,
         locations + other.locations
      )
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
 * project's source directory, and the generator's messages placed on [file].
 */
fun GeneratedTaxiCode.toTranspileResult(project: TaxiPackageProject, fileNameSeed: String, file: SourceCode): TranspileResult {
   val sources = taxi.mapIndexed { index, taxi -> SourceCode(project.generatedSourceName("${fileNameSeed}_$index.taxi"), taxi) }
   return TranspileResult(sources, compilationMessages(file.sourceName))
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

