package lang.taxi.packages

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.paths.shouldExist
import io.kotest.matchers.paths.shouldNotExist
import io.kotest.matchers.shouldBe
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldMatch
import io.kotest.matchers.string.shouldStartWith
import lang.taxi.CompilationMessage
import lang.taxi.generators.MemberRef
import lang.taxi.messages.Severity
import lang.taxi.generators.SourceMap
import lang.taxi.sources.SourceCode
import lang.taxi.sources.SourceLocation
import lang.taxi.types.CompilationUnit
import lang.taxi.types.SourceNames
import net.lingala.zip4j.ZipFile
import org.taxilang.packagemanager.DependencyFetcher
import org.taxilang.packagemanager.TaxiPackageBundler
import org.taxilang.packagemanager.transports.TaxiFileSystemUtils
import org.taxilang.packagemanger.PackageManagerTest
import org.taxilang.packagemanger.buildPackageManager
import org.taxilang.packagemanger.loadProject
import java.nio.file.Files
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Duration
import java.time.Instant
import java.util.Properties
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.setLastModifiedTime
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

/** [WordsTranspiler], keeping its state file in the `onto` folder next to the project, counting the calls to it */
private class OutsideLock : SourceTranspiler by WordsTranspiler() {
   val calls = mutableListOf<List<SourceCode>>()

   override fun transpile(project: TaxiPackageProject, files: List<SourceCode>): TranspileResult {
      calls += files
      val lock = project.packageRootPath!!.resolveSibling("onto").resolve(WordsTranspiler.LOCK_FILE)
      return WordsTranspiler().transpile(project, files).copy(stateFiles = listOf(StateFile(lock, "Name")))
   }
}

/** What the cache logs while [block] runs, each as its level and message */
private fun logged(block: () -> Unit): List<String> {
   val logger = LoggerFactory.getLogger(TranspilerCache::class.java) as Logger
   val appender = ListAppender<ILoggingEvent>().apply { start() }
   logger.addAppender(appender)
   try {
      block()
   } finally {
      logger.detachAppender(appender)
   }
   return appender.list.map { "${it.level} ${it.formattedMessage}" }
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

      it("the project's dependencies change") {
         val root = project("Name")
         val taxiConf = root.resolve("taxi.conf")
         convertsAgain(root, { taxiConf.writeText(taxiConf.readText() + "\ndependencies: { \"acme/other\": \"1.0.0\" }") })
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

      it("the entry names a file that isn't one of the transpiler's state files, where it would look for them") {
         val root = project("Name")
         val elsewhere = Files.createTempDirectory("transpiler-cache-elsewhere")
         Files.createSymbolicLink(root.resolve("docs"), elsewhere)
         listOf("docs/anything", "other.lock", "docs/words.lock").forEach { path ->
            transpileInNewProcess(root)
            entry(root).writeText(entry(root).readText().replace("\"path\":\"words.lock\"", "\"path\":\"$path\""))

            val transpiler = CountingWords()
            val result = transpileInNewProcess(root, transpiler)

            transpiler.calls shouldHaveSize 1
            result.stateFiles.single().path shouldBe root.resolve(WordsTranspiler.LOCK_FILE)
         }
      }

      it("the entry names a state file that's outside the project through a link") {
         val root = project("Name", glob = "linked/*.words")
         val elsewhere = Files.createTempDirectory("transpiler-cache-elsewhere")
         // Found where the glob starts, so the transpiler is run
         write(elsewhere, WordsTranspiler.SETTINGS_FILE, "inherits: String")
         Files.createSymbolicLink(root.resolve("linked"), elsewhere)
         transpileInNewProcess(root)
         entry(root).writeText(entry(root).readText().replace("\"path\":\"words.lock\"", "\"path\":\"linked/words.lock\""))

         val transpiler = CountingWords()
         transpileInNewProcess(root, transpiler)

         transpiler.calls shouldHaveSize 1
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
      write(root, "taxi.conf", load(root).taxiConfFile!!.readText() + "\nversion: 0.2.0")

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

   it("converts each time, without failing, when the folder entries are kept in can't be written") {
      val root = project("Name")
      // A file where the folder would be. Unlike a folder's permissions, which root ignores, it stops anyone
      write(root, PROJECT_TAXI_FOLDER, "")
      val messages = logged {
         val first = transpileInNewProcess(root)
         val transpiler = CountingWords()
         val second = transpileInNewProcess(root, transpiler)

         second shouldBe first
         transpiler.calls shouldHaveSize 1
      }

      root.resolve(PROJECT_TAXI_FOLDER).readText() shouldBe ""
      messages.filter { it.startsWith("INFO What's converted from the files in $root won't be kept on disk") } shouldHaveSize 1
   }

   it("converts each time, and says so once, when a state file is outside the project") {
      val parent = Files.createTempDirectory("transpiler-cache").toRealPath()
      val root = project("Name", root = parent.resolve("project"))
      val messages = logged {
         transpileInNewProcess(root, OutsideLock())
         val transpiler = OutsideLock()
         transpileInNewProcess(root, transpiler)
         transpiler.calls shouldHaveSize 1
      }

      entries(root).shouldBeEmpty()
      messages.filter { it.startsWith("INFO What's converted from the files in $root won't be kept on disk") } shouldHaveSize 1
   }

   describe("doesn't follow a link to") {
      it("the .taxi folder") {
         val root = project("Name")
         val elsewhere = Files.createTempDirectory("transpiler-cache-elsewhere")
         Files.createSymbolicLink(root.resolve(PROJECT_TAXI_FOLDER), elsewhere)
         transpileInNewProcess(root)
         elsewhere.listDirectoryEntries().shouldBeEmpty()

         // An entry put there isn't read
         val other = project("Name")
         transpileInNewProcess(other)
         Files.move(TranspilerCache.folder(other), elsewhere.resolve("transpiled"))
         val transpiler = CountingWords()
         transpileInNewProcess(root, transpiler)
         transpiler.calls shouldHaveSize 1
      }

      it("the folder in it that entries are kept in") {
         val root = project("Name")
         val elsewhere = Files.createTempDirectory("transpiler-cache-elsewhere")
         root.resolve(PROJECT_TAXI_FOLDER).createDirectories()
         Files.createSymbolicLink(TranspilerCache.folder(root), elsewhere)
         transpileInNewProcess(root)
         elsewhere.listDirectoryEntries().shouldBeEmpty()

         val other = project("Name")
         transpileInNewProcess(other)
         Files.move(entry(other), elsewhere.resolve(entry(other).fileName))
         val transpiler = CountingWords()
         transpileInNewProcess(root, transpiler)
         transpiler.calls shouldHaveSize 1
      }
   }

   it("keeps generated Taxi, messages and state files exactly, whatever characters they hold") {
      val awkward = listOf("\"quoted\"", "back\\slash", "\${x}", "line\nbreak", "windows\r\nline", "a\ttab", "😀 outside the BMP", "")
      val root = project("Name")
      val transpiler = object : SourceTranspiler by WordsTranspiler() {
         override fun transpile(project: TaxiPackageProject, files: List<SourceCode>): TranspileResult {
            val file = files.first()
            return TranspileResult(
               awkward.map { SourceCode(project.generatedSourceName("Awkward${awkward.indexOf(it)}.taxi"), it) },
               awkward.map { CompilationMessage(1, 0, it, file.sourceName, Severity.WARNING, it) },
               stateFiles = listOf(StateFile(root.resolve(WordsTranspiler.LOCK_FILE), awkward.joinToString("|")))
            )
         }
      }
      val converted = SourceTranspilerRunner(listOf(transpiler), "1.0.0").transpile(load(root))

      val stored = SourceTranspilerRunner(listOf(transpiler), "1.0.0").transpile(load(root))

      stored shouldBe converted
      stored.sources.map { it.content } shouldContainExactly awkward
      stored.messages.map { it.detailMessage } shouldContainExactly awkward
      stored.stateFiles.single().content shouldBe awkward.joinToString("|")
      // Read from disk, not from memory
      entry(root).readText() shouldContain "outside the BMP"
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

   it("removes what an earlier write of the entry left behind, when it's old") {
      val root = project("Name")
      transpileInNewProcess(root)
      val folder = TranspilerCache.folder(root)
      val name = entry(root).fileName
      fun tempFile(of: String, age: Duration): Path =
         write(folder, ".$of.${java.util.UUID.randomUUID()}.tmp", "{").also { it.setLastModifiedTime(FileTime.from(Instant.now() - age)) }
      val leftBehind = tempFile("$name", Duration.ofDays(1))
      val beingWritten = tempFile("$name", Duration.ZERO)
      val anotherEntry = tempFile("lang.taxi.Other.json", Duration.ofDays(1))
      write(root, "some.words", "Age")

      transpileInNewProcess(root)

      leftBehind.exists() shouldBe false
      beingWritten.exists() shouldBe true
      anotherEntry.exists() shouldBe true
   }

   describe("the version of Taxi") {
      it("is the version this Taxi was built as") {
         TranspilerCache.TAXI_VERSION!! shouldMatch Regex("""\d+\.\d+\.\d+.*""")
      }

      it("isn't known, so nothing is kept on disk, when the build didn't fill it in or it's missing") {
         TranspilerCache.versionIn(Properties().apply { setProperty("version", "@project.version@") }).shouldBeNull()
         TranspilerCache.versionIn(Properties()).shouldBeNull()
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

   it("doesn't use an entry shipped in a dependency's package, and keeps its own there") {
      val remote = Files.createTempDirectory("transpiler-cache-remote")
      val localRepository = Files.createTempDirectory("transpiler-cache-repository")
      val identifier = PackageIdentifier.fromId("acme/words/0.1.0")
      val dependencyHome = TaxiFileSystemUtils.projectPath(remote, identifier)
      project("Name", root = dependencyHome)
      TaxiPackageBundler.createBundle(dependencyHome, identifier).copyTo(dependencyHome)
      val (_, appTaxiConf) = PackageManagerTest.createTaxiProject(
         Files.createTempDirectory("transpiler-cache"), "acme/app/0.1.0", dependencies = listOf("acme/words/0.1.0"), createBundle = false
      )
      fun fetchDependency(): TaxiPackageProject =
         buildPackageManager(remote.toFile(), localRepository.toFile()).fetchDependencies(loadProject(appTaxiConf)).single()

      // An entry for exactly where the dependency is unpacked, giving other Taxi, as a package could ship
      val unpacked = fetchDependency()
      SourceTranspilerRunner(listOf(CountingWords()), "1.0.0").transpile(unpacked, dependency = true)
      val bundle = unpacked.packageRootPath!!
      val shipped = Files.createTempDirectory("transpiler-cache-shipped").resolve(PROJECT_TAXI_FOLDER)
      Files.move(bundle.resolve(PROJECT_TAXI_FOLDER), shipped)
      val shippedEntry = shipped.resolve("transpiled").listDirectoryEntries().single()
      shippedEntry.writeText(shippedEntry.readText().replace("type Name inherits String", "type Changed inherits String"))
      ZipFile(dependencyHome.listDirectoryEntries("*.taxi.zip").single().toFile()).addFolder(shipped.toFile())
      // So it's fetched and unpacked again
      bundle.parent.toFile().deleteRecursively()

      val transpiler = CountingWords()
      val result = SourceTranspilerRunner(listOf(transpiler), "1.0.0").transpile(fetchDependency(), dependency = true)

      transpiler.calls shouldHaveSize 1
      result.sources.single().content shouldBe "type Name inherits String"
      entry(bundle).fileName shouldBe shippedEntry.fileName
   }
})
