package lang.taxi.xsd

import com.google.common.io.Resources
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import lang.taxi.packages.SourcesTypes
import lang.taxi.packages.TaxiPackageLoader
import lang.taxi.packages.TaxiPackageSources
import lang.taxi.packages.TaxiSourcesLoader
import lang.taxi.sources.SourceCode
import org.taxilang.packagemanager.NoOpDependencyFetcher
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.toPath
import kotlin.io.path.writeText

/**
 * XSDs in a project on disk, loaded by [TaxiSourcesLoader], which reads the settings file before the transpiler is
 * given it.
 */
class XsdLoadingSpec : DescribeSpec({
   it("converts with the same settings when the loader reads the settings file first, including import overrides keyed by URL") {
      val root = Files.createTempDirectory("xsd-loading")
      fun write(relativePath: String, content: String): Path {
         val path = root.resolve(relativePath)
         path.parent.createDirectories()
         path.writeText(content)
         return path
      }
      val samples = Resources.getResource("samples/small-xsd-with-imports/main.xsd").toURI().toPath().parent
      val mainXsd = write("xsd/main.xsd", samples.resolve("main.xsd").readText())
      write("xsd/imported/common-types.xsd", samples.resolve("common-types.xsd").readText())
      val settings = write(
         "xsd/${XsdTranspiler.SETTINGS_FILE_NAME}",
         """
         xsdImportOverrides { "http://example.com/common" = "imported/common-types.xsd" }
         defaultModelModifiers = []
         """.trimIndent()
      )
      write("taxi.conf", "name: acme/docs\nversion: 0.1.0\nsourceRoot: src/\nadditionalSources: { \"${SourcesTypes.XSD}\" = \"xsd/*.xsd\" }")
      val project = TaxiPackageLoader.forDirectoryContainingTaxiFile(root).load()
      fun TaxiPackageSources.generated(): String =
         sources.filter { it.sourceName.contains("GeneratedFrom_") }.sortedBy { it.sourceName }.joinToString("\n") { it.content }

      val fromFiles = XsdTranspiler().transpile(project, listOf(SourceCode.from(mainXsd), SourceCode.from(settings)))
      fromFiles.messages.shouldBeEmpty()
      val expected = fromFiles.sources.sortedBy { it.sourceName }.joinToString("\n") { it.content }
      // The types come from the imported file, and models aren't closed
      expected shouldContain "HSFStdSterlingAmountType"
      expected.contains("closed model") shouldBe false

      val normally = TaxiSourcesLoader.loadPackage(root, project)
      normally.messages.shouldBeEmpty()
      normally.generated() shouldBe expected
      val selfContained = TaxiSourcesLoader.loadPackageAndDependencies(root, project, NoOpDependencyFetcher, selfContained = true)
      selfContained.messages.shouldBeEmpty()
      selfContained.generated() shouldBe expected
   }
})
