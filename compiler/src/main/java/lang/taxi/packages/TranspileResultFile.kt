package lang.taxi.packages

import com.typesafe.config.ConfigFactory
import com.typesafe.config.ConfigParseOptions
import com.typesafe.config.ConfigRenderOptions
import com.typesafe.config.ConfigSyntax
import com.typesafe.config.ConfigValueFactory
import lang.taxi.CompilationMessage
import lang.taxi.generators.MemberRef
import lang.taxi.generators.SourceMap
import lang.taxi.messages.Severity
import lang.taxi.sources.SourceCode
import lang.taxi.sources.SourceLocation
import lang.taxi.types.CompilationUnit
import java.nio.file.Path

/**
 * A [TranspileResult] written as JSON, to keep in a file (see [TranspilerCache]).
 *
 * Each path in the result is written relative to the project's root, and must be inside the project. Reading a
 * file that names a path outside it, such as one with `..`, fails. That's checked on the path as written, without
 * following symbolic links: [TranspilerCache] checks where a state file really is before using an entry, as state
 * files are written by `taxi build`. The other paths are only used to name files, not to read or write them.
 * The exception behind a message ([CompilationMessage.throwable]) isn't kept.
 */
internal object TranspileResultFile {
   private val parseOptions: ConfigParseOptions = ConfigParseOptions.defaults()
      .setSyntax(ConfigSyntax.JSON)
      .setAllowMissing(false)

   /** [result] as JSON, with [key], the [TranspilerCache.key] it's kept for */
   fun write(result: TranspileResult, projectRoot: Path, key: String): String {
      val paths = Paths(projectRoot)
      val json = mapOf(
         "key" to key,
         "sources" to result.sources.map { sourceCode(it, paths) },
         "messages" to result.messages.map { message ->
            mapOf(
               "line" to message.line,
               "char" to message.char,
               "message" to message.detailMessage,
               "sourceName" to message.sourceName,
               "severity" to message.severity.name,
               "errorCode" to message.errorCode,
            ).withoutNulls()
         },
         "sourceMap" to mapOf(
            "types" to names(result.sourceMap.types),
            "services" to names(result.sourceMap.services),
            "locations" to result.sourceMap.locations.map { (member, unit) ->
               mapOf(
                  "member" to memberRef(member),
                  "source" to sourceCode(unit.source, paths),
                  "line" to unit.location.line,
                  "char" to unit.location.char,
               )
            },
         ),
         "stateFiles" to result.stateFiles.map { mapOf("path" to paths.relative(it.path), "content" to it.content) },
         "reportedWarnings" to result.reportedWarnings.map { (sourceName, codes) ->
            mapOf("sourceName" to sourceName, "codes" to codes.toList())
         },
      )
      return ConfigValueFactory.fromAnyRef(json).render(ConfigRenderOptions.concise())
   }

   /**
    * The result in [content], or null when it was kept for a different key.
    * @throws Exception when [content] isn't a result written by [write], or names a path outside the project
    */
   fun read(content: String, projectRoot: Path, key: String): TranspileResult? {
      val json = ConfigFactory.parseString(content, parseOptions).root().unwrapped()
      if (json["key"] != key) return null
      val paths = Paths(projectRoot)
      val sourceMap = json.obj("sourceMap")
      return TranspileResult(
         sources = json.list("sources").map { sourceCode(it, paths) },
         messages = json.list("messages").map { message ->
            CompilationMessage(
               message.int("line"),
               message.int("char"),
               message.string("message"),
               message.stringOrNull("sourceName"),
               Severity.valueOf(message.string("severity")),
               message.stringOrNull("errorCode"),
            )
         },
         sourceMap = SourceMap(
            readNames(sourceMap.list("types")),
            readNames(sourceMap.list("services")),
            sourceMap.list("locations").associate { location ->
               memberRef(location.obj("member")) to CompilationUnit(
                  sourceCode(location.obj("source"), paths),
                  SourceLocation(location.int("line"), location.int("char"))
               )
            },
         ),
         stateFiles = json.list("stateFiles").map { StateFile(paths.absolute(it.string("path")), it.string("content")) },
         reportedWarnings = json.list("reportedWarnings").associate { warnings ->
            warnings.string("sourceName") to (warnings["codes"] as List<*>).map { it as String }.toSet()
         },
      )
   }

   private fun sourceCode(source: SourceCode, paths: Paths): Map<String, Any> = mapOf(
      "name" to source.sourceName,
      "content" to source.content,
      "language" to source.language,
      "path" to source.path?.let { paths.relative(it) },
   ).withoutNulls()

   private fun sourceCode(json: Map<String, Any?>, paths: Paths): SourceCode = SourceCode(
      json.string("name"),
      json.string("content"),
      json.stringOrNull("path")?.let { paths.absolute(it) },
      json.string("language"),
   )

   private fun names(names: Map<String, List<String>>): List<Map<String, Any>> =
      names.map { (name, files) -> mapOf("name" to name, "files" to files) }

   private fun readNames(json: List<Map<String, Any?>>): Map<String, List<String>> =
      json.associate { entry -> entry.string("name") to (entry["files"] as List<*>).map { it as String } }

   private fun memberRef(member: MemberRef): Map<String, Any> = when (member) {
      is MemberRef.TypeRef -> mapOf("kind" to "type", "owner" to member.typeName)
      is MemberRef.FieldRef -> mapOf("kind" to "field", "owner" to member.typeName, "name" to member.fieldName)
      is MemberRef.ServiceRef -> mapOf("kind" to "service", "owner" to member.serviceName)
      is MemberRef.OperationRef -> mapOf("kind" to "operation", "owner" to member.serviceName, "name" to member.operationName)
      is MemberRef.OperationParameterRef -> mapOf(
         "kind" to "parameter", "owner" to member.serviceName, "name" to member.operationName, "parameter" to member.parameterName
      )
      is MemberRef.OperationReturnRef -> mapOf("kind" to "return", "owner" to member.serviceName, "name" to member.operationName)
   }

   private fun memberRef(json: Map<String, Any?>): MemberRef {
      val owner = json.string("owner")
      return when (val kind = json.string("kind")) {
         "type" -> MemberRef.TypeRef(owner)
         "field" -> MemberRef.FieldRef(owner, json.string("name"))
         "service" -> MemberRef.ServiceRef(owner)
         "operation" -> MemberRef.OperationRef(owner, json.string("name"))
         "parameter" -> MemberRef.OperationParameterRef(owner, json.string("name"), json.string("parameter"))
         "return" -> MemberRef.OperationReturnRef(owner, json.string("name"))
         else -> error("Unknown kind of member: $kind")
      }
   }

   /** Paths written relative to [root], which must be inside it */
   private class Paths(root: Path) {
      private val root = root.toAbsolutePath().normalize()

      fun relative(path: Path): String {
         val absolute = path.toAbsolutePath().normalize()
         require(absolute.startsWith(root)) { "$path is outside the project" }
         return root.relativize(absolute).joinToString("/")
      }

      fun absolute(relative: String): Path {
         val path = root.resolve(relative).normalize()
         require(path.startsWith(root) && path != root) { "$relative is outside the project" }
         return path
      }
   }

   private fun Map<String, Any?>.withoutNulls(): Map<String, Any> =
      entries.mapNotNull { (key, value) -> value?.let { key to it } }.toMap()

   private fun Map<String, Any?>.string(key: String): String = get(key) as? String ?: error("$key is missing")
   private fun Map<String, Any?>.stringOrNull(key: String): String? = get(key)?.let { it as String }
   private fun Map<String, Any?>.int(key: String): Int = (get(key) as? Number ?: error("$key is missing")).toInt()

   @Suppress("UNCHECKED_CAST")
   private fun Map<String, Any?>.obj(key: String): Map<String, Any?> = get(key) as? Map<String, Any?> ?: error("$key is missing")

   @Suppress("UNCHECKED_CAST")
   private fun Map<String, Any?>.list(key: String): List<Map<String, Any?>> =
      (get(key) as? List<*> ?: error("$key is missing")).map { it as Map<String, Any?> }
}
