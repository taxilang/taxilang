package lang.taxi.generators.soap

import com.google.common.io.Resources
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import lang.taxi.Compiler
import lang.taxi.messages.Severity
import lang.taxi.packages.SourceTranspiler
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.sources.SourceCode
import lang.taxi.types.SourceNames
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.ServiceLoader
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

class WsdlTranspilerTest {

   @TempDir
   @JvmField
   var folder: Path? = null

   private val projectRoot by lazy { folder!! }
   private val project by lazy {
      TaxiPackageProject(name = "acme/countries", version = "0.1.0", sourceRoot = "src/", taxiConfFile = projectRoot.resolve("taxi.conf"))
   }

   /** Copies a test resource into the project's `wsdl` directory, and reads it as the loader would */
   private fun projectFile(resource: String, fileName: String = resource.substringAfterLast('/')): SourceCode {
      val file = projectRoot.resolve("wsdl").createDirectories().resolve(fileName)
      file.writeText(Resources.getResource(resource).readText())
      return SourceCode.from(file)
   }

   private fun generatedName(index: Int) =
      SourceNames.normalize(projectRoot.resolve("src/GeneratedFromWsdl__$index.taxi").normalize().toUri())

   private fun compileErrors(sources: List<SourceCode>) =
      Compiler(sources).compileWithMessages().first.filter { it.severity == Severity.ERROR }

   @Test
   fun `is found on the classpath`() {
      ServiceLoader.load(SourceTranspiler::class.java).map { it::class }.shouldContain(WsdlTranspiler::class)
   }

   @Test
   fun `converts a wsdl on disk to taxi that compiles`() {
      val wsdl = projectFile("TrimmedCountryInfoServiceSpec.wsdl")
      val result = WsdlTranspiler().transpile(project, listOf(wsdl))

      result.messages.filter { it.severity == Severity.ERROR }.shouldBeEmpty()
      result.sources.map { it.sourceName }.shouldContainExactly(result.sources.indices.map { generatedName(it) })
      compileErrors(result.sources).shouldBeEmpty()
      Compiler(result.sources).compile().containsService("org.oorsprong.CountryInfoService").shouldBe(true)
      result.sourceMap.containsService("org.oorsprong.CountryInfoService").shouldBe(true)
   }

   @Test
   fun `generates the same taxi as converting the wsdl from its location`() {
      val wsdl = projectFile("TrimmedCountryInfoServiceSpec.wsdl")
      val result = WsdlTranspiler().transpile(project, listOf(wsdl))

      result.sources.map { it.content } shouldBe TaxiGenerator().wsdlToGeneratedSources(wsdl.path!!.toUri()).first.taxi
   }

   @Test
   fun `reads the xsd files a wsdl imports, and doesn't convert them on their own`() {
      val xsd = projectFile("wsdl-with-imports/country-info-types.xsd")
      val wsdl = projectFile("wsdl-with-imports/CountryInfoService.wsdl")
      val result = WsdlTranspiler().transpile(project, listOf(xsd, wsdl))

      result.messages.filter { it.severity == Severity.ERROR }.shouldBeEmpty()
      result.sources.map { it.content } shouldBe TaxiGenerator().wsdlToGeneratedSources(wsdl.path!!.toUri()).first.taxi
      compileErrors(result.sources).shouldBeEmpty()
      Compiler(result.sources).compile().containsService("org.oorsprong.CountryInfoService").shouldBe(true)
      result.messages.shouldBeEmpty()
   }

   @Test
   fun `the source map names a wsdl and the xsd files it imports by their paths in the project`() {
      val xsd = projectFile("wsdl-with-imports/country-info-types.xsd")
      val wsdl = projectFile("wsdl-with-imports/CountryInfoService.wsdl")
      val result = WsdlTranspiler().transpile(project, listOf(xsd, wsdl))

      result.sourceMap.getSourceFileName("org.oorsprong.CountryInfoService") shouldBe
         listOf("wsdl/CountryInfoService.wsdl", "wsdl/country-info-types.xsd")
   }

   @Test
   fun `warns about an imported xsd that the project's pattern doesn't match`() {
      projectFile("wsdl-with-imports/country-info-types.xsd")
      val wsdl = projectFile("wsdl-with-imports/CountryInfoService.wsdl")
      val result = WsdlTranspiler().transpile(project, listOf(wsdl))

      val warning = result.messages.single()
      warning.severity shouldBe Severity.WARNING
      warning.sourceName shouldBe wsdl.sourceName
      warning.detailMessage shouldContain "CountryInfoService.wsdl imports country-info-types.xsd"
      compileErrors(result.sources).shouldBeEmpty()
   }

   @Test
   fun `converts nothing when no file is a wsdl`() {
      val xsd = projectFile("wsdl-with-imports/country-info-types.xsd")
      val result = WsdlTranspiler().transpile(project, listOf(xsd))

      result.sources.shouldBeEmpty()
      result.messages.shouldBeEmpty()
   }

   @Test
   fun `a wsdl that can't be converted gives an error on that file, and the others still convert`() {
      val broken = projectRoot.resolve("wsdl").createDirectories().resolve("broken.wsdl")
      broken.writeText("""<definitions xmlns="http://schemas.xmlsoap.org/wsdl/"><types>""")
      val brokenFile = SourceCode.from(broken)
      val good = projectFile("TrimmedCountryInfoServiceSpec.wsdl")
      val result = WsdlTranspiler().transpile(project, listOf(brokenFile, good))

      val errors = result.messages.filter { it.severity == Severity.ERROR }
      errors.shouldHaveSize(1)
      errors.single().sourceName shouldBe brokenFile.sourceName
      errors.single().detailMessage.shouldContain("couldn't be converted to Taxi")
      result.sources.map { it.content } shouldBe TaxiGenerator().wsdlToGeneratedSources(good.path!!.toUri()).first.taxi
      compileErrors(result.sources).shouldBeEmpty()
   }

   @Test
   fun `a wsdl held only as content gives an error on that file, as its imports can't be found`() {
      val inMemoryProject = TaxiPackageProject(name = "acme/countries", version = "0.1.0")
      val wsdl = SourceCode(
         "TrimmedCountryInfoServiceSpec.wsdl",
         Resources.getResource("TrimmedCountryInfoServiceSpec.wsdl").readText()
      )
      val result = WsdlTranspiler().transpile(inMemoryProject, listOf(wsdl))

      result.sources.shouldBeEmpty()
      val error = result.messages.single()
      error.severity shouldBe Severity.ERROR
      error.sourceName shouldBe "TrimmedCountryInfoServiceSpec.wsdl"
      error.detailMessage.shouldContain("project on disk")
   }
}
