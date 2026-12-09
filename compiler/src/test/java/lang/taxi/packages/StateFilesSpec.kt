package lang.taxi.packages

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.paths.shouldNotExist
import io.kotest.matchers.shouldBe
import lang.taxi.messages.Severity
import lang.taxi.sources.SourceCode
import lang.taxi.types.SourceNames
import org.taxilang.packagemanager.DependencyFetcher
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * What loading a project does with the files its transpilers keep in it, as [StateFileUse] says.
 */
class StateFilesSpec : DescribeSpec({

   /** A project whose `.words` file holds [words], one per line */
   fun project(vararg words: String): Path {
      val root = Files.createTempDirectory("state-files")
      root.resolve("taxi.conf").writeText("name: acme/words\nversion: 0.1.0\nadditionalSources: { \"${WordsTranspiler.KEY}\" = \"*.words\" }")
      root.resolve("some.words").writeText(words.joinToString("\n"))
      return root
   }

   fun load(root: Path, use: StateFileUse): TaxiPackageSources =
      TaxiSourcesLoader.loadPackage(root, TaxiPackageLoader.forDirectoryContainingTaxiFile(root).load(), stateFiles = use)

   fun lockFile(root: Path): Path = root.resolve(WordsTranspiler.LOCK_FILE)

   describe("reading") {
      it("gives the state files' content, and never writes them") {
         val root = project("Name")

         val sources = load(root, StateFileUse.READ)

         sources.stateFiles shouldBe listOf(StateFile(lockFile(root), "Name"))
         sources.messages.shouldBeEmpty()
         sources.writeStateFiles().shouldBeEmpty()
         lockFile(root).shouldNotExist()
      }

      it("gives a state file as it is, even when its name ends as a settings file's does") {
         val root = project("Name")
         root.resolve("words.state.conf").writeText("a = 1")
         val given = mutableListOf<SourceCode>()
         val transpiler = object : SourceTranspiler by WordsTranspiler() {
            override val settingsFileSuffix: String = ".conf"
            override val stateFileNames: Set<String> = setOf("words.state.conf")
            override fun transpile(project: TaxiPackageProject, files: List<SourceCode>): TranspileResult {
               given += files
               return TranspileResult.EMPTY
            }
         }

         SourceTranspilerRunner(listOf(transpiler)).transpile(TaxiPackageLoader.forDirectoryContainingTaxiFile(root).load())

         given.single { it.fileName == "words.state.conf" }.content shouldBe "a = 1"
      }
   }

   describe("writing") {
      it("writes a file only when its content changed") {
         val root = project("Name", "Age")

         load(root, StateFileUse.WRITE).writeStateFiles() shouldBe listOf(lockFile(root))
         lockFile(root).readText() shouldBe "Age\nName"

         load(root, StateFileUse.WRITE).writeStateFiles().shouldBeEmpty()
      }

      it("writes in one step, leaving no temporary file") {
         val root = project("Name")
         lockFile(root).writeText("Old")

         load(root, StateFileUse.WRITE).writeStateFiles()

         lockFile(root).readText() shouldBe "Name"
         root.listDirectoryEntries().map { it.fileName.toString() }.sorted() shouldContainExactly listOf(".taxi", "some.words", "taxi.conf", "words.lock")
      }
   }

   describe("checking") {
      it("is an error on a state file that doesn't exist, saying to run taxi build") {
         val root = project("Name")

         val error = load(root, StateFileUse.CHECK).messages.single()

         error.severity shouldBe Severity.ERROR
         error.sourceName shouldBe SourceNames.normalize(lockFile(root).toUri())
         error.detailMessage shouldBe "words.lock doesn't exist yet. It's kept in the project so its files convert the same way " +
            "every time, and it's published with them. Run taxi build to write it, then commit it, and tag that commit."
         lockFile(root).shouldNotExist()
      }

      it("is an error on a state file whose content isn't what the conversion gives, and leaves it as it is") {
         val root = project("Name")
         lockFile(root).writeText("Old")

         val error = load(root, StateFileUse.CHECK).messages.single()

         error.detailMessage.startsWith("words.lock doesn't hold what converting the project's files gives now.") shouldBe true
         lockFile(root).readText() shouldBe "Old"
      }

      it("passes a state file that's up to date") {
         val root = project("Name")
         lockFile(root).writeText("Name")

         load(root, StateFileUse.CHECK).messages.shouldBeEmpty()
      }

      it("passes a state file that differs only in its line endings, and doesn't write it again") {
         val root = project("Alpha", "Beta")
         lockFile(root).writeText("Alpha\r\nBeta")

         load(root, StateFileUse.CHECK).messages.shouldBeEmpty()
         load(root, StateFileUse.WRITE).writeStateFiles().shouldBeEmpty()
         lockFile(root).readText() shouldBe "Alpha\r\nBeta"
      }

      it("doesn't check a dependency's state files") {
         val dependencyRoot = project("Age")
         val dependency = TaxiPackageLoader.forDirectoryContainingTaxiFile(dependencyRoot).load()
         val root = project("Name")
         lockFile(root).writeText("Name")
         val dependencies = object : DependencyFetcher {
            override fun fetchDependencies(projectConfig: TaxiPackageProject) = listOf(dependency)
         }

         val sources = TaxiSourcesLoader.loadPackageAndDependencies(
            root, TaxiPackageLoader.forDirectoryContainingTaxiFile(root).load(), dependencies, stateFiles = StateFileUse.CHECK
         )

         // The dependency's lock file doesn't exist, and that's not an error
         sources.messages.shouldBeEmpty()
         sources.stateFiles shouldBe listOf(StateFile(lockFile(root), "Name"))
         lockFile(dependencyRoot).shouldNotExist()
      }

      it("doesn't check the state files when converting the files fails") {
         val root = project("Name", "fail")

         load(root, StateFileUse.CHECK).messages.map { it.detailMessage } shouldBe listOf("Asked to fail")
      }
   }
})
