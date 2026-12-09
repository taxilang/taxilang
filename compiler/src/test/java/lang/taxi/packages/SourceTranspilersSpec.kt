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
import lang.taxi.ErrorCodes
import lang.taxi.generators.SourceMap
import lang.taxi.messages.Severity
import lang.taxi.sources.SourceCode
import lang.taxi.types.SourceNames
import org.taxilang.packagemanager.DependencyFetcher
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * A transpiler for `.fake` files, which records the files it was given, and turns each into a model named after it.
 * Given [stateFile], it keeps a file of that name in the project root, listing the models.
 */
private class FakeTranspiler(
   override val sourcesTypes: Set<SourcesType> = setOf("@taxi/fake", "@orbital/fake"),
   private val failure: Exception? = null,
   private val stateFile: String? = null
) : SourceTranspiler {
   val calls = mutableListOf<List<SourceCode>>()

   override val settingsFileNames = setOf("fake.conf")
   override val settingsFileSuffix = ".fake.conf"

   override fun transpile(project: TaxiPackageProject, files: List<SourceCode>): TranspileResult {
      calls.add(files)
      if (failure != null) throw failure
      val fakeFiles = files.filter { it.sourceName.endsWith(".fake") }
      val models = fakeFiles.map { "model ${it.content.trim()} {}" }
      val statePath = stateFile?.let { project.packageRootPath?.resolve(it) }
      return TranspileResult(
         listOf(SourceCode(project.generatedSourceName("Fake.taxi"), models.joinToString("\n"))),
         sourceMap = SourceMap(fakeFiles.associate { it.content.trim() to listOf(it.fileName) }, emptyMap()),
         stateFiles = listOfNotNull(statePath?.let { StateFile(it, models.joinToString("\n")) })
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
      it("passes the files the glob matches, with the settings files for the entry and beside each file") {
         val root = project(
            """ "@taxi/fake" = "fake/**/*.fake" """,
            "fake.conf" to "where: above the directory the glob starts from",
            "fake/fake.conf" to "where: in the directory the glob starts from",
            "fake/orders/Order.fake" to "Order",
            "fake/orders/Order.fake.conf" to "where: beside Order",
            "fake/orders/fake.conf" to "where: below the directory the glob starts from",
            "fake/orders/Other.fake.conf" to "where: beside nothing",
            "fake/Customer.fake" to "Customer",
            "fake/unrelated.conf" to "not a settings file",
            "fake/orders/other.txt" to "not matched"
         )
         val transpiler = FakeTranspiler()

         SourceTranspilerRunner(listOf(transpiler)).transpile(load(root))

         transpiler.calls.single().map { it.sourceName } shouldBe listOf(
            sourceName(root.resolve("fake/Customer.fake")),
            sourceName(root.resolve("fake/orders/Order.fake")),
            sourceName(root.resolve("fake/fake.conf")),
            sourceName(root.resolve("fake/orders/Order.fake.conf"))
         )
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
         val root = project(""" "@taxi/fake" = "fake/*.fake" """, "other/fake.conf" to "where: not found")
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
         val root = project(""" "@taxi/fake" = "fake/*.fake" """, "fake/fake.conf" to "where: in the directory the glob starts from")
         val transpiler = FakeTranspiler()

         val result = SourceTranspilerRunner(listOf(transpiler)).transpile(load(root))

         transpiler.calls.single().map { it.sourceName } shouldBe listOf(sourceName(root.resolve("fake/fake.conf")))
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

   it("refuses two transpilers that read the same key") {
      val error = shouldThrow<IllegalStateException> {
         SourceTranspilerRunner(listOf(FakeTranspiler(), FakeTranspiler(sourcesTypes = setOf("@taxi/other", "@orbital/fake"))))
      }
      error.message shouldBe "More than one transpiler reads @orbital/fake from additionalSources: " +
         "lang.taxi.packages.FakeTranspiler and lang.taxi.packages.FakeTranspiler. Only one of them can be on the classpath."
   }

   describe("keys no transpiler reads") {
      it("leaves them alone, whatever their prefix") {
         val root = project(
            """ "@orbital/config" = "config/*.conf", "@taxi/originalSources" = "src/*", "@taxi/openapi" = "*.yaml", "@taxi/unheardOf" = "*.x" """,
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

      it("isn't used or kept by a self-contained load") {
         val root = project(""" "@taxi/fake" = "*.fake" """, "Order.fake" to "Order")
         val transpiler = FakeTranspiler()
         val runner = SourceTranspilerRunner(listOf(transpiler))

         runner.transpile(load(root))
         runner.transpile(load(root), selfContained = true)
         runner.transpile(load(root), selfContained = true)
         transpiler.calls shouldHaveSize 3
         // The normal load's result is still kept
         runner.transpile(load(root))
         transpiler.calls shouldHaveSize 3
      }

      it("converts again when a settings file's content changes") {
         val root = project(""" "@taxi/fake" = "*.fake" """, "Order.fake" to "Order", "fake.conf" to "version: one")
         val transpiler = FakeTranspiler()
         val runner = SourceTranspilerRunner(listOf(transpiler))

         runner.transpile(load(root))
         root.resolve("fake.conf").writeText("version: two")
         runner.transpile(load(root))

         transpiler.calls shouldHaveSize 2
      }
   }

   it("keeps the source map each transpiler gives") {
      val root = project(""" "@taxi/fake" = "one/*.fake", "@taxi/other" = "two/*.fake" """, "one/a.fake" to "A", "two/b.fake" to "B")
      val transpilers = listOf(FakeTranspiler(), FakeTranspiler(setOf("@taxi/other")))

      val result = SourceTranspilerRunner(transpilers).transpile(load(root))

      result.sourceMap.getSourceFileNameForType("A") shouldBe listOf("a.fake")
      result.sourceMap.getSourceFileNameForType("B") shouldBe listOf("b.fake")
   }

   it("keeps the state files each transpiler gives") {
      val root = project(""" "@taxi/fake" = "one/*.fake", "@taxi/other" = "two/*.fake" """, "one/a.fake" to "A", "two/b.fake" to "B")
      val transpilers = listOf(FakeTranspiler(stateFile = "one.lock"), FakeTranspiler(setOf("@taxi/other"), stateFile = "two.lock"))

      val result = SourceTranspilerRunner(transpilers).transpile(load(root))

      result.stateFiles shouldBe listOf(StateFile(root.resolve("one.lock"), "model A {}"), StateFile(root.resolve("two.lock"), "model B {}"))
   }

   it("reports the messages from loading when the sources are compiled") {
      val root = project(""" "@taxi/fake" = "*.fake" """, "orders.taxi" to "model Order {}", "Order.fake" to "Order")
      val project = load(root)
      val transpiled = SourceTranspilerRunner(listOf(FakeTranspiler(failure = IllegalStateException("Broken")))).transpile(project)
      val sources = TaxiPackageSources(project, TaxiSourcesLoader(root).load(), null, transpiled.messages)

      val (messages, document) = Compiler(sources).compileWithMessages()

      messages.map { it.detailMessage } shouldBe transpiled.messages.map { it.detailMessage }
      document.containsType("Order") shouldBe true
      shouldThrow<CompilationException> { Compiler(sources).compile() }
   }

   it("leaves out the compiler's warnings that loading already reported, only for the source and code given") {
      val project = TaxiPackageProject("acme/fake", "0.1.0")
      fun warnings(reportedWarnings: Map<String, Set<String>>): List<String?> {
         val generated = SourceCode("generated.taxi", "relationship isIssuedBy -> Issuer[]")
         val mine = SourceCode("mine.taxi", "type IssuerId inherits String\nconcept Issuer { IssuerId }\nrelationship isOwnedBy -> Issuer[]")
         val sources = TaxiPackageSources(
            project, listOf(generated, mine), null,
            reportedWarnings = reportedWarnings
         )
         return Compiler(sources).compileWithMessages().first.filter { it.severity == Severity.WARNING }.map { it.sourceName }
      }

      warnings(emptyMap()) shouldBe listOf("generated.taxi", "mine.taxi")
      warnings(mapOf("generated.taxi" to setOf(ErrorCodes.RELATIONSHIP_WITHOUT_PARTICIPANTS.errorCode))) shouldBe listOf("mine.taxi")
      warnings(mapOf("generated.taxi" to setOf("SOME_OTHER_CODE"))) shouldBe listOf("generated.taxi", "mine.taxi")
   }

   it("leaves out the warnings a dependency's transpiler already reported, once its sources are merged with the project's") {
      fun wordsProject(name: String, vararg lines: String): Path {
         val root = Files.createTempDirectory("reported-warnings")
         writeFile(root, "taxi.conf", "name: acme/$name\nversion: 0.1.0\nadditionalSources: { \"${WordsTranspiler.KEY}\" = \"*.words\" }")
         writeFile(root, "some.words", lines.joinToString("\n"))
         return root
      }
      // A relationship no concept takes part in, which the compiler warns about
      val dependencyRoot = wordsProject("issuers", "IssuerId", "taxi:concept Issuer { IssuerId }", "taxi:relationship isIssuedBy -> Issuer[]")
      val dependency = load(dependencyRoot)
      val root = wordsProject("app", "Name")
      val dependencies = object : DependencyFetcher {
         override fun fetchDependencies(projectConfig: TaxiPackageProject) = listOf(dependency)
      }

      val sources = TaxiSourcesLoader.loadPackageAndDependencies(root, load(root), dependencies)

      fun relationshipWarnings(sources: TaxiPackageSources) = Compiler(sources).compileWithMessages().first
         .filter { it.errorCode == ErrorCodes.RELATIONSHIP_WITHOUT_PARTICIPANTS.errorCode }
      relationshipWarnings(sources).shouldBeEmpty()
      // Without them, the compiler does warn
      relationshipWarnings(sources.copy(reportedWarnings = emptyMap())) shouldHaveSize 1
   }

   it("reports the messages from loading when the sources have syntax errors") {
      val project = TaxiPackageProject("acme/fake", "0.1.0", additionalSources = mapOf("@taxi/fake" to "*.fake"))
      val transpiled = SourceTranspilerRunner(listOf(FakeTranspiler(failure = IllegalStateException("Broken"))))
         .transpile(project, mapOf("@taxi/fake" to listOf(SourceCode("Order.fake", "Order"))))
      val sources = TaxiPackageSources(project, listOf(SourceCode("broken.taxi", "model {")), null, transpiled.messages)

      val (messages, _) = Compiler(sources).compileWithMessages()

      messages.map { it.detailMessage }.contains(transpiled.messages.single().detailMessage) shouldBe true
   }

   it("reports the messages from loading when validating or reading queries from sources with syntax errors") {
      val project = TaxiPackageProject("acme/fake", "0.1.0", additionalSources = mapOf("@taxi/fake" to "*.fake"))
      val transpiled = SourceTranspilerRunner(listOf(FakeTranspiler(failure = IllegalStateException("Broken"))))
         .transpile(project, mapOf("@taxi/fake" to listOf(SourceCode("Order.fake", "Order"))))
      val sources = TaxiPackageSources(project, listOf(SourceCode("broken.taxi", "model {")), null, transpiled.messages)
      val loadingMessage = transpiled.messages.single().detailMessage

      Compiler(sources).validate().map { it.detailMessage } shouldContain loadingMessage
      Compiler(sources).queriesWithErrorMessages().first.map { it.detailMessage } shouldContain loadingMessage
   }
})
