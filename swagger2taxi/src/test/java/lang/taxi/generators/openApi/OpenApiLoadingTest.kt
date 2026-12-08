package lang.taxi.generators.openApi

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import lang.taxi.messages.Severity
import lang.taxi.packages.SourcesTypes
import lang.taxi.packages.TaxiPackageLoader
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TaxiPackageSources
import lang.taxi.packages.TaxiSourcesLoader
import lang.taxi.sources.SourceCode
import lang.taxi.types.SourceNames
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.taxilang.packagemanager.NoOpDependencyFetcher
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * OpenAPI specs in a project on disk, loaded by [TaxiSourcesLoader], which reads each settings file before the
 * transpiler is given it.
 */
class OpenApiLoadingTest {
   @field:TempDir
   lateinit var root: Path

   private val petstoreSpec = """
openapi: 3.0.3
info:
  title: Petstore
  version: 1.0.0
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

   private fun write(relativePath: String, content: String): Path {
      val path = root.resolve(relativePath)
      path.parent.createDirectories()
      path.writeText(content)
      return path
   }

   private fun project(): TaxiPackageProject {
      write(
         "taxi.conf",
         "name: acme/pets\nversion: 0.1.0\nsourceRoot: src/\nadditionalSources: { \"${SourcesTypes.OPENAPI}\" = \"openapi/*.yaml\" }"
      )
      return TaxiPackageLoader.forDirectoryContainingTaxiFile(root).load()
   }

   private fun normally(): TaxiPackageSources = TaxiSourcesLoader.loadPackage(root, project())

   private fun selfContained(): TaxiPackageSources =
      TaxiSourcesLoader.loadPackageAndDependencies(root, project(), NoOpDependencyFetcher, selfContained = true)

   private fun TaxiPackageSources.generated(): String =
      sources.filter { it.sourceName.contains("GeneratedFrom_") }.sortedBy { it.sourceName }.joinToString("\n") { it.content }

   @Test
   fun `a settings file that can't be read is an error on that spec, and the other specs still convert`() {
      write("openapi/petstore.yaml", petstoreSpec)
      val brokenSettings = write("openapi/petstore.taxi.conf", "defaultNamespace: {")
      write("openapi/orders.yaml", ordersSpec)
      write("openapi/orders.taxi.conf", "defaultNamespace: com.acme.orders")

      val sources = normally()

      val error = sources.messages.filter { it.severity == Severity.ERROR }.single()
      error.sourceName shouldBe SourceNames.normalize(brokenSettings.toUri())
      error.detailMessage shouldContain "The settings file for the OpenAPI spec petstore.yaml couldn't be read."
      sources.generated() shouldContain "com.acme.orders"
   }

   @Test
   fun `the settings a spec is converted with are the same when the loader reads its settings file first`() {
      val spec = write("openapi/petstore.yaml", petstoreSpec)
      val settings = write(
         "openapi/petstore.taxi.conf",
         """
         defaultNamespace: com.acme.pets
         // A url, in quotes
         serviceBasePath: "http://pets.acme.com:9000/api"
         untypedScalars: Primitive
         """.trimIndent()
      )
      val project = project()
      val fromFiles = OpenApiTranspiler().transpile(project, listOf(SourceCode.from(spec), SourceCode.from(settings)))
      fromFiles.messages.shouldBeEmpty()
      val expected = fromFiles.sources.sortedBy { it.sourceName }.joinToString("\n") { it.content }
      expected shouldContain "namespace com.acme.pets"
      expected shouldContain "http://pets.acme.com:9000/api/pets/{id}"
      // untypedScalars: Primitive, so the field isn't given a type of its own
      expected shouldContain "name : String"

      normally().messages.shouldBeEmpty()
      normally().generated() shouldBe expected
      selfContained().messages.shouldBeEmpty()
      selfContained().generated() shouldBe expected
   }
}
