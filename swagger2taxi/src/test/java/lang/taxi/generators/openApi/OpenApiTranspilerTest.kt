package lang.taxi.generators.openApi

import com.typesafe.config.ConfigFactory
import io.github.config4k.extract
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import lang.taxi.CompilationError
import lang.taxi.compiled
import lang.taxi.generators.UntypedScalarTyping
import lang.taxi.messages.Severity
import lang.taxi.packages.SourceTranspiler
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TranspileResult
import lang.taxi.packages.generatedSourceName
import lang.taxi.packages.isSettingsFile
import lang.taxi.sources.SourceCode
import org.junit.jupiter.api.Test
import java.nio.file.Paths
import java.util.ServiceLoader

class OpenApiTranspilerTest {
   private val project = TaxiPackageProject(name = "com.acme/petstore", version = "0.1.0")
   private val transpiler = OpenApiTranspiler()

   private val petstoreSpec = """
openapi: 3.0.3
info:
  title: Petstore
  version: 1.0.0
servers:
  - url: http://petstore.acme.com
paths:
  /pets/{id}:
    get:
      operationId: getPet
      parameters:
        - name: id
          in: path
          required: true
          schema:
            type: string
      responses:
        "200":
          description: A pet
          content:
            application/json:
              schema:
                ${'$'}ref: "#/components/schemas/Pet"
components:
  schemas:
    Pet:
      type: object
      properties:
        name:
          type: string
""".trimIndent()

   private val ordersSpec = """
openapi: 3.0.3
info:
  title: Orders
  version: 1.0.0
servers:
  - url: http://orders.acme.com
paths: {}
components:
  schemas:
    Order:
      type: object
      properties:
        orderId:
          type: string
""".trimIndent()

   private fun petstore(spec: String = petstoreSpec) = SourceCode("src/openapi/petstore.yaml", spec)
   private fun petstoreSettings(content: String) = SourceCode("src/openapi/petstore.taxi.conf", content)

   @Test
   fun `is found on the classpath`() {
      ServiceLoader.load(SourceTranspiler::class.java).map { it::class }.shouldContain(OpenApiTranspiler::class)
   }

   @Test
   fun `gives nothing, and no errors, when given only settings files`() {
      transpiler.transpile(project, listOf(petstoreSettings("defaultNamespace: com.acme.pets"))) shouldBe TranspileResult.EMPTY
   }

   @Test
   fun `settings files are the ones ending in taxi conf`() {
      transpiler.isSettingsFile("petstore.taxi.conf").shouldBe(true)
      transpiler.isSettingsFile("petstore.yaml").shouldBe(false)
      transpiler.isSettingsFile("taxi.conf").shouldBe(false)
   }

   @Test
   fun `converts a spec using the namespace and base path from its settings file`() {
      val result = transpiler.transpile(
         project,
         listOf(
            petstore(),
            petstoreSettings(
               """
               defaultNamespace: com.acme.pets
               serviceBasePath: "http://localhost:9000"
               """.trimIndent()
            )
         )
      )

      result.messages.shouldBeEmpty()
      result.sources.map { it.sourceName.substringBeforeLast('_') }.distinct().shouldContainExactly("GeneratedFrom_src/openapi/petstore.yaml")
      val schema = result.sources.map { it.content }.compiled()
      schema.containsType("com.acme.pets.Pet").shouldBe(true)
      result.sources.first().content.shouldContain("url = \"http://localhost:9000/pets/{id}\"")
   }

   @Test
   fun `converts each spec with its own settings`() {
      val result = transpiler.transpile(
         project,
         listOf(
            petstore(),
            SourceCode("src/orders/orders.v1.taxi.conf", "defaultNamespace: com.acme.orders"),
            petstoreSettings("defaultNamespace: com.acme.pets"),
            SourceCode("src/orders/orders.v1.json", ordersSpec),
         )
      )

      result.messages.shouldBeEmpty()
      result.sources.map { it.sourceName.substringBeforeLast('_') }.distinct()
         .shouldContainExactly("GeneratedFrom_src/openapi/petstore.yaml", "GeneratedFrom_src/orders/orders.v1.json")
      val schema = result.sources.map { it.content }.compiled()
      schema.containsType("com.acme.pets.Pet").shouldBe(true)
      schema.containsType("com.acme.orders.Order").shouldBe(true)
   }

   @Test
   fun `specs with the same name in different directories get different generated names`() {
      val projectOnDisk = project.copy(sourceRoot = "src/", taxiConfFile = Paths.get("/project/taxi.conf"))
      fun onDisk(path: String, content: String) = SourceCode("file:///project/$path", content, Paths.get("/project/$path"))
      val result = transpiler.transpile(
         projectOnDisk,
         listOf(
            onDisk("src/openapi/v1/petstore.yaml", petstoreSpec),
            onDisk("src/openapi/v1/petstore.taxi.conf", "defaultNamespace: com.acme.pets.v1"),
            onDisk("src/openapi/v2/petstore.yaml", petstoreSpec),
            onDisk("src/openapi/v2/petstore.taxi.conf", "defaultNamespace: com.acme.pets.v2"),
         )
      )

      result.messages.shouldBeEmpty()
      result.sources.map { it.sourceName }.shouldContainExactly(
         listOf("v1", "v2").flatMap { version ->
            (0 until result.sources.size / 2).map {
               projectOnDisk.generatedSourceName("GeneratedFrom_src/openapi/$version/petstore.yaml_$it.taxi")
            }
         }
      )
   }

   @Test
   fun `settings file is matched by directory as well as name`() {
      val result = transpiler.transpile(
         project,
         listOf(petstore(), SourceCode("src/other/petstore.taxi.conf", "defaultNamespace: com.acme.pets"))
      )
      result.sources.shouldBeEmpty()
      result.messages.single().sourceName.shouldBe("src/openapi/petstore.yaml")
   }

   @Test
   fun `a spec without a settings file is an error on the spec, and other specs still convert`() {
      val result = transpiler.transpile(
         project,
         listOf(
            petstore(),
            SourceCode("src/openapi/orders.yaml", ordersSpec),
            SourceCode("src/openapi/orders.taxi.conf", "defaultNamespace: com.acme.orders"),
         )
      )

      val error = result.messages.single() as CompilationError
      error.severity.shouldBe(Severity.ERROR)
      error.sourceName.shouldBe("src/openapi/petstore.yaml")
      error.detailMessage.shouldContain("petstore.taxi.conf")
      error.detailMessage.shouldContain("defaultNamespace")
      result.sources.map { it.sourceName.substringBeforeLast('_') }.distinct().shouldContainExactly("GeneratedFrom_src/openapi/orders.yaml")
   }

   @Test
   fun `a settings file without defaultNamespace is an error on the settings file`() {
      val result = transpiler.transpile(project, listOf(petstore(), petstoreSettings("serviceBasePath: \"http://x\"")))

      result.sources.shouldBeEmpty()
      val error = result.messages.single() as CompilationError
      error.severity.shouldBe(Severity.ERROR)
      error.sourceName.shouldBe("src/openapi/petstore.taxi.conf")
      error.detailMessage.shouldContain("defaultNamespace")
   }

   @Test
   fun `a settings file that can't be parsed is an error on the settings file`() {
      val result = transpiler.transpile(project, listOf(petstore(), petstoreSettings("defaultNamespace: {{{")))

      result.sources.shouldBeEmpty()
      result.messages.single().sourceName.shouldBe("src/openapi/petstore.taxi.conf")
   }

   @Test
   fun `untypedScalars is read from the settings file`() {
      val result = transpiler.transpile(
         project,
         listOf(petstore(), petstoreSettings("defaultNamespace: com.acme.pets\nuntypedScalars: Primitive"))
      )
      result.messages.shouldBeEmpty()
      result.sources.map { it.content }.compiled()
         .objectType("com.acme.pets.Pet").field("name").type.qualifiedName.shouldBe("lang.taxi.String")
   }

   @Test
   fun `settings written as a settings file are read back the same`() {
      val settings = OpenApiSpecSettings(
         defaultNamespace = "com.acme.pets",
         serviceBasePath = "https://acme.com/a \"quoted\" path",
         untypedScalars = UntypedScalarTyping.Primitive
      )
      ConfigFactory.parseString(settings.toConf()).extract<OpenApiSpecSettings>() shouldBe settings

      val withoutBasePath = OpenApiSpecSettings(defaultNamespace = "com.acme.pets")
      ConfigFactory.parseString(withoutBasePath.toConf()).extract<OpenApiSpecSettings>() shouldBe withoutBasePath
   }

   @Test
   fun `a spec's settings file is named after it, in the same directory`() {
      OpenApiTranspiler.settingsFileName("openapi/petstore.yaml") shouldBe "openapi/petstore.taxi.conf"
      OpenApiTranspiler.settingsFileName("api.v1/petstore") shouldBe "api.v1/petstore.taxi.conf"
   }

   @Test
   fun `converter warnings come back as warnings on the spec`() {
      val spec = petstoreSpec.replace(
         "          schema:\n            type: string",
         "          schema:\n            type: string\n            x-taxi-annotations:\n              - name: com.acme.Ignored"
      )
      val result = transpiler.transpile(project, listOf(petstore(spec), petstoreSettings("defaultNamespace: com.acme.pets")))

      val warning = result.messages.single() as CompilationError
      warning.severity.shouldBe(Severity.WARNING)
      warning.sourceName.shouldBe("src/openapi/petstore.yaml")
      warning.detailMessage.shouldContain("x-taxi-annotations")
      result.sources.shouldNotBeEmpty()
   }

   @Test
   fun `a spec that isn't OpenAPI is an error on the spec, not an exception`() {
      val result = transpiler.transpile(
         project,
         listOf(petstore("swagger: \"2.0\"\ninfo:\n  title: Old\n"), petstoreSettings("defaultNamespace: com.acme.pets"))
      )

      result.sources.shouldBeEmpty()
      val error = result.messages.single() as CompilationError
      error.severity.shouldBe(Severity.ERROR)
      error.sourceName.shouldBe("src/openapi/petstore.yaml")
      error.detailMessage.shouldContain("petstore.yaml")
   }
}
