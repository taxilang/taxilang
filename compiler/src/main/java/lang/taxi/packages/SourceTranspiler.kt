package lang.taxi.packages

import lang.taxi.CompilationMessage
import lang.taxi.generators.SourceMap
import lang.taxi.sources.SourceCode
import lang.taxi.types.SourceNames

/**
 * Converts the files a project keeps in another format (such as OpenAPI or Avro) to Taxi.
 * A project names these files under `additionalSources` in its `taxi.conf`.
 *
 * Transpilers are found with [java.util.ServiceLoader]. The module that provides one lists its class in
 * `META-INF/services/lang.taxi.packages.SourceTranspiler`, so a transpiler is used wherever its
 * module is on the classpath. The compiler can't depend on those modules, as they depend on the compiler.
 *
 * A transpiler is run by [SourceTranspilers], which finds the files, and caches the result.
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
    * Converts [files] to Taxi.
    *
    * [files] holds every file the project names under [sourcesTypes], then whichever of the settings files this
    * transpiler declares exist ([settingsFileNames] and [settingsFileSuffix]). [isSettingsFile] tells them apart.
    * It's never empty, but it can hold only settings files, when the project names no files of this format but
    * has settings files for them.
    *
    * A transpiler works only from the content it's given, and doesn't read the file system. A project's files
    * aren't always on disk, and the result is cached against the content of [files].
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
    * Files the transpiler wants written into the project, so that converting the files again gives the same
    * result, such as the lock file that keeps the names given to RDF terms. Each has its [SourceCode.path] set.
    * Empty when the project isn't on disk, as there's nowhere to write them.
    *
    * Only `taxi build` writes them, once the project compiles without errors. Loading a project anywhere else
    * doesn't.
    */
   val filesToKeep: List<SourceCode> = emptyList()
) {
   operator fun plus(other: TranspileResult) = TranspileResult(
      sources + other.sources,
      messages + other.messages,
      sourceMap.combine(other.sourceMap),
      filesToKeep + other.filesToKeep
   )

   companion object {
      val EMPTY = TranspileResult(emptyList())
   }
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
   val root = packageRootPath?.toAbsolutePath()?.normalize()
   val path = file.path?.toAbsolutePath()?.normalize()
   if (root == null || path == null || !path.startsWith(root)) {
      return file.sourceName
   }
   return root.relativize(path).joinToString("/")
}
