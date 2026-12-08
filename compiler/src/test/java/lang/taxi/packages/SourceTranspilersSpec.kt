package lang.taxi.packages

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import lang.taxi.CompilationException
import lang.taxi.Compiler
import lang.taxi.generators.SourceMap
import lang.taxi.messages.Severity
import lang.taxi.sources.SourceCode
import lang.taxi.types.SourceNames
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * A transpiler for `.fake` files, which records the files it was given, and turns each into a model named after it.
 * Given [fileToKeep], it asks for a file of that name to be kept in the project root, listing the models.
 */
private class FakeTranspiler(
   override val sourcesTypes: List<SourcesType> = listOf("@taxi/fake", "@orbital/fake"),
   private val failure: Exception? = null,
   private val fileToKeep: String? = null
) : SourceTranspiler {
   val calls = mutableListOf<List<SourceCode>>()

   override fun isSettingsFile(fileName: String): Boolean = fileName == "fake.conf"

   override fun transpile(project: TaxiPackageProject, files: List<SourceCode>): TranspileResult {
      calls.add(files)
      if (failure != null) throw failure
      val fakeFiles = files.filter { it.sourceName.endsWith(".fake") }
      val models = fakeFiles.map { "model ${it.content.trim()} {}" }
      val keptPath = fileToKeep?.let { project.packageRootPath?.resolve(it) }
      return TranspileResult(
         listOf(SourceCode(project.generatedSourceName("Fake.taxi"), models.joinToString("\n"))),
         sourceMap = SourceMap(fakeFiles.associate { it.content.trim() to listOf(it.fileName) }, emptyMap()),
         filesToKeep = listOfNotNull(keptPath?.let { SourceCode(it.toString(), models.joinToString("\n"), it) })
      )
   }
}

class SourceTranspilersSpec : DescribeSpec({

   fun writeFile(root: Path, relativePath: String, content: String): Path {
      val path = root.resolve(relativePath)
      path.parent.createDirectories()
      path.writeText(content)
      return path
   }

   /**
    * A project whose taxi.conf has [additionalSources] as written.
    */
   fun project(additionalSources: String, vararg files: Pair<String, String>): Path {
      val root = Files.createTempDirectory("transpiled-project")
      writeFile(root, "taxi.conf", "name: acme/fake\nversion: 0.1.0\nadditionalSources: { $additionalSources }")
      files.forEach { (path, content) -> writeFile(root, path, content) }
      return root
   }

   fun load(root: Path): TaxiPackageProject = TaxiPackageLoader.forDirectoryContainingTaxiFile(root).load()

   fun sourceName(path: Path) = SourceNames.normalize(path.toUri())

   describe("finding the files") {
      it("passes the files the glob matches, with settings files beside them and in a parent directory") {
         val root = project(
            """ "@taxi/fake" = "fake/**/*.fake" """,
            "fake.conf" to "at the root",
            "fake/orders/Order.fake" to "Order",
            "fake/orders/fake.conf" to "beside",
            "fake/Customer.fake" to "Customer",
            "fake/unrelated.conf" to "not a settings file",
            "fake/orders/other.txt" to "not matched"
         )
         val transpiler = FakeTranspiler()

         SourceTranspilerRunner(listOf(transpiler)).transpile(load(root))

         transpiler.calls.single().map { it.sourceName } shouldBe listOf(
            sourceName(root.resolve("fake/Customer.fake")),
            sourceName(root.resolve("fake/orders/Order.fake")),
            sourceName(root.resolve("fake.conf")),
            sourceName(root.resolve("fake/orders/fake.conf"))
         )
      }

      it("doesn't look for settings files above the project root") {
         val outside = Files.createTempDirectory("outside-project")
         writeFile(outside, "fake.conf", "outside the project")
         val root = outside.resolve("project")
         writeFile(root, "taxi.conf", "name: acme/fake\nversion: 0.1.0\nadditionalSources: { \"@taxi/fake\" = \"*.fake\" }")
         writeFile(root, "Order.fake", "Order")
         val transpiler = FakeTranspiler()

         SourceTranspilerRunner(listOf(transpiler)).transpile(load(root))

         transpiler.calls.single().map { it.sourceName } shouldBe listOf(sourceName(root.resolve("Order.fake")))
      }

      it("reads the files under an older key") {
         val root = project(""" "@orbital/fake" = "*.fake" """, "Order.fake" to "Order")
         val transpiler = FakeTranspiler()

         val result = SourceTranspilerRunner(listOf(transpiler)).transpile(load(root))

         transpiler.calls.single().map { it.content } shouldBe listOf("Order")
         result.sources.single().content shouldBe "model Order {}"
      }

      it("passes the files under both keys together, in one call") {
         val root = project(
            """ "@taxi/fake" = "new/*.fake", "@orbital/fake" = "old/*.fake" """,
            "new/Order.fake" to "Order",
            "old/Customer.fake" to "Customer"
         )
         val transpiler = FakeTranspiler()

         SourceTranspilerRunner(listOf(transpiler)).transpile(load(root))

         transpiler.calls.single().map { it.content } shouldBe listOf("Order", "Customer")
      }

      it("doesn't call the transpiler when no files or settings files match, and warns about the key") {
         val root = project(""" "@taxi/fake" = "fake/*.fake" """, "other/fake.conf" to "not found")
         val transpiler = FakeTranspiler()

         val result = SourceTranspilerRunner(listOf(transpiler)).transpile(load(root))

         transpiler.calls.shouldBeEmpty()
         result.sources.shouldBeEmpty()
         val message = result.messages.single()
         message.severity shouldBe Severity.WARNING
         message.sourceName shouldBe sourceName(root.resolve("taxi.conf"))
         message.detailMessage shouldBe "taxi.conf names @taxi/fake files (fake/*.fake), but none were found."
      }

      it("gives the transpiler its settings files when no files match, and warns about the key") {
         val root = project(
            """ "@taxi/fake" = "fake/*.fake" """,
            "fake.conf" to "at the root",
            "fake/fake.conf" to "in the directory the glob starts from"
         )
         val transpiler = FakeTranspiler()

         val result = SourceTranspilerRunner(listOf(transpiler)).transpile(load(root))

         transpiler.calls.single().map { it.sourceName } shouldBe listOf(
            sourceName(root.resolve("fake.conf")),
            sourceName(root.resolve("fake/fake.conf"))
         )
         result.messages.single().detailMessage shouldBe "taxi.conf names @taxi/fake files (fake/*.fake), but none were found."
      }

      it("warns about a key that matches nothing, while converting the files of another") {
         val root = project(""" "@taxi/fake" = "new/*.fake", "@orbital/fake" = "old/*.fake" """, "new/Order.fake" to "Order")
         val transpiler = FakeTranspiler()

         val result = SourceTranspilerRunner(listOf(transpiler)).transpile(load(root))

         result.sources.single().content shouldBe "model Order {}"
         result.messages.single().detailMessage shouldBe "taxi.conf names @orbital/fake files (old/*.fake), but none were found."
      }

      it("doesn't warn about keys when the files are held as content") {
         val project = TaxiPackageProject("acme/fake", "0.1.0", additionalSources = mapOf("@taxi/fake" to "*.fake"))

         val result = SourceTranspilerRunner(listOf(FakeTranspiler())).transpile(project, emptyMap())

         result shouldBe TranspileResult.EMPTY
      }

      it("turns a glob that can't be read into an error on taxi.conf") {
         val root = project(""" "@taxi/fake" = "[" """, "v1/Order.fake" to "Order")
         val transpiler = FakeTranspiler()

         val result = SourceTranspilerRunner(listOf(transpiler)).transpile(load(root))

         transpiler.calls.shouldBeEmpty()
         val message = result.messages.single()
         message.severity shouldBe Severity.ERROR
         message.sourceName shouldBe sourceName(root.resolve("taxi.conf"))
         message.detailMessage shouldStartWith "Couldn't read the @taxi/fake files in acme/fake/0.1.0: "
      }

      it("matches a glob with a group of directories before **") {
         val root = project(
            """ "@taxi/fake" = "{v1,v2}/**/*.fake" """,
            "v1/Order.fake" to "Order", "v2/deep/Trade.fake" to "Trade", "v3/Other.fake" to "Other"
         )
         val transpiler = FakeTranspiler()

         val result = SourceTranspilerRunner(listOf(transpiler)).transpile(load(root))

         result.messages.shouldBeEmpty()
         transpiler.calls.single().map { it.sourceName } shouldBe
            listOf(sourceName(root.resolve("v1/Order.fake")), sourceName(root.resolve("v2/deep/Trade.fake")))
      }

      it("removes a byte order mark from the start of a file") {
         val root = project(""" "@taxi/fake" = "*.fake" """, "Order.fake" to "\uFEFFOrder")
         val transpiler = FakeTranspiler()

         SourceTranspilerRunner(listOf(transpiler)).transpile(load(root))

         transpiler.calls.single().single().content shouldBe "Order"
      }

      it("passes files held as content, without reading the disk") {
         val project = TaxiPackageProject("acme/fake", "0.1.0", additionalSources = mapOf("@orbital/fake" to "*.fake"))
         val transpiler = FakeTranspiler()

         val result = SourceTranspilerRunner(listOf(transpiler))
            .transpile(project, mapOf("@orbital/fake" to listOf(SourceCode("Order.fake", "Order"))))

         result.sources.single().content shouldBe "model Order {}"
      }
   }

   describe("keys with nothing to convert them") {
      it("is an error to name @taxi/ files no transpiler reads") {
         val root = project(""" "@taxi/openapi" = "*.yaml", "@taxi/unheardOf" = "*.x" """)

         val result = SourceTranspilerRunner(emptyList()).transpile(load(root))

         result.messages.map { it.severity } shouldBe listOf(Severity.ERROR, Severity.ERROR)
         result.messages.map { it.sourceName } shouldBe listOf(sourceName(root.resolve("taxi.conf")), sourceName(root.resolve("taxi.conf")))
         result.messages[0].detailMessage shouldBe
            "taxi.conf names @taxi/openapi files, but nothing here can convert them. The swagger2taxi module, which converts them, isn't on the classpath."
         result.messages[1].detailMessage shouldContain "@taxi/unheardOf isn't a kind of source Taxi knows"
      }

      it("leaves alone keys that aren't converted, and keys under other prefixes") {
         val root = project(
            """ "@orbital/config" = "config/*.conf", "@taxi/originalSources" = "src/*", "@taxi/sourcemaps" = "maps/*", "@orbital/openapi" = "*.yaml" """,
            "petstore.yaml" to "openapi: 3.0.0"
         )

         val result = SourceTranspilerRunner(emptyList()).transpile(load(root))

         result shouldBe TranspileResult.EMPTY
      }
   }

   it("turns a transpiler that throws into an error, and tries again next time") {
      val root = project(""" "@taxi/fake" = "*.fake" """, "Order.fake" to "Order")
      val transpiler = FakeTranspiler(failure = IllegalStateException("the fake transpiler broke"))
      val runner = SourceTranspilerRunner(listOf(transpiler))

      val result = runner.transpile(load(root))
      runner.transpile(load(root))

      result.sources.shouldBeEmpty()
      val message = result.messages.single()
      message.severity shouldBe Severity.ERROR
      message.sourceName shouldBe sourceName(root.resolve("taxi.conf"))
      message.detailMessage shouldBe "Couldn't convert the @taxi/fake files in acme/fake/0.1.0: the fake transpiler broke"
      transpiler.calls shouldHaveSize 2
   }

   it("names the kind of exception when a transpiler throws one without a message") {
      val root = project(""" "@taxi/fake" = "*.fake" """, "Order.fake" to "Order")

      val result = SourceTranspilerRunner(listOf(FakeTranspiler(failure = NullPointerException()))).transpile(load(root))

      result.messages.single().detailMessage shouldBe "Couldn't convert the @taxi/fake files in acme/fake/0.1.0: NullPointerException"
   }

   describe("caching") {
      it("doesn't convert again when nothing has changed") {
         val root = project(""" "@taxi/fake" = "*.fake" """, "Order.fake" to "Order")
         val transpiler = FakeTranspiler()
         val runner = SourceTranspilerRunner(listOf(transpiler))

         val first = runner.transpile(load(root))
         // Saved without changing it
         root.resolve("Order.fake").writeText("Order")
         val second = runner.transpile(load(root))

         second shouldBe first
         transpiler.calls shouldHaveSize 1
      }

      it("converts again when a file's content changes") {
         val root = project(""" "@taxi/fake" = "*.fake" """, "Order.fake" to "Order")
         val transpiler = FakeTranspiler()
         val runner = SourceTranspilerRunner(listOf(transpiler))

         runner.transpile(load(root))
         root.resolve("Order.fake").writeText("Invoice")
         val result = runner.transpile(load(root))

         result.sources.single().content shouldBe "model Invoice {}"
         transpiler.calls shouldHaveSize 2
      }

      it("keeps only the latest result for a project") {
         val root = project(""" "@taxi/fake" = "*.fake" """, "Order.fake" to "Order")
         val transpiler = FakeTranspiler()
         val runner = SourceTranspilerRunner(listOf(transpiler))

         runner.transpile(load(root))
         root.resolve("Order.fake").writeText("Invoice")
         runner.transpile(load(root))
         // Back as it was first, but that result was replaced
         root.resolve("Order.fake").writeText("Order")
         val result = runner.transpile(load(root))

         result.sources.single().content shouldBe "model Order {}"
         transpiler.calls shouldHaveSize 3
      }

      it("converts again when a settings file's content changes") {
         val root = project(""" "@taxi/fake" = "*.fake" """, "Order.fake" to "Order", "fake.conf" to "one")
         val transpiler = FakeTranspiler()
         val runner = SourceTranspilerRunner(listOf(transpiler))

         runner.transpile(load(root))
         root.resolve("fake.conf").writeText("two")
         runner.transpile(load(root))

         transpiler.calls shouldHaveSize 2
      }
   }

   it("keeps the source map each transpiler gives") {
      val root = project(""" "@taxi/fake" = "one/*.fake", "@taxi/other" = "two/*.fake" """, "one/a.fake" to "A", "two/b.fake" to "B")
      val transpilers = listOf(FakeTranspiler(), FakeTranspiler(listOf("@taxi/other")))

      val result = SourceTranspilerRunner(transpilers).transpile(load(root))

      result.sourceMap.getSourceFileNameForType("A") shouldBe listOf("a.fake")
      result.sourceMap.getSourceFileNameForType("B") shouldBe listOf("b.fake")
   }

   it("keeps the files each transpiler wants kept in the project") {
      val root = project(""" "@taxi/fake" = "one/*.fake", "@taxi/other" = "two/*.fake" """, "one/a.fake" to "A", "two/b.fake" to "B")
      val transpilers = listOf(FakeTranspiler(fileToKeep = "one.lock"), FakeTranspiler(listOf("@taxi/other"), fileToKeep = "two.lock"))

      val result = SourceTranspilerRunner(transpilers).transpile(load(root))

      result.filesToKeep.map { it.path to it.content } shouldBe listOf(
         root.resolve("one.lock") to "model A {}",
         root.resolve("two.lock") to "model B {}"
      )
   }

   it("reports the messages from loading when the sources are compiled") {
      val root = project(""" "@taxi/openapi" = "*.yaml" """, "orders.taxi" to "model Order {}")
      val project = load(root)
      val transpiled = SourceTranspilerRunner(emptyList()).transpile(project)
      val sources = TaxiPackageSources(project, TaxiSourcesLoader(root).load(), null, transpiled.messages)

      val (messages, document) = Compiler(sources).compileWithMessages()

      messages.map { it.detailMessage } shouldBe transpiled.messages.map { it.detailMessage }
      document.containsType("Order") shouldBe true
      shouldThrow<CompilationException> { Compiler(sources).compile() }
   }

   it("reports the messages from loading when the sources have syntax errors") {
      val project = TaxiPackageProject("acme/fake", "0.1.0", additionalSources = mapOf("@taxi/openapi" to "*.yaml"))
      val transpiled = SourceTranspilerRunner(emptyList()).transpile(project)
      val sources = TaxiPackageSources(project, listOf(SourceCode("broken.taxi", "model {")), null, transpiled.messages)

      val (messages, _) = Compiler(sources).compileWithMessages()

      messages.map { it.detailMessage }.contains(transpiled.messages.single().detailMessage) shouldBe true
   }

   it("reports the messages from loading when validating or reading queries from sources with syntax errors") {
      val project = TaxiPackageProject("acme/fake", "0.1.0", additionalSources = mapOf("@taxi/openapi" to "*.yaml"))
      val transpiled = SourceTranspilerRunner(emptyList()).transpile(project)
      val sources = TaxiPackageSources(project, listOf(SourceCode("broken.taxi", "model {")), null, transpiled.messages)
      val loadingMessage = transpiled.messages.single().detailMessage

      Compiler(sources).validate().map { it.detailMessage } shouldContain loadingMessage
      Compiler(sources).queriesWithErrorMessages().first.map { it.detailMessage } shouldContain loadingMessage
   }
})
