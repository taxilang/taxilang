package lang.taxi.generators.avro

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
import lang.taxi.packages.TaxiPackageLoader
import lang.taxi.packages.TaxiSourcesLoader
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.generatedSourceName
import lang.taxi.sources.SourceCode
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Paths
import java.util.ServiceLoader
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

class AvroTranspilerTest {
   // Loaded from /project, as the loader passes it
   private val project = TaxiPackageProject(
      name = "acme/films",
      version = "0.1.0",
      sourceRoot = "src/",
      taxiConfFile = Paths.get("/project/taxi.conf")
   )

   private fun avroFile(resource: String, directory: String = "src/avro") = SourceCode(
      "file:///project/$directory/$resource",
      Resources.getResource(resource).readText(),
      Paths.get("/project/$directory/$resource")
   )

   // The generator writes one source per namespace, and addressBook.avsc has four
   private fun addressBookSourceNames(directory: String = "src/avro") =
      (0..3).map { project.generatedSourceName("GeneratedFrom_$directory/addressBook.avsc_$it.taxi") }

   @Test
   fun `is found on the classpath`() {
      ServiceLoader.load(SourceTranspiler::class.java).map { it::class }.shouldContain(AvroTranspiler::class)
   }

   @Test
   fun `converts each file to taxi that compiles`() {
      val result = AvroTranspiler().transpile(project, listOf(avroFile("addressBook.avsc")))

      result.messages.shouldBeEmpty()
      result.sources.map { it.sourceName }.shouldContainExactly(addressBookSourceNames())
      val (messages, document) = Compiler(result.sources).compileWithMessages()
      messages.filter { it.severity == Severity.ERROR }.shouldBeEmpty()
      document.model("simple.AddressBook").fields.map { it.name }.shouldContainExactly("people")
   }

   @Test
   fun `a project loaded from disk has the avro file each type came from`() {
      val projectRoot = Files.createTempDirectory("avro-project")
      projectRoot.resolve("taxi.conf").writeText("name: acme/films\nversion: 0.1.0\nadditionalSources: { \"@taxi/avro\" = \"avro/*.avsc\" }")
      projectRoot.resolve("avro").createDirectories().resolve("addressBook.avsc")
         .writeText(Resources.getResource("addressBook.avsc").readText())

      val sources = TaxiSourcesLoader.loadPackage(projectRoot, TaxiPackageLoader.forDirectoryContainingTaxiFile(projectRoot).load())

      sources.sourceMap.getSourceFileNameForType("simple.AddressBook") shouldBe listOf("avro/addressBook.avsc")
   }

   @Test
   fun `converts a file given as content only, named by its source name`() {
      val inMemoryProject = TaxiPackageProject(name = "acme/films", version = "0.1.0")
      val file = SourceCode("addressBook.avsc", Resources.getResource("addressBook.avsc").readText())
      val result = AvroTranspiler().transpile(inMemoryProject, listOf(file))

      result.messages.shouldBeEmpty()
      result.sources.map { it.sourceName }.shouldContainExactly((0..3).map { "GeneratedFrom_addressBook.avsc_$it.taxi" })
   }

   @Test
   fun `files with the same name in different directories get different generated names`() {
      val result = AvroTranspiler().transpile(
         project,
         listOf(avroFile("addressBook.avsc", "src/avro/v1"), avroFile("addressBook.avsc", "src/avro/v2"))
      )

      result.sources.map { it.sourceName }
         .shouldContainExactly(addressBookSourceNames("src/avro/v1") + addressBookSourceNames("src/avro/v2"))
   }

   @Test
   fun `generates the same taxi as converting the file by its path from the project root`() {
      val content = Resources.getResource("addressBook.avsc").readText()
      val result = AvroTranspiler().transpile(project, listOf(avroFile("addressBook.avsc")))

      result.sources.map { it.content } shouldBe TaxiGenerator().generate(content, "src/avro/addressBook.avsc").taxi
   }

   @Test
   fun `a file that can't be converted gives an error on that file, and the others still convert`() {
      val badFile = SourceCode(
         "file:///project/src/avro/broken.avsc",
         """{ "type": "record", "name": """,
         Paths.get("/project/src/avro/broken.avsc")
      )
      val result = AvroTranspiler().transpile(project, listOf(badFile, avroFile("addressBook.avsc")))

      result.messages.shouldHaveSize(1)
      val error = result.messages.single()
      error.sourceName shouldBe "file:///project/src/avro/broken.avsc"
      error.severity shouldBe Severity.ERROR
      error.line shouldBe 1
      error.char shouldBe 0
      error.detailMessage.shouldContain("broken.avsc")
      result.sources.map { it.sourceName }.shouldContainExactly(addressBookSourceNames())
   }
}
