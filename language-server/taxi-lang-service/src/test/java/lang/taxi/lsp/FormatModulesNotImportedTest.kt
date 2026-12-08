package lang.taxi.lsp

import io.kotest.matchers.collections.shouldBeEmpty
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.readText

/**
 * Only a format's own module knows about the format. The language server runs the transpilers it finds through the
 * SourceTranspiler interface, and never refers to a format's module directly.
 */
class FormatModulesNotImportedTest {
   private val formatPackages = listOf(
      "lang.taxi.generators.rdf",
      "lang.taxi.generators.openApi",
      "lang.taxi.generators.avro",
      "lang.taxi.generators.protobuf",
      "lang.taxi.generators.soap",
      "lang.taxi.xsd"
   ).map { Regex("\\b" + Regex.escape(it) + "\\b") }

   @Test
   fun `main code doesn't refer to a format's module`() {
      val offenders = Files.walk(Path.of("src/main")).use { paths ->
         paths.filter { it.extension == "kt" || it.extension == "java" }
            .filter { file -> file.readText().let { code -> formatPackages.any { it.containsMatchIn(code) } } }
            .map { it.toString() }
            .toList()
      }
      offenders.shouldBeEmpty()
   }
}
