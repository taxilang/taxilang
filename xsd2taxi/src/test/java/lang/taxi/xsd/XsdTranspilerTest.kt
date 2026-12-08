package lang.taxi.xsd

import com.google.common.io.Resources
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import lang.taxi.Compiler
import lang.taxi.messages.Severity
import lang.taxi.packages.SourceTranspiler
import lang.taxi.packages.SourcesTypes
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TranspileResult
import lang.taxi.packages.generatedSourceName
import lang.taxi.packages.isSettingsFile
import lang.taxi.sources.SourceCode
import java.nio.file.Paths
import java.util.ServiceLoader
import kotlin.io.path.toPath

class XsdTranspilerTest : DescribeSpec({
   val project = TaxiPackageProject(name = "com.acme/orders", version = "1.0.0")
   val transpiler = XsdTranspiler()

   val ordersXsd = xsd(
      """
      <xsd:element name="PurchaseOrder" type="tns:PurchaseOrderType"/>
      <xsd:complexType name="PurchaseOrderType">
         <xsd:sequence>
            <xsd:element name="customerName" type="xsd:string"/>
         </xsd:sequence>
         <xsd:attribute name="OrderDate" type="xsd:date"/>
      </xsd:complexType>
      """
   )

   fun compile(sources: List<SourceCode>) = Compiler(sources).compileWithMessages()

   describe("converting XSDs in a project") {
      it("is found on the classpath") {
         ServiceLoader.load(SourceTranspiler::class.java).map { it::class }.shouldContain(XsdTranspiler::class)
      }

      it("treats only xsd.taxi.conf as a settings file") {
         transpiler.isSettingsFile("xsd.taxi.conf") shouldBe true
         transpiler.isSettingsFile("orders.xsd") shouldBe false
         transpiler.isSettingsFile("orders.taxi.conf") shouldBe false
      }

      it("gives nothing, and no errors, when given only settings files") {
         transpiler.transpile(project, listOf(SourceCode("schemas/xsd.taxi.conf", "defaultModelModifiers = []"))) shouldBe
            TranspileResult.EMPTY
      }

      it("converts an XSD given as content only, and the generated Taxi compiles") {
         val result = transpiler.transpile(project, listOf(SourceCode("schemas/orders.xsd", ordersXsd)))
         result.messages.shouldBeEmpty()
         result.sources.shouldNotBeEmpty()
         result.sources.map { it.sourceName }.forEach { it.startsWith("GeneratedFrom_schemas/orders.xsd_") shouldBe true }
         val (messages, doc) = compile(result.sources)
         messages.filter { it.severity == Severity.ERROR }.shouldBeEmpty()
         doc.model("org.tempuri.PurchaseOrderType").modifiers.map { it.token }.shouldContainExactly("closed")
      }

      it("applies a settings file in the same directory, given as content") {
         val settings = SourceCode("schemas/xsd.taxi.conf", "defaultModelModifiers = []")
         val result = transpiler.transpile(project, listOf(SourceCode("schemas/orders.xsd", ordersXsd), settings))
         result.messages.shouldBeEmpty()
         result.sources.joinToString("\n") { it.content }.shouldNotContain("closed model PurchaseOrderType")
         compile(result.sources).first.filter { it.severity == Severity.ERROR }.shouldBeEmpty()
      }

      it("gives XSDs with the same name in different directories different generated names") {
         val projectOnDisk = project.copy(sourceRoot = "src/", taxiConfFile = Paths.get("/project/taxi.conf"))
         fun onDisk(path: String) = SourceCode("file:///project/$path", ordersXsd, Paths.get("/project/$path"))
         val result = transpiler.transpile(projectOnDisk, listOf(onDisk("src/xsd/v1/orders.xsd"), onDisk("src/xsd/v2/orders.xsd")))
         result.messages.shouldBeEmpty()
         val perFile = result.sources.size / 2
         result.sources.map { it.sourceName }.shouldContainExactly(
            listOf("v1", "v2").flatMap { version ->
               (0 until perFile).map { projectOnDisk.generatedSourceName("GeneratedFrom_src/xsd/$version/orders.xsd_$it.taxi") }
            }
         )
      }

      it("gives an error on a settings file held only as content that sets import overrides, and doesn't convert the XSDs") {
         val settings = SourceCode("schemas/xsd.taxi.conf", """xsdImportOverrides { "http://example.com/common" = "/etc/common.xsd" }""")
         val result = transpiler.transpile(project, listOf(SourceCode("schemas/orders.xsd", ordersXsd), settings))
         result.sources.shouldBeEmpty()
         val error = result.messages.single()
         error.sourceName shouldBe "schemas/xsd.taxi.conf"
         error.severity shouldBe Severity.ERROR
         error.detailMessage.shouldContain("project on disk")
      }

      it("applies the settings file to every XSD, including those in the directories below it") {
         val settings = SourceCode("schemas/xsd.taxi.conf", "defaultModelModifiers = []")
         val result = transpiler.transpile(project, listOf(SourceCode("schemas/v1/orders.xsd", ordersXsd), settings))
         result.messages.shouldBeEmpty()
         result.sources.joinToString("\n") { it.content }.shouldNotContain("closed model PurchaseOrderType")
      }

      it("in a project on disk, uses only the settings file in the directory the pattern starts from") {
         val projectOnDisk = project.copy(
            taxiConfFile = Paths.get("/project/taxi.conf"),
            additionalSources = mapOf(SourcesTypes.XSD to "xsd/**/*")
         )
         fun onDisk(path: String, content: String) = SourceCode("file:///project/$path", content, Paths.get("/project/$path"))
         // The pattern also matches a settings file further down, which is ignored
         val nested = onDisk("xsd/v1/xsd.taxi.conf", "defaultModelModifiers = [ NOT_A_MODIFIER ]")
         val settings = onDisk("xsd/xsd.taxi.conf", "defaultModelModifiers = []")
         val result = transpiler.transpile(projectOnDisk, listOf(onDisk("xsd/v1/orders.xsd", ordersXsd), nested, settings))
         result.messages.shouldBeEmpty()
         result.sources.joinToString("\n") { it.content }.shouldNotContain("closed model PurchaseOrderType")
      }

      it("reads imports overridden in the settings file relative to its directory") {
         val mainXsd = Resources.getResource("samples/small-xsd-with-imports/main.xsd").toURI().toPath()
         val directory = mainXsd.parent
         val settings = SourceCode(
            "xsd.taxi.conf",
            """xsdImportOverrides { "http://example.com/common" = "common-types.xsd" }""",
            directory.resolve("xsd.taxi.conf")
         )
         val result = transpiler.transpile(project, listOf(SourceCode.from(mainXsd), settings))
         result.messages.shouldBeEmpty()
         // The types come from the imported file
         result.sources.joinToString("\n") { it.content }.shouldContain("HSFStdSterlingAmountType")
      }

      it("gives an error on an XSD that can't be converted, and still converts the others") {
         val result = transpiler.transpile(
            project,
            listOf(
               SourceCode("schemas/broken.xsd", "<xsd:schema xmlns:xsd=\"http://www.w3.org/2001/XMLSchema\">\n<xsd:element"),
               SourceCode("schemas/orders.xsd", ordersXsd)
            )
         )
         result.messages.shouldHaveSize(1)
         val error = result.messages.single()
         error.sourceName shouldBe "schemas/broken.xsd"
         error.severity shouldBe Severity.ERROR
         error.line shouldBe 2
         result.sources.shouldNotBeEmpty()
         result.sources.all { it.sourceName.startsWith("GeneratedFrom_schemas/orders.xsd_") } shouldBe true
      }

      it("gives an error on an XSD that includes another by a relative location, as it's read from its content") {
         val includingXsd = """<xsd:schema xmlns:xsd="http://www.w3.org/2001/XMLSchema">
            <xsd:include schemaLocation="common.xsd"/>
         </xsd:schema>"""
         val result = transpiler.transpile(project, listOf(SourceCode("schemas/main.xsd", includingXsd)))
         result.sources.shouldBeEmpty()
         result.messages.single().detailMessage.shouldContain("common.xsd")
      }

      it("gives an error on a settings file that can't be read, and doesn't convert the XSDs") {
         val settings = SourceCode("schemas/xsd.taxi.conf", "defaultModelModifiers = [ NOT_A_MODIFIER ]")
         val result = transpiler.transpile(project, listOf(SourceCode("schemas/orders.xsd", ordersXsd), settings))
         result.sources.shouldBeEmpty()
         result.messages.single().sourceName shouldBe "schemas/xsd.taxi.conf"
         result.messages.single().severity shouldBe Severity.ERROR
      }
   }
})
