package lang.taxi.packages

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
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

   /** What [block] returns, run on another thread, or an error when it takes longer than [millis] */
   fun <T> finishesWithin(millis: Long, block: () -> T): T {
      var result: Result<T>? = null
      Thread { result = runCatching(block) }.apply { isDaemon = true; start() }.join(millis)
      return result?.getOrThrow() ?: error("Didn't finish within $millis ms")
   }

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

         val error = selfContained(root, checkLock = true).messages.single()

         error.detailMessage shouldBe "taxi.conf reads `HOME` from the environment. $selfContainedReason " +
            "Write the value into taxi.conf instead. Keep credentials in ~/.taxi/taxi.conf, which is never part of a package."
         error.severity shouldBe Severity.ERROR
         error.errorCode shouldBe ErrorCodes.NOT_SELF_CONTAINED.errorCode
         error.sourceName shouldBe sourceName(root.resolve("taxi.conf"))
         error.line shouldBe 5
         error.detailMessage shouldNotContain home
         selfContained(root, checkLock = true).sources.shouldBeEmpty()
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
         // The HOCON library doesn't say where an include is, so the error is on the file
         error.line shouldBe 1
         TaxiPackageLoader.forDirectoryContainingTaxiFile(root).load(selfContained = true).output shouldBe "dist/"
      }

      it("can't include a file, a URL or a resource, whether required or not, and none is read") {
         val parent = parent()
         val outside = write(parent, "elsewhere/more.conf", "output: \"from-include\"")
         val includes = listOf(
            "include file(\"$outside\")" to "file(\"$outside\")",
            "include url(\"${outside.toUri()}\")" to "url(\"${outside.toUri().toURL()}\")",
            "include classpath(\"more.conf\")" to "classpath(\"more.conf\")",
            "include required(\"more.conf\")" to "\"more.conf\"",
         )
         includes.forEach { (include, what) ->
            val root = project(parent(), moreConf = include)
            write(root, "more.conf", "output: \"from-include\"")

            selfContained(root, checkLock = true).messages.single().detailMessage shouldBe
               "taxi.conf includes $what. $selfContainedReason Copy the settings it needs into taxi.conf."
            TaxiPackageLoader.forDirectoryContainingTaxiFile(root).load(selfContained = true).output shouldBe "dist/"
         }
      }

      it("reads includes in a normal load") {
         val root = project(moreConf = "include \"more.conf\"")
         write(root, "more.conf", "output: \"from-include\"")

         TaxiPackageLoader.forDirectoryContainingTaxiFile(root).load().output shouldBe "from-include"
         normally(root).errors().shouldBeEmpty()
      }

      it("never reads the environment or system properties, in a normal load too") {
         listOf("\${HOME}", "\${user.home}").forEach { lookup ->
            val root = project(moreConf = "output: $lookup")

            val error = shouldThrow<MalformedTaxiConfFileException> { TaxiPackageLoader.forDirectoryContainingTaxiFile(root).load() }

            error.message shouldBe "taxi.conf reads $lookup, which isn't a setting in the file. A project's taxi.conf never reads " +
               "environment variables or system properties. Write the value into taxi.conf, or put the setting in ~/.taxi/taxi.conf, which can read them."
            error.message shouldNotContain home
         }
      }

      it("a dependency's never reads the environment, in any load") {
         val dependencyRoot = project(moreConf = "additionalSources: { \"${WordsTranspiler.KEY}\" = \${HOME} }")
         // As the package manager reads a dependency it's fetched
         val fetcher = { _: TaxiPackageProject ->
            object : DependencyFetcher {
               override fun fetchDependencies(projectConfig: TaxiPackageProject) =
                  listOf(TaxiProjectLoader(dependencyRoot.resolve("taxi.conf")).load())
            }
         }
         val root = project()
         val loads = listOf(
            { TaxiSourcesLoader.loadPackageAndDependencies(root, TaxiPackageLoader.forDirectoryContainingTaxiFile(root).load(), fetcher(TaxiPackageProject("a/b", "1.0.0"))) },
            { TaxiSourcesLoader.loadSelfContained(root, fetcher) },
         )

         loads.forEach { load ->
            val said = try {
               val sources = load()
               sources.messages.joinToString { it.detailMessage } + sources.sources.joinToString { it.content }
            } catch (e: Exception) {
               e.message.orEmpty()
            }
            said shouldNotContain home
         }
      }

      it("can't be a link to a file outside the package, which isn't read") {
         val parent = parent()
         val root = parent.resolve("project").createDirectories()
         val outside = write(parent, "elsewhere/taxi.conf", "name: acme/words\nversion: 0.1.0\nsecret = s3cret }")
         Files.createSymbolicLink(root.resolve("taxi.conf"), outside)
         // Reading it would fail
         outside.toFile().setReadable(false)

         val error = shouldThrow<MalformedTaxiConfFileException> { TaxiSourcesLoader.loadSelfContained(root, noDependencies) }

         error.message shouldBe "taxi.conf is outside the package, through a symbolic link. $selfContainedReason " +
            "Copy what it links to into the package, in place of the link."
      }

      it("that doesn't describe a package is an error on taxi.conf") {
         val root = project(moreConf = "sourceRoot = []")

         val error = shouldThrow<MalformedTaxiConfFileException> { TaxiPackageLoader.forDirectoryContainingTaxiFile(root).load(selfContained = true) }

         error.path shouldBe root.resolve("taxi.conf")
         error.lineNumber shouldBe 5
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

      it("can't include a file, a URL or a resource, whether required or not, and none is read") {
         val parent = parent()
         val outside = write(parent, "elsewhere/more.conf", "inherits: Int")
         val includes = listOf(
            "include file(\"$outside\")" to "file(\"$outside\")",
            "include url(\"${outside.toUri()}\")" to "url(\"${outside.toUri().toURL()}\")",
            "include classpath(\"more.conf\")" to "classpath(\"more.conf\")",
            "include required(\"more.conf\")" to "\"more.conf\"",
            "include required(file(\"$outside\"))" to "file(\"$outside\")",
         )
         includes.forEach { (include, what) ->
            val root = project(parent())
            write(root, "src/words.conf", include)
            write(root, "src/more.conf", "inherits: Int")

            val sources = selfContained(root, checkLock = true)

            sources.messages.single().detailMessage shouldBe
               "src/words.conf includes $what. $selfContainedReason Copy the settings it needs into src/words.conf."
            sources.sources.none { it.sourceName.endsWith("Words.taxi") } shouldBe true
         }
      }

      it("that include another file and can't be read give both errors") {
         val root = project()
         write(root, "src/words.conf", "include \"more.conf\"\na: \${b}\nb: \${a}")

         selfContained(root).errors().map { it.detailMessage.substringBefore(" A published").substringBefore(":") } shouldContainExactly listOf(
            "src/words.conf includes \"more.conf\".",
            "Can't read src/words.conf",
         )
      }

      it("can't read an optional environment variable") {
         val root = project()
         write(root, "src/words.conf", "inherits: Int\ninherits: \${?HOME}")

         selfContained(root).errors().single().detailMessage shouldContain "src/words.conf reads `HOME` from the environment."
      }

      it("are given to the transpiler with what they read from the environment and include, in a normal load") {
         val root = project()
         val more = write(root, "src/more.conf", "inherits: Int")
         write(root, "src/words.conf", "include file(\"$more\")\nfrom: \${HOME}")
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

      it("a dependency's never reads the environment or includes, in a normal load too") {
         val dependencyRoot = project()
         val settings = write(dependencyRoot, "src/words.conf", "inherits: \${HOME}")
         val other = project()
         val unreadable = write(other, "src/words.conf", "inherits: {")
         val fetcher = object : DependencyFetcher {
            override fun fetchDependencies(projectConfig: TaxiPackageProject) =
               listOf(dependencyRoot, other).map { TaxiProjectLoader(it.resolve("taxi.conf"), readIncludes = false).load() }
         }
         val root = project()

         val sources = TaxiSourcesLoader.loadPackageAndDependencies(root, TaxiPackageLoader.forDirectoryContainingTaxiFile(root).load(), fetcher)

         sources.errors().map { it.sourceName to it.detailMessage.substringBefore(" A published").substringBefore(":") } shouldContainExactlyInAnyOrder listOf(
            sourceName(settings) to "src/words.conf reads `HOME` from the environment.",
            sourceName(unreadable) to "Can't read src/words.conf",
         )
         sources.messages.forEach { it.detailMessage shouldNotContain home }
         sources.sources.forEach { it.content shouldNotContain home }
      }

      it("a dependency's, loaded on its own, never reads the environment") {
         val root = project()
         write(root, "src/words.conf", "inherits: \${HOME}")
         val project = TaxiPackageLoader.forDirectoryContainingTaxiFile(root).load()

         val sources = TaxiSourcesLoader.loadPackage(root, project, dependency = true)

         sources.errors().single().detailMessage shouldStartWith "src/words.conf reads `HOME` from the environment."
         // Loaded as the project being worked on, it does
         TaxiSourcesLoader.loadPackage(root, project).generated() shouldBe "type Name inherits $home"
      }

      it("that can't be read is given to the transpiler as it is, in a normal load") {
         val root = project()
         write(root, "src/words.conf", "inherits: {")

         val sources = normally(root)

         // The transpiler reports on it, and the loader adds nothing
         sources.errors().single().detailMessage shouldStartWith "Couldn't convert the @test/words files in acme/words"
      }

      it("that can't be read is an error on the file, and the transpiler isn't run, when self-contained") {
         val root = project()
         val settings = write(root, "src/words.conf", "inherits: {")

         val sources = TaxiSourcesLoader.loadSelfContained(root, noDependencies)

         val error = sources.errors().single()
         error.sourceName shouldBe sourceName(settings)
         error.detailMessage shouldContain "Can't read src/words.conf:"
         sources.sources.none { it.sourceName.endsWith("Words.taxi") } shouldBe true
      }

      it("are read from the content given, not from disk") {
         val root = project()
         val project = TaxiPackageLoader.forDirectoryContainingTaxiFile(root).load()
         // As a server may be sent a project: the settings file isn't on disk
         val settings = lang.taxi.sources.SourceCode("words.conf", "inherits: Int", root.resolve("src/words.conf"))
         val words = lang.taxi.sources.SourceCode.from(root.resolve("src/some.words"))

         val result = SourceTranspilerRunner(listOf(WordsTranspiler())).transpile(project, mapOf(WordsTranspiler.KEY to listOf(words, settings)))

         result.messages.shouldBeEmpty()
         result.sources.single().content shouldBe "type Name inherits Int"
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
            "src/linked.words is outside the package, through a symbolic link.",
            "src/words.conf is outside the package, through a symbolic link.",
         )
         // Where a link goes isn't said
         errors.forEach { it.detailMessage shouldNotContain "elsewhere" }
         errors.map { it.sourceName } shouldContainExactly listOf(sourceName(root.resolve("src/linked.words")), sourceName(root.resolve("src/words.conf")))

         // A state file, in a project that's otherwise fine
         val other = project(parent())
         val outsideLock = write(parent, "elsewhere/words.lock", "Name")
         // Looked for in the directory the glob starts from
         Files.createSymbolicLink(other.resolve("src").resolve(WordsTranspiler.LOCK_FILE), outsideLock)
         selfContained(other, checkLock = true).errors().single().detailMessage shouldContain
            "src/words.lock is outside the package, through a symbolic link."
      }

      it("can't be reached through a link from a state file the transpiler returns but didn't declare, which isn't read") {
         val parent = parent()
         val root = project(parent)
         write(root, "src/some.words", "Name\nstate:other.lock")
         val outside = write(parent, "elsewhere/other.lock", "kept")
         Files.createSymbolicLink(root.resolve("other.lock"), outside)
         // Reading it would fail
         outside.toFile().setReadable(false)

         val errors = selfContained(root, checkLock = true).errors()

         errors.map { it.detailMessage.substringBefore(". ") } shouldContainExactly listOf(
            "other.lock is outside the package, through a symbolic link",
            "words.lock doesn't exist yet",
         )
         errors.first().sourceName shouldBe sourceName(root.resolve("other.lock"))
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
            "README.md is outside the package, through a symbolic link.",
            "src/other.taxi is outside the package, through a symbolic link.",
         )
         sources.sources.none { it.content.contains("Other") } shouldBe true
         sources.readme.shouldBeNull()
         normally(root).sources.any { it.content.contains("Other") } shouldBe true
      }

      it("aren't read, or walked, when a .taxi file or a directory under the source root links to them") {
         val parent = parent()
         val root = project(parent)
         val elsewhere = parent.resolve("elsewhere")
         write(parent, "elsewhere/other.taxi", "type Other inherits String")
         val secret = write(parent, "elsewhere/secret.taxi", "type Secret inherits String")
         // Reading it would fail
         secret.toFile().setReadable(false)
         Files.createSymbolicLink(root.resolve("src/linked"), elsewhere)
         Files.createSymbolicLink(root.resolve("src/secret.taxi"), secret)

         val sources = selfContained(root, checkLock = true)

         sources.errors().map { it.detailMessage.substringBefore(" A published") } shouldContainExactlyInAnyOrder listOf(
            "src/linked is outside the package, through a symbolic link.",
            "src/secret.taxi is outside the package, through a symbolic link.",
         )
         sources.sources.none { it.content.contains("Other") || it.content.contains("Secret") } shouldBe true
      }

      it("are read through a linked directory in a normal load") {
         val parent = parent()
         val root = project(parent)
         write(parent, "elsewhere/other.taxi", "type Other inherits String")
         Files.createSymbolicLink(root.resolve("src/linked"), parent.resolve("elsewhere"))

         normally(root).sources.any { it.content.contains("Other") } shouldBe true
      }

      it("can't be the source directory") {
         val parent = parent()
         val root = project(parent, moreConf = "sourceRoot: \"../elsewhere/\"")
         write(parent, "elsewhere/other.taxi", "type Other inherits String")

         val error = selfContained(root).errors().single()

         error.detailMessage shouldBe "taxi.conf's sourceRoot (\"../elsewhere/\") is outside the package. " +
            "$selfContainedReason Move the files into the package, and change sourceRoot to match."
      }

      it("can't be the source directory through a link followed by ..") {
         val parent = parent()
         write(parent, "elsewhere/other.taxi", "type Other inherits String")
         val root = project(parent, moreConf = "sourceRoot: \"lnk/..\"")
         // The OS reads lnk/.. as the directory above where the link goes: here, elsewhere
         Files.createSymbolicLink(root.resolve("lnk"), write(parent, "elsewhere/x/keep.txt", "").parent)

         val sources = selfContained(root)

         sources.errors().single().detailMessage shouldStartWith "taxi.conf's sourceRoot (\"lnk/..\") is outside the package."
         sources.sources.none { it.content.contains("Other") } shouldBe true
      }

      it("can't be named by a glob through a link followed by ..") {
         val parent = parent()
         write(parent, "elsewhere/more.words", "Other")
         val root = project(parent, glob = "lnk/../*.words")
         Files.createSymbolicLink(root.resolve("lnk"), write(parent, "elsewhere/x/keep.txt", "").parent)

         val sources = selfContained(root)

         sources.errors().single().detailMessage shouldContain "taxi.conf names @test/words files with \"lnk/../*.words\", which reaches outside the package."
         sources.sources.none { it.content.contains("Other") } shouldBe true
      }

      it("follow .. after a link as the OS does") {
         val parent = parent()
         val target = write(parent, "elsewhere/x/keep.txt", "").parent
         val link = Files.createSymbolicLink(parent.resolve("lnk"), target)

         realPath(link.resolve("..")) shouldBe parent.resolve("elsewhere")
         realPath(link.resolve("../missing")) shouldBe parent.resolve("elsewhere/missing")
      }
   }

   describe("the source directory") {
      it("reads a .taxi file once, however many links lead to its directory") {
         val root = project()
         write(root, "src/shared/t.taxi", "type T inherits String")
         Files.createSymbolicLink(root.resolve("src/a"), root.resolve("src/shared"))
         Files.createSymbolicLink(root.resolve("src/b"), root.resolve("src/shared"))

         TaxiSourcesLoader.loadSelfContained(root, noDependencies).sources.count { it.content.contains("type T ") } shouldBe 1
      }

      it("is walked quickly when links branch without looping") {
         val root = project()
         // Each d<n> holds two links to d<n+1>: walking every path would visit d30 2^30 times
         val depth = 30
         (0 until depth).forEach { n ->
            root.resolve("src/d$n").createDirectories()
         }
         write(root, "src/d$depth/t.taxi", "type T inherits String")
         (0 until depth).forEach { n ->
            Files.createSymbolicLink(root.resolve("src/d$n/x"), root.resolve("src/d${n + 1}"))
            Files.createSymbolicLink(root.resolve("src/d$n/y"), root.resolve("src/d${n + 1}"))
         }

         val sources = finishesWithin(20_000) { TaxiSourcesLoader.loadSelfContained(root, noDependencies) }

         sources.sources.count { it.content.contains("type T ") } shouldBe 1
      }
   }

   describe("files Taxi doesn't load") {
      it("are left alone, whatever they read") {
         val root = project(moreConf = "additionalSources: { \"${WordsTranspiler.KEY}\" = \"src/*.words\", \"@orbital/config\" = \"*.conf\" }")
         write(root, "auth.conf", "include \"secrets.conf\"\ntoken: \${HOME}")
         write(root, "connections.conf", "password: \${?DB_PASSWORD}")

         selfContained(root).messages.shouldBeEmpty()
      }

      it("include the user's own taxi.conf, which can read system properties, and is named when it reads one that isn't set") {
         val root = project()
         val userConf = write(parent(), ".taxi/taxi.conf", "credentials: [ { repositoryName: hub, token: \${user.home} } ]")

         TaxiPackageLoader.forDirectoryContainingTaxiFile(root).withConfigFileAt(userConf).load().credentials.single().token shouldBe
            System.getProperty("user.home")

         userConf.writeText("credentials: [ { repositoryName: hub, token: \${TAXI_TEST_NOT_SET} } ]")
         val error = shouldThrow<MalformedTaxiConfFileException> { TaxiPackageLoader.forDirectoryContainingTaxiFile(root).withConfigFileAt(userConf).load() }
         error.path shouldBe userConf
         error.message shouldBe "$userConf reads \${TAXI_TEST_NOT_SET}, which isn't set as an environment variable or system property. " +
            "Set it, or write the value into $userConf."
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
         TaxiPackageLoader.forDirectoryContainingTaxiFile(root).withConfigFileAt(userConf).load().credentials.single().token shouldBe home
      }

      it("include only the repositories and credentials from the user's own taxi.conf, when self-contained") {
         val root = project()
         val userConf = write(
            parent(), ".taxi/taxi.conf",
            "dependencies: { \"acme/other\": \"1.0.0\" }\ncredentials: [ { repositoryName: hub, token: s3cret } ]"
         )

         val selfContained = TaxiPackageLoader.forDirectoryContainingTaxiFile(root).withConfigFileAt(userConf).load(selfContained = true)
         val normal = TaxiPackageLoader.forDirectoryContainingTaxiFile(root).withConfigFileAt(userConf).load()

         selfContained.credentials.single().token shouldBe "s3cret"
         selfContained.dependencies shouldBe emptyMap()
         normal.credentials.single().token shouldBe "s3cret"
         normal.dependencies shouldBe mapOf("acme/other" to "1.0.0")
      }
   }

   it("applies the rules to each dependency, in its own directory") {
      val dependencyRoot = project(moreConf = "unused: \${HOME}")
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
