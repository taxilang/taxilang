package lang.taxi.generators.protobuf

import java.nio.file.Path
import lang.taxi.generators.toTranspileResult
import lang.taxi.generators.transpileError
import lang.taxi.packages.SourceTranspiler
import lang.taxi.packages.SourcesTypes
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TranspileResult
import lang.taxi.packages.fileName
import lang.taxi.packages.nameInProject
import lang.taxi.sources.SourceCode
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem

/**
 * Converts the protobuf files (`.proto`) a project names under `@taxi/protobuf` (or the older `@orbital/protobuf`)
 * to Taxi. Other files the pattern matches are ignored.
 *
 * All the files are loaded into one protobuf schema and converted together, as they import each other.
 * The path an `import` uses to find another file depends on the key:
 *  - `@taxi/protobuf`: relative to the directory the key's pattern starts from (the part before the first
 *    wildcard). For a pattern in `src/proto/`, `src/proto/com/acme/person.proto` is imported as `com/acme/person.proto`.
 *  - `@orbital/protobuf`: relative to the project root, so as `src/proto/com/acme/person.proto`.
 *
 * When the project wasn't loaded from disk, files are imported by the names they're given.
 *
 * The generated Taxi is named `GeneratedProtobuf_<n>.taxi`, in the project's source directory, though no
 * such file is written. If the schema can't be loaded or converted, the error is placed on the file it
 * names, or on the first file if it doesn't name one.
 */
class ProtobufTranspiler : SourceTranspiler {
   override val sourcesTypes = listOf(SourcesTypes.PROTOBUF, SourcesTypes.PROTOBUF_LEGACY)

   override fun transpile(project: TaxiPackageProject, files: List<SourceCode>): TranspileResult {
      val protoFiles = files.filter { it.fileName.endsWith(".proto") }
      if (protoFiles.isEmpty()) {
         return TranspileResult.EMPTY
      }
      val sourcesDirectory = sourcesDirectory(project)
      val importPaths = protoFiles.associateWith { importPath(project, sourcesDirectory, it) }
      val generated = try {
         // The protobuf library reads files from a file system, so they're written to one held in memory
         val fileSystem = FakeFileSystem()
         val root = "/protobuf".toPath()
         importPaths.forEach { (file, path) ->
            val target = root / path
            target.parent?.let { fileSystem.createDirectories(it) }
            fileSystem.write(target) { writeUtf8(file.content) }
         }
         TaxiGenerator(fileSystem).addSchemaRoot(root.toString()).generate()
      } catch (e: Exception) {
         val message = e.message ?: e.toString()
         // The protobuf library names the file in its message by its path. Longest first, so `b.proto` doesn't match `ab.proto`
         val file = importPaths.entries.sortedByDescending { (_, path) -> path.length }
            .firstOrNull { (_, path) -> message.contains("/$path") }?.key ?: protoFiles.first()
         return transpileError(file, message, e)
      }
      return generated.toTranspileResult(project, "GeneratedProtobuf", protoFiles.first())
   }

   /**
    * The path other files use to import [file]: from [sourcesDirectory] when it's in there, otherwise
    * from the project root.
    */
   private fun importPath(project: TaxiPackageProject, sourcesDirectory: Path?, file: SourceCode): String {
      val path = file.path?.toAbsolutePath()?.normalize()
      return if (sourcesDirectory != null && path != null && path.startsWith(sourcesDirectory)) {
         sourcesDirectory.relativize(path).joinToString("/")
      } else {
         project.nameInProject(file)
      }
   }

   /**
    * The directory the `@taxi/protobuf` pattern starts from, when the project uses that key and is on disk.
    */
   private fun sourcesDirectory(project: TaxiPackageProject): Path? {
      val pattern = project.additionalSources[SourcesTypes.PROTOBUF] ?: return null
      val projectRoot = project.packageRootPath?.toAbsolutePath()?.normalize() ?: return null
      // The directory part of the pattern, before its first wildcard
      val directory = pattern.substringBefore('*').substringBefore('?').substringBefore('{').substringBeforeLast('/', "")
      return projectRoot.resolve(directory).normalize()
   }
}
