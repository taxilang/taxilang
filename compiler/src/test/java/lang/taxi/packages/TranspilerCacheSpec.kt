package lang.taxi.packages

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.paths.shouldExist
import io.kotest.matchers.paths.shouldNotExist
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import lang.taxi.generators.MemberRef
import lang.taxi.generators.SourceMap
import lang.taxi.sources.SourceCode
import lang.taxi.sources.SourceLocation
import lang.taxi.types.CompilationUnit
import lang.taxi.types.SourceNames
import org.taxilang.packagemanager.DependencyFetcher
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * [WordsTranspiler], counting the calls to it, and giving a source map with every kind of member, so all of a
 * result is kept.
 */
private class CountingWords : SourceTranspiler by WordsTranspiler() {
   val calls = mutableListOf<List<SourceCode>>()

   override fun transpile(project: TaxiPackageProject, files: List<SourceCode>): TranspileResult {
      calls += files
      val result = WordsTranspiler().transpile(project, files)
      val file = files.first()
      val unit = CompilationUnit(file, SourceLocation(2, 3))
      return result.copy(
         sourceMap = SourceMap(
            mapOf("acme.Name" to listOf(project.nameInProject(file))),
            mapOf("acme.NameService" to listOf(project.nameInProject(file))),
            listOf(
               MemberRef.TypeRef("acme.Name"),
               MemberRef.FieldRef("acme.Person", "name"),
               MemberRef.ServiceRef("acme.NameService"),
               MemberRef.OperationRef("acme.NameService", "find"),
               MemberRef.OperationParameterRef("acme.NameService", "find", "id"),
               MemberRef.OperationReturnRef("acme.NameService", "find"),
            ).associateWith { unit }
         )
      )
   }
}

class TranspilerCacheSpec : DescribeSpec({

   fun write(root: Path, relativePath: String, content: String): Path {
      val path = root.resolve(relativePath)
      path.parent.createDirectories()
      path.writeText(content)
      return path
   }

   /** A project whose `some.words` holds [words], named under `@test/words` by [glob] */
   fun project(vararg words: String, glob: String = "*.words", root: Path = Files.createTempDirectory("transpiler-cache").toRealPath()): Path {
      write(root, "taxi.conf", "name: acme/words\nversion: 0.1.0\nadditionalSources: { \"${WordsTranspiler.KEY}\" = \"$glob\" }")
      write(root, "some.words", words.joinToString("\n"))
      return root
   }

   fun load(root: Path): TaxiPackageProject = TaxiPackageLoader.forDirectoryContainingTaxiFile(root).load()

   /** Loads the project as a new process would, with nothing in memory */
   fun transpileInNewProcess(root: Path, transpiler: SourceTranspiler = CountingWords(), taxiVersion: String = "1.0.0"): TranspileResult =
      SourceTranspilerRunner(listOf(transpiler), taxiVersion).transpile(load(root))

   fun entries(root: Path): List<Path> = TranspilerCache.folder(root).let { if (Files.exists(it)) it.listDirectoryEntries() else emptyList() }

   fun entry(root: Path): Path = entries(root).single()

   it("isn't converted again by a new process, which gets the same result") {
      val root = project("Name", "fail", "taxi:type Other inherits String")
      write(root, WordsTranspiler.LOCK_FILE, "Old")
      val first = CountingWords()
      val converted = transpileInNewProcess(root, first)

      val second = CountingWords()
      val stored = transpileInNewProcess(root, second)

      first.calls shouldHaveSize 1
      second.calls.shouldBeEmpty()
      stored shouldBe converted
      stored.messages.single().detailMessage shouldBe "Asked to fail"
      stored.sourceMap.locations.keys shouldHaveSize 6
      stored.stateFiles shouldBe listOf(StateFile(root.resolve(WordsTranspiler.LOCK_FILE), "Name"))
      stored.reportedWarnings.values.single().shouldHaveSize(1)
   }

   it("keeps one entry per transpiler per project, replaced by each new one") {
      val root = project("Name")
      transpileInNewProcess(root)
      write(root, "some.words", "Age")
      transpileInNewProcess(root)

      entries(root).map { it.fileName.toString() } shouldContainExactly listOf("lang.taxi.packages.CountingWords.json")
   }

   it("is used when a file is saved without changing it") {
      val root = project("Name")
      transpileInNewProcess(root)
      write(root, "some.words", "Name")

      val transpiler = CountingWords()
      transpileInNewProcess(root, transpiler)

      transpiler.calls.shouldBeEmpty()
   }

   describe("converts again when") {
      fun convertsAgain(root: Path, change: () -> Unit, taxiVersion: String = "1.0.0") {
         transpileInNewProcess(root)
         change()
         val transpiler = CountingWords()
         transpileInNewProcess(root, transpiler, taxiVersion)
         transpiler.calls shouldHaveSize 1
      }

      it("a file's content changes") {
         val root = project("Name")
         convertsAgain(root, { write(root, "some.words", "Age") })
      }

      it("a settings file changes") {
         val root = project("Name")
         write(root, WordsTranspiler.SETTINGS_FILE, "inherits: String")
         convertsAgain(root, { write(root, WordsTranspiler.SETTINGS_FILE, "inherits: Int") })
      }

      it("a state file changes") {
         val root = project("Name")
         write(root, WordsTranspiler.LOCK_FILE, "Name")
         convertsAgain(root, { write(root, WordsTranspiler.LOCK_FILE, "Age") })
      }

      it("a file is added") {
         val root = project("Name")
         convertsAgain(root, { write(root, "more.words", "Age") })
      }

      it("the entry's glob changes, even when it finds the same files") {
         val root = project("Name")
         convertsAgain(root, { project("Name", glob = "some.words", root = root) })
      }

      it("the version of Taxi changes") {
         val root = project("Name")
         convertsAgain(root, {}, taxiVersion = "2.0.0")
      }

      it("the entry can't be read") {
         val root = project("Name")
         convertsAgain(root, { entry(root).writeText("{ not json") })
      }

      it("the entry is cut short") {
         val root = project("Name")
         convertsAgain(root, { entry(root).writeText(entry(root).readText().take(40)) })
      }

      it("the entry names a state file outside the project, and doesn't use that path") {
         val root = project("Name")
         transpileInNewProcess(root)
         entry(root).writeText(entry(root).readText().replace("\"path\":\"words.lock\"", "\"path\":\"../elsewhere.lock\""))

         val transpiler = CountingWords()
         val result = transpileInNewProcess(root, transpiler)

         transpiler.calls shouldHaveSize 1
         result.stateFiles.single().path shouldBe root.resolve(WordsTranspiler.LOCK_FILE)
      }
   }

   it("doesn't convert again when something else in taxi.conf changes") {
      val root = project("Name")
      transpileInNewProcess(root)
      write(root, "taxi.conf", load(root).taxiConfFile!!.readText() + "\ndependencies: { \"acme/other\": \"1.0.0\" }")

      val transpiler = CountingWords()
      transpileInNewProcess(root, transpiler)

      transpiler.calls.shouldBeEmpty()
   }

   it("uses what's stored, without checking it against the transpiler") {
      val root = project("Name")
      transpileInNewProcess(root)
      entry(root).writeText(entry(root).readText().replace("type Name inherits String", "type Changed inherits String"))

      transpileInNewProcess(root).sources.single().content shouldBe "type Changed inherits String"
   }

   it("is converted again when moved, naming the files where they are now") {
      val parent = Files.createTempDirectory("transpiler-cache").toRealPath()
      val before = project("Name", root = parent.resolve("before"))
      write(before, WordsTranspiler.LOCK_FILE, "Name")
      transpileInNewProcess(before)
      val after = Files.move(before, parent.resolve("after"))

      val transpiler = CountingWords()
      val result = transpileInNewProcess(after, transpiler)

      transpiler.calls shouldHaveSize 1
      result.sources.single().sourceName shouldStartWith SourceNames.normalize(after.toUri())
      result.stateFiles.single().path shouldBe after.resolve(WordsTranspiler.LOCK_FILE)
   }

   it("never gives a transpiler the files in the project's .taxi folder") {
      val root = project("Name", glob = "**/*")
      transpileInNewProcess(root)
      entries(root).shouldHaveSize(1)

      val transpiler = CountingWords()
      // Something else changed, so the files are converted again
      write(root, "some.words", "Age")
      transpileInNewProcess(root, transpiler)

      transpiler.calls.single().map { it.fileName }.sorted() shouldContainExactly listOf("some.words", "taxi.conf")
   }

   it("converts each time, without failing, when the project's folder can't be written") {
      val root = project("Name")
      root.toFile().setWritable(false)
      try {
         val first = transpileInNewProcess(root)
         val transpiler = CountingWords()
         val second = transpileInNewProcess(root, transpiler)

         second shouldBe first
         transpiler.calls shouldHaveSize 1
         root.resolve(PROJECT_TAXI_FOLDER).shouldNotExist()
      } finally {
         root.toFile().setWritable(true)
      }
   }

   it("keeps results in memory when the project is held as content") {
      val project = TaxiPackageProject("acme/words", "0.1.0", additionalSources = mapOf(WordsTranspiler.KEY to "*.words"))
      val transpiler = CountingWords()
      val runner = SourceTranspilerRunner(listOf(transpiler), "1.0.0")
      val files = mapOf(WordsTranspiler.KEY to listOf(SourceCode("some.words", "Name")))

      runner.transpile(project, files)
      runner.transpile(project, files)

      transpiler.calls shouldHaveSize 1
   }

   describe("a self-contained load") {
      it("neither uses nor keeps an entry") {
         val root = project("Name")
         transpileInNewProcess(root)
         entry(root).writeText(entry(root).readText().replace("type Name inherits String", "type Changed inherits String"))
         val stored = entry(root).readText()

         val transpiler = CountingWords()
         val result = SourceTranspilerRunner(listOf(transpiler), "1.0.0").transpile(load(root), selfContained = true)

         transpiler.calls shouldHaveSize 1
         result.sources.single().content shouldBe "type Name inherits String"
         entry(root).readText() shouldBe stored
      }

      it("doesn't write the .taxi folder") {
         val root = project("Name")
         write(root, WordsTranspiler.LOCK_FILE, "Name")
         val noDependencies = { _: TaxiPackageProject ->
            object : DependencyFetcher {
               override fun fetchDependencies(projectConfig: TaxiPackageProject) = emptyList<TaxiPackageProject>()
            }
         }

         TaxiSourcesLoader.loadSelfContained(root, noDependencies).messages.shouldBeEmpty()

         root.resolve(PROJECT_TAXI_FOLDER).shouldNotExist()
      }
   }

   it("keeps a dependency's entry in the dependency's folder") {
      val dependency = project("Name")
      val root = Files.createTempDirectory("transpiler-cache").toRealPath()
      write(root, "taxi.conf", "name: acme/app\nversion: 0.1.0")
      val fetcher = object : DependencyFetcher {
         override fun fetchDependencies(projectConfig: TaxiPackageProject) = listOf(load(dependency))
      }

      TaxiSourcesLoader.loadPackageAndDependencies(root, load(root), fetcher)

      TranspilerCache.folder(dependency).resolve("lang.taxi.packages.WordsTranspiler.json").shouldExist()
      root.resolve(PROJECT_TAXI_FOLDER).shouldNotExist()
   }
})
