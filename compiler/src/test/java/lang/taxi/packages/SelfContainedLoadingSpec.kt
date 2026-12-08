package lang.taxi.packages

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import lang.taxi.CompilationMessage
import lang.taxi.ErrorCodes
import lang.taxi.messages.Severity
import lang.taxi.types.SourceNames
import org.taxilang.packagemanager.DependencyFetcher
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * Loading a project self-contained, as it's published: it can only use its own files and the packages it depends on.
 * The rules are the loader's, so they're tested with [WordsTranspiler], and hold for every transpiler.
 */
class SelfContainedLoadingSpec : DescribeSpec({

   val home: String = System.getenv("HOME")

   /** A directory holding the project's directory, `project`, so files can be put beside it, outside the project */
   fun parent(): Path = Files.createTempDirectory("self-contained").toRealPath()

   fun write(root: Path, relativePath: String, content: String): Path {
      val path = root.resolve(relativePath)
      path.parent.createDirectories()
      path.writeText(content)
      return path
   }

   /**
    * A project in [parent] whose `src/some.words` holds `Name`, named under `@test/words` by [glob], and whose
    * taxi.conf ends with [moreConf].
    */
   fun project(parent: Path = parent(), glob: String = "src/*.words", moreConf: String = ""): Path {
      val root = parent.resolve("project")
      write(root, "taxi.conf", "name: acme/words\nversion: 0.1.0\nsourceRoot: src/\nadditionalSources: { \"${WordsTranspiler.KEY}\" = \"$glob\" }\n$moreConf")
      write(root, "src/some.words", "Name")
      write(root, "src/types.taxi", "type Age inherits Int")
      return root
   }

   val noDependencies = { _: TaxiPackageProject ->
      object : DependencyFetcher {
         override fun fetchDependencies(projectConfig: TaxiPackageProject) = emptyList<TaxiPackageProject>()
      }
   }

   /** Loaded as it's published. The lock file isn't checked, unless [checkLock]: it's written first */
   fun selfContained(root: Path, checkLock: Boolean = false): TaxiPackageSources {
      if (!checkLock) {
         // Written as a normal load gives it, so it isn't what's being tested
         TaxiSourcesLoader.loadPackage(root, TaxiPackageLoader.forDirectoryContainingTaxiFile(root).load(), stateFiles = StateFileUse.WRITE)
            .writeStateFiles()
      }
      return TaxiSourcesLoader.loadSelfContained(root, noDependencies)
   }

   /** Loaded as `taxi build` and the editor load it */
   fun normally(root: Path): TaxiPackageSources =
      TaxiSourcesLoader.loadPackageAndDependencies(root, TaxiPackageLoader.forDirectoryContainingTaxiFile(root).load(), noDependencies(TaxiPackageProject("a/b", "1.0.0")))

   fun TaxiPackageSources.errors(): List<CompilationMessage> = messages.filter { it.severity == Severity.ERROR }

   fun TaxiPackageSources.generated(): String = sources.single { it.sourceName.endsWith("Words.taxi") }.content

   fun sourceName(path: Path) = SourceNames.normalize(path.toUri())

   val selfContainedReason = "A published package must be self-contained: it can only use its own files and the packages it depends on."

   it("loads a project that only uses its own files, with no messages") {
      val sources = selfContained(project())

      sources.messages.shouldBeEmpty()
      sources.generated() shouldBe "type Name inherits String"
      sources.sources.map { it.content } shouldContain "type Age inherits Int"
   }

   describe("taxi.conf") {
      it("can't read the environment, and nothing else is loaded") {
         val root = project(moreConf = "output: \${HOME}")

         val error = selfContained(root).messages.single()

         error.detailMessage shouldBe "taxi.conf reads `HOME` from the environment. $selfContainedReason " +
            "Write the value into taxi.conf instead. Keep credentials in ~/.taxi/taxi.conf, which is never part of a package."
         error.severity shouldBe Severity.ERROR
         error.errorCode shouldBe ErrorCodes.NOT_SELF_CONTAINED.errorCode
         error.sourceName shouldBe sourceName(root.resolve("taxi.conf"))
         error.line shouldBe 5
         error.detailMessage shouldNotContain home
         selfContained(root).sources.shouldBeEmpty()
      }

      it("can't read an optional environment variable or a system property") {
         val root = project(moreConf = "output: \${?HOME}\nunused: \${?user.home}")

         selfContained(root).errors().map { it.detailMessage.substringBefore(" A published") } shouldContainExactly
            listOf("taxi.conf reads `HOME` from the environment.", "taxi.conf reads `user.home` from the environment.")
      }

      it("can read another key in the same file") {
         val root = project(moreConf = "folder: \"dist\"\noutput: \${folder}\"/taxi\"")

         selfContained(root).messages.shouldBeEmpty()
         TaxiPackageLoader.forDirectoryContainingTaxiFile(root).load(selfContained = true).output shouldBe "dist/taxi"
      }

      it("can't include another file, which isn't read") {
         val root = project(moreConf = "include \"more.conf\"")
         write(root, "more.conf", "output: \"from-include\"")

         val error = selfContained(root).messages.single()

         error.detailMessage shouldBe "taxi.conf includes \"more.conf\". $selfContainedReason Copy the settings it needs into taxi.conf."
         error.line shouldBe 5
         TaxiPackageLoader.forDirectoryContainingTaxiFile(root).load(selfContained = true).output shouldBe "dist/"
      }

      it("reads the environment and includes in a normal load") {
         val root = project(moreConf = "output: \${HOME}\ninclude \"more.conf\"")
         write(root, "more.conf", "sourceRoot: \"src/\"")

         val project = TaxiPackageLoader.forDirectoryContainingTaxiFile(root).load()

         project.output shouldBe home
         normally(root).errors().shouldBeEmpty()
      }

      it("can't be a link to a file outside the package") {
         val parent = parent()
         val root = parent.resolve("project").createDirectories()
         val outside = write(parent, "elsewhere/taxi.conf", "name: acme/words\nversion: 0.1.0")
         Files.createSymbolicLink(root.resolve("taxi.conf"), outside)

         selfContained(root, checkLock = true).messages.single().detailMessage shouldBe
            "taxi.conf is a link to $outside, which is outside the package. $selfContainedReason Put the file itself in the package."
      }
   }

   describe("settings files") {
      it("can't read the environment, and the transpiler isn't run") {
         val root = project()
         val settings = write(root, "src/words.conf", "\ninherits: \${HOME}")

         val sources = selfContained(root)

         val error = sources.messages.single()
         error.detailMessage shouldBe "src/words.conf reads `HOME` from the environment. $selfContainedReason " +
            "Write the value into src/words.conf instead. Keep credentials in ~/.taxi/taxi.conf, which is never part of a package."
         error.sourceName shouldBe sourceName(settings)
         error.line shouldBe 2
         sources.sources.none { it.sourceName.endsWith("Words.taxi") } shouldBe true
      }

      it("can read another key in the same file, and are given to the transpiler already read") {
         val root = project()
         write(root, "src/words.conf", "base: Int\ninherits: \${base}")

         val sources = selfContained(root)

         sources.messages.shouldBeEmpty()
         sources.generated() shouldBe "type Name inherits Int"
      }

      it("can't include another file") {
         val root = project()
         write(root, "src/words.conf", "include \"more.conf\"")
         write(root, "src/more.conf", "inherits: Int")

         selfContained(root).messages.single().detailMessage shouldBe
            "src/words.conf includes \"more.conf\". $selfContainedReason Copy the settings it needs into src/words.conf."
      }

      it("are given to the transpiler with what they read from the environment and include, in a normal load") {
         val root = project()
         write(root, "src/words.conf", "include \"more.conf\"\nfrom: \${HOME}")
         write(root, "src/more.conf", "inherits: Int")
         // The settings the transpiler is given have nothing left to look up
         val given = mutableListOf<String>()
         val recorder = object : SourceTranspiler by WordsTranspiler() {
            override fun transpile(project: TaxiPackageProject, files: List<lang.taxi.sources.SourceCode>): TranspileResult {
               given += files.filter { it.fileName == WordsTranspiler.SETTINGS_FILE }.map { it.content }
               return TranspileResult.EMPTY
            }
         }

         SourceTranspilerRunner(listOf(recorder)).transpile(TaxiPackageLoader.forDirectoryContainingTaxiFile(root).load())

         given.single() shouldContain "\"inherits\" : \"Int\""
         given.single() shouldContain "\"from\" : \"$home\""
         normally(root).generated() shouldBe "type Name inherits Int"
      }

      it("that can't be read is an error on the file, and the transpiler isn't run, in a normal load too") {
         val root = project()
         val settings = write(root, "src/words.conf", "inherits: {")

         val error = normally(root).errors().single()

         error.sourceName shouldBe sourceName(settings)
         error.detailMessage shouldContain "Can't read src/words.conf:"
         normally(root).sources.none { it.sourceName.endsWith("Words.taxi") } shouldBe true
      }
   }

   describe("files outside the package") {
      it("can't be named by a glob, whose directory's settings aren't read") {
         val parent = parent()
         val root = project(parent, glob = "../shared/*.words")
         write(parent, "shared/more.words", "Other")
         write(parent, "shared/words.conf", "inherits: Int")

         val error = selfContained(root).messages.single()

         error.detailMessage shouldBe "taxi.conf names @test/words files with \"../shared/*.words\", which reaches outside the package. " +
            "$selfContainedReason Move the files into the package, and name them with a path from the directory taxi.conf is in."
         error.sourceName shouldBe sourceName(root.resolve("taxi.conf"))
         error.line shouldBe 4
      }

      it("can't be named by an absolute glob") {
         val parent = parent()
         write(parent, "shared/more.words", "Other")
         val root = project(parent, glob = "${parent.resolve("shared")}/*.words")

         selfContained(root).errors().single().detailMessage shouldContain "which reaches outside the package"
      }

      it("can be named in a normal load") {
         val parent = parent()
         val root = project(parent, glob = "../shared/*.words")
         write(parent, "shared/words.conf", "inherits: Int")

         // The glob matches nothing, but the settings file in the directory it starts from is read
         normally(root).generated() shouldBe ""
         normally(root).errors().shouldBeEmpty()
      }

      it("can't be reached through a link, from a matched file, a settings file or a state file") {
         val parent = parent()
         val root = project(parent)
         val outsideWords = write(parent, "elsewhere/linked.words", "Linked")
         val outsideSettings = write(parent, "elsewhere/words.conf", "inherits: Int")
         Files.createSymbolicLink(root.resolve("src/linked.words"), outsideWords)
         Files.createSymbolicLink(root.resolve("src/words.conf"), outsideSettings)

         val errors = selfContained(root, checkLock = true).errors()

         errors.map { it.detailMessage.substringBefore(" A published") } shouldContainExactly listOf(
            "src/linked.words is a link to $outsideWords, which is outside the package.",
            "src/words.conf is a link to $outsideSettings, which is outside the package.",
         )
         errors.map { it.sourceName } shouldContainExactly listOf(sourceName(root.resolve("src/linked.words")), sourceName(root.resolve("src/words.conf")))

         // A state file, in a project that's otherwise fine
         val other = project(parent())
         val outsideLock = write(parent, "elsewhere/words.lock", "Name")
         // Looked for in the directory the glob starts from
         Files.createSymbolicLink(other.resolve("src").resolve(WordsTranspiler.LOCK_FILE), outsideLock)
         selfContained(other, checkLock = true).errors().single().detailMessage shouldContain
            "src/words.lock is a link to $outsideLock, which is outside the package."
      }

      it("are read through a link in a normal load") {
         val parent = parent()
         val root = project(parent)
         Files.createSymbolicLink(root.resolve("src/linked.words"), write(parent, "elsewhere/linked.words", "Linked"))
         Files.createSymbolicLink(root.resolve("src/words.conf"), write(parent, "elsewhere/words.conf", "inherits: Int"))

         normally(root).generated() shouldBe "type Linked inherits Int\ntype Name inherits Int"
      }

      it("can't be a .taxi file reached through a link, or the readme") {
         val parent = parent()
         val root = project(parent)
         val outsideTaxi = write(parent, "elsewhere/other.taxi", "type Other inherits String")
         Files.createSymbolicLink(root.resolve("src/other.taxi"), outsideTaxi)
         Files.createSymbolicLink(root.resolve("README.md"), write(parent, "elsewhere/README.md", "# Elsewhere"))

         val sources = selfContained(root)

         sources.errors().map { it.detailMessage.substringBefore(" A published") } shouldContainExactly listOf(
            "README.md is a link to ${parent.resolve("elsewhere/README.md")}, which is outside the package.",
            "src/other.taxi is a link to $outsideTaxi, which is outside the package.",
         )
         sources.sources.none { it.content.contains("Other") } shouldBe true
         sources.readme.shouldBeNull()
         normally(root).sources.any { it.content.contains("Other") } shouldBe true
      }

      it("can't be the source directory") {
         val parent = parent()
         val root = project(parent, moreConf = "sourceRoot: \"../elsewhere/\"")
         write(parent, "elsewhere/other.taxi", "type Other inherits String")

         val error = selfContained(root).errors().single()

         error.detailMessage shouldBe "taxi.conf's sourceRoot (\"../elsewhere/\") is ${parent.resolve("elsewhere")}, which is outside the package. " +
            "$selfContainedReason Move the files into the package, and change sourceRoot to match."
      }
   }

   describe("files Taxi doesn't load") {
      it("are left alone, whatever they read") {
         val root = project(moreConf = "additionalSources: { \"${WordsTranspiler.KEY}\" = \"src/*.words\", \"@orbital/config\" = \"*.conf\" }")
         write(root, "auth.conf", "include \"secrets.conf\"\ntoken: \${HOME}")
         write(root, "connections.conf", "password: \${?DB_PASSWORD}")

         selfContained(root).messages.shouldBeEmpty()
      }

      it("include the user's own taxi.conf, which can read the environment") {
         val root = project()
         val userConf = write(parent(), ".taxi/taxi.conf", "credentials: [ { repositoryName: hub, token: \${HOME} } ]")

         val project = TaxiPackageLoader.forDirectoryContainingTaxiFile(root).withConfigFileAt(userConf).load(selfContained = true)
         val sources = TaxiSourcesLoader.loadPackageAndDependencies(
            root, project, noDependencies(project), stateFiles = StateFileUse.READ, selfContained = true
         )

         project.credentials.single().token shouldBe home
         sources.messages.shouldBeEmpty()
      }
   }

   it("applies the rules to each dependency, in its own directory") {
      val dependencyRoot = project(moreConf = "output: \${HOME}")
      val dependency = TaxiPackageLoader.forDirectoryContainingTaxiFile(dependencyRoot).load()
      val root = project()
      TaxiSourcesLoader.loadPackage(root, TaxiPackageLoader.forDirectoryContainingTaxiFile(root).load(), stateFiles = StateFileUse.WRITE).writeStateFiles()
      val fetcher = object : DependencyFetcher {
         override fun fetchDependencies(projectConfig: TaxiPackageProject) = listOf(dependency)
      }

      val error = TaxiSourcesLoader.loadSelfContained(root) { fetcher }.errors().single()

      error.sourceName shouldBe sourceName(dependencyRoot.resolve("taxi.conf"))
      error.detailMessage shouldContain "taxi.conf reads `HOME` from the environment."
   }

   it("checks the files transpilers keep in the package") {
      val root = project()

      selfContained(root, checkLock = true).errors().single().detailMessage shouldContain "words.lock doesn't exist yet."
   }
})
