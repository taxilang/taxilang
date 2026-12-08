package lang.taxi.packages

import lang.taxi.CompilationMessage
import lang.taxi.generators.SourceMap
import lang.taxi.messages.Severity
import lang.taxi.sources.SourceCode
import lang.taxi.types.SourceNames
import java.nio.file.Path

/**
 * Converts the files a project keeps in another format (such as OpenAPI or Avro) to Taxi.
 * A project names these files under `additionalSources` in its `taxi.conf`.
 *
 * Transpilers are found with [java.util.ServiceLoader]. The module that provides one lists its class in
 * `META-INF/services/lang.taxi.packages.SourceTranspiler`, so a transpiler is used wherever its
 * module is on the classpath. The compiler can't depend on those modules, as they depend on the compiler.
 *
 * A transpiler is run by [SourceTranspilers], which finds the files, and caches the result, on disk too (see
 * [TranspilerCache]). A result is kept until the files change or Taxi's version does. A development build of Taxi
 * keeps the same version (such as `1.75.0-SNAPSHOT`) each time it's rebuilt, so after changing a transpiler, delete
 * the `.taxi` folder of a project you try it on, or its files won't be converted again.
 */
interface SourceTranspiler {
   /**
    * The `additionalSources` keys this transpiler reads, such as `@taxi/openapi`, and an older name that still
    * works, such as `@orbital/openapi`. Only one transpiler can read each key.
    */
   val sourcesTypes: Set<SourcesType>

   /**
    * Names of settings files for a whole `additionalSources` entry, such as `xsd.taxi.conf`. Each is looked for in
    * the directory the entry's glob starts from, before any wildcard: `xsd/` for `xsd/**/*.xsd`.
    *
    * Settings files are HOCON, like `taxi.conf`. They're read by whoever loads the project, and given to [transpile]
    * already read (see [transpile]). In a normal load of the project being worked on, a settings file can read
    * environment variables and the files it `include`s, unlike the project's `taxi.conf`, which never reads the
    * environment. In a self-contained load, and always for a dependency, it can read neither.
    */
   val settingsFileNames: Set<String>
      get() = emptySet()

   /**
    * The ending of a settings file that sits beside one source file, in place of the source file's extension.
    * With `.taxi.conf`, the settings for `petstore.yaml` are in `petstore.taxi.conf`. Null when there are none.
    */
   val settingsFileSuffix: String?
      get() = null

   /**
    * Names of the files this transpiler keeps in the project, such as a lock file (see [TranspileResult.stateFiles]).
    * Each is looked for where [settingsFileNames] are, and given to [transpile] as it is on disk, so the transpiler
    * can read what the last conversion wrote.
    */
   val stateFileNames: Set<String>
      get() = emptySet()

   /**
    * Converts [files] to Taxi.
    *
    * [files] holds every file the project names under [sourcesTypes], then whichever of the settings files and state
    * files this transpiler declares exist ([settingsFileNames], [settingsFileSuffix] and [stateFileNames]).
    * [isSettingsFile] and [isStateFile] tell them apart. It's never empty, but it can hold only settings files and
    * state files, when the project names no files of this format but has those.
    *
    * A settings file is given already read: its content is the settings it holds, written as JSON, with every
    * `include` and `${...}` already dealt with. Reading it again, however it's read, gives the same settings. In a
    * normal load of the project being worked on, one the loader can't read is given as it is, so the transpiler
    * reports what's wrong with it, as it would for any file. In a self-contained load, or for a dependency, one the
    * loader can't read is an error on that file, and the transpiler isn't run.
    *
    * A transpiler works only from the content it's given, and doesn't read the file system. A project's files
    * aren't always on disk, and the result is cached against the content of [files]. From [project], it only uses
    * where the project is ([TaxiPackageProject.taxiConfFile] and what's worked out from it), its
    * [TaxiPackageProject.sourceRoot], and its `additionalSources` entries for [sourcesTypes]: the cache is kept
    * against those, so a change to anything else in the project doesn't convert the files again.
    * A problem converting a file is returned as a message placed in that file, not thrown.
    *
    * A source given for several projects, with the same name and content, is kept once when the projects are
    * loaded together.
    */
   fun transpile(project: TaxiPackageProject, files: List<SourceCode>): TranspileResult
}

/**
 * Whether a file with this name is one of the settings files [SourceTranspiler.settingsFileNames] and
 * [SourceTranspiler.settingsFileSuffix] describe.
 */
fun SourceTranspiler.isSettingsFile(fileName: String): Boolean =
   fileName in settingsFileNames || settingsFileSuffix?.let { fileName.endsWith(it) } == true

/**
 * Whether a file with this name is one of the files the transpiler keeps in the project ([SourceTranspiler.stateFileNames]).
 */
fun SourceTranspiler.isStateFile(fileName: String): Boolean = fileName in stateFileNames

data class TranspileResult(
   /**
    * The Taxi that was generated.
    */
   val sources: List<SourceCode>,
   /**
    * Problems found converting the files. Each has the name of the file it's about as its source name.
    */
   val messages: List<CompilationMessage> = emptyList(),
   /**
    * The file each generated type and service came from, for formats where that's needed later: reading Avro
    * data needs the type's Avro schema, and calling a SOAP service needs its WSDL.
    * Each file is named as the format's converter names it.
    */
   val sourceMap: SourceMap = SourceMap.EMPTY,
   /**
    * Files the transpiler keeps in the project, with the content this conversion gives them, so that converting
    * the files again gives the same result. Such as the lock file that keeps the names given to RDF terms.
    * Empty when the project isn't on disk, as there's nowhere to keep them.
    *
    * A transpiler never writes them itself. Whoever loads the project says whether they're only read, written, or
    * checked (see [StateFileUse]). To be read next time, each must be one of [SourceTranspiler.stateFileNames].
    */
   val stateFiles: List<StateFile> = emptyList(),
   /**
    * Warnings the compiler would give about [sources] that [messages] already report, in the original file and
    * with what to do about them: the codes of those warnings, by the name of the source they'd be about.
    * They're left out when the project compiles, so each problem is reported once.
    */
   val reportedWarnings: Map<String, Set<String>> = emptyMap()
) {
   operator fun plus(other: TranspileResult) = TranspileResult(
      sources + other.sources,
      messages + other.messages,
      sourceMap.combine(other.sourceMap),
      stateFiles + other.stateFiles,
      combineReportedWarnings(listOf(reportedWarnings, other.reportedWarnings))
   )

   companion object {
      val EMPTY = TranspileResult(emptyList())
   }
}

/**
 * Several sets of [TranspileResult.reportedWarnings] as one, with every code given for each source name.
 */
fun combineReportedWarnings(all: Iterable<Map<String, Set<String>>>): Map<String, Set<String>> =
   all.flatMap { it.entries }.groupBy({ it.key }, { it.value }).mapValues { (_, codes) -> codes.flatten().toSet() }

/**
 * A file a transpiler keeps in the project, at [path], with the [content] a conversion gives it
 * (see [TranspileResult.stateFiles]).
 */
data class StateFile(val path: Path, val content: String)

/**
 * What loading a project does with the files its transpilers keep in it (see [TranspileResult.stateFiles]).
 * Only the project's own: a dependency's are only ever read.
 */
enum class StateFileUse {
   /** Reads them, and never writes them. The editor and Orbital load a project this way */
   READ,

   /**
    * Reads them, and writes each whose content changed once the project compiles, when
    * [TaxiPackageSources.writeStateFiles] is called. `taxi build` loads a project this way
    */
   WRITE,

   /**
    * Reads them, and reports an error for each that's missing, or whose content isn't what the conversion gives,
    * saying to run `taxi build`. `taxi publish` loads a project this way: what's published is the files
    * committed, so they must be up to date
    */
   CHECK,
}

/**
 * The name for a Taxi source generated from a project's other files: [fileName] in the project's source
 * directory, though no such file is written. When the project wasn't loaded from disk, it's just [fileName].
 */
fun TaxiPackageProject.generatedSourceName(fileName: String): String {
   val sourceRoot = sourceRootPath ?: return fileName
   return SourceNames.normalize(sourceRoot.resolve(fileName).normalize().toUri())
}

/**
 * A message about the project as a whole, placed at the start of its taxi.conf. When the project wasn't loaded from
 * disk, it isn't placed in any file.
 */
fun TaxiPackageProject.projectMessage(message: String, severity: Severity = Severity.ERROR): CompilationMessage {
   val sourceName = taxiConfFile?.let { SourceNames.normalize(it.toUri()) }
   return CompilationMessage(1, 0, message, sourceName, severity)
}

/**
 * Where a file given to a transpiler is: its path when it was read from disk, otherwise its name.
 * Only for comparing files' names and directories (such as matching a file to its settings file), never for reading.
 */
val SourceCode.location: String
   get() = path?.toString() ?: sourceName

/**
 * The file's name, without its directory: `petstore.yaml` for `src/openapi/petstore.yaml`.
 */
val SourceCode.fileName: String
   get() = location.substring(location.lastIndexOfAny(charArrayOf('/', '\\')) + 1)

/**
 * The directory the file is in: `src/openapi` for `src/openapi/petstore.yaml`. Empty when it has none.
 */
val SourceCode.directory: String
   get() = location.substring(0, location.lastIndexOfAny(charArrayOf('/', '\\')).coerceAtLeast(0))

/**
 * The name a project knows one of its files by: its path from the project root, with `/` between the parts,
 * such as `src/openapi/petstore.yaml`. Files in different directories get different names.
 * When the file or the project wasn't loaded from disk, or the file is outside the project, it's the file's own name.
 */
fun TaxiPackageProject.nameInProject(file: SourceCode): String {
   return file.path?.let { pathFromRoot(it) } ?: file.sourceName
}

/**
 * The name a project knows the file at [path] by: its path from the project root, with `/` between the parts,
 * such as `src/openapi/petstore.yaml`. When the project wasn't loaded from disk, or the file is outside the
 * project, it's [path] in full.
 */
fun TaxiPackageProject.nameInProject(path: Path): String = pathFromRoot(path) ?: path.toString()

/**
 * [path] from the project root, with `/` between the parts. Null when the project wasn't loaded from disk, or the
 * file is outside it.
 */
private fun TaxiPackageProject.pathFromRoot(path: Path): String? {
   val root = packageRootPath?.toAbsolutePath()?.normalize() ?: return null
   val absolute = path.toAbsolutePath().normalize()
   return if (absolute.startsWith(root)) root.relativize(absolute).joinToString("/") else null
}
