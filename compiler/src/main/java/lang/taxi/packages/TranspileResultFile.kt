package lang.taxi.packages

import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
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
 *
 * Reading a file with a field that's missing, or that isn't one of those written, fails. A field that can be null
 * may be left out.
 */
internal object TranspileResultFile {
   /** Fails on a missing number, rather than reading it as 0 */
   private val mapper: ObjectMapper = jacksonObjectMapper()
      .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)

   /** The file's content: a [TranspileResult], and the [TranspilerCache.key] it's kept for */
   private data class Entry(
      val key: String,
      val sources: List<Source>,
      val messages: List<Message>,
      val sourceMap: SourceMapEntry,
      val stateFiles: List<StateFileEntry>,
      val reportedWarnings: Map<String, Set<String>>,
   )

   /** A [SourceCode], with its path relative to the project */
   private data class Source(val name: String, val content: String, val language: String, val path: String?)

   /** A [CompilationMessage], without its exception */
   private data class Message(
      val line: Int,
      val char: Int,
      val message: String,
      val sourceName: String?,
      val severity: Severity,
      val errorCode: String?,
   )

   /** A [SourceMap], with [SourceMap.locations] as a list, as its keys aren't strings */
   private data class SourceMapEntry(
      val types: Map<String, List<String>>,
      val services: Map<String, List<String>>,
      val locations: List<Location>,
   )

   /** Where [member] came from: one entry of [SourceMap.locations] */
   private data class Location(
      @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
      @JsonSubTypes(
         JsonSubTypes.Type(MemberRef.TypeRef::class, name = "type"),
         JsonSubTypes.Type(MemberRef.FieldRef::class, name = "field"),
         JsonSubTypes.Type(MemberRef.ServiceRef::class, name = "service"),
         JsonSubTypes.Type(MemberRef.OperationRef::class, name = "operation"),
         JsonSubTypes.Type(MemberRef.OperationParameterRef::class, name = "parameter"),
         JsonSubTypes.Type(MemberRef.OperationReturnRef::class, name = "return"),
      )
      val member: MemberRef,
      val source: Source,
      val location: SourceLocation,
   )

   /** A [StateFile], with its path relative to the project */
   private data class StateFileEntry(val path: String, val content: String)

   /** [result] as JSON, with [key], the [TranspilerCache.key] it's kept for */
   fun write(result: TranspileResult, projectRoot: Path, key: String): String {
      val paths = Paths(projectRoot)
      val entry = Entry(
         key = key,
         sources = result.sources.map { source(it, paths) },
         messages = result.messages.map {
            Message(it.line, it.char, it.detailMessage, it.sourceName, it.severity, it.errorCode)
         },
         sourceMap = SourceMapEntry(
            result.sourceMap.types,
            result.sourceMap.services,
            result.sourceMap.locations.map { (member, unit) -> Location(member, source(unit.source, paths), unit.location) },
         ),
         stateFiles = result.stateFiles.map { StateFileEntry(paths.relative(it.path), it.content) },
         reportedWarnings = result.reportedWarnings,
      )
      return mapper.writeValueAsString(entry)
   }

   /**
    * The result in [content], or null when it was kept for a different key.
    * @throws Exception when [content] isn't a result written by [write], or names a path outside the project
    */
   fun read(content: String, projectRoot: Path, key: String): TranspileResult? {
      val entry = mapper.readValue<Entry>(content)
      if (entry.key != key) return null
      val paths = Paths(projectRoot)
      return TranspileResult(
         sources = entry.sources.map { sourceCode(it, paths) },
         messages = entry.messages.map {
            CompilationMessage(it.line, it.char, it.message, it.sourceName, it.severity, it.errorCode)
         },
         sourceMap = SourceMap(
            entry.sourceMap.types,
            entry.sourceMap.services,
            entry.sourceMap.locations.associate { it.member to CompilationUnit(sourceCode(it.source, paths), it.location) },
         ),
         stateFiles = entry.stateFiles.map { StateFile(paths.absolute(it.path), it.content) },
         reportedWarnings = entry.reportedWarnings,
      )
   }

   private fun source(source: SourceCode, paths: Paths) =
      Source(source.sourceName, source.content, source.language, source.path?.let { paths.relative(it) })

   private fun sourceCode(source: Source, paths: Paths) =
      SourceCode(source.name, source.content, source.path?.let { paths.absolute(it) }, source.language)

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
}
