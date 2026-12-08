package lang.taxi.generators.rdf

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import lang.taxi.packages.SourcesTypes
import lang.taxi.packages.TaxiPackageLoader
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.sources.SourceCode
import lang.taxi.packages.fileName
import org.eclipse.rdf4j.rio.RDFFormat
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * Finding the profile and lock file for the RDF files stored in a Taxi project, and working out each file's syntax.
 */
class RdfProjectSettingsSpec : DescribeSpec({
   val turtle = PREFIXES + "fi:Bond a owl:Class ."

   describe("finding the profile and lock file") {
      val project = TaxiPackageProject("acme/ontology", "0.1.0", additionalSources = mapOf(SourcesTypes.RDF to "rdf/**/*.ttl"))
      val profile = SourceCode("rdf/${RdfProjectSettings.PROFILE_FILE_NAME}", """namespaces { "https://ontology.acme.example/fi/": "acme.fi" }""")
      val rdfFiles = listOf(SourceCode("rdf/fi.ttl", turtle), SourceCode("rdf/more/bonds.ttl", turtle))

      it("uses the profile and the lock file in the directory holding all the RDF files") {
         val lock = RdfTaxiGenerator(RdfImportProfile.parse(profile.content)).generate(turtle).lock
         val lockFile = SourceCode("rdf/${NameLock.FILE_NAME}", lock.toJson())

         val settings = RdfProjectSettings.find(project, rdfFiles, listOf(lockFile, profile))

         settings.profileFile shouldBe profile
         settings.profile.namespaceFor(fi("Bond")) shouldBe "acme.fi"
         settings.lock.shouldNotBeNull().lookup(fi("Bond")).shouldNotBeNull()
         settings.lockFile shouldBe lockFile
      }

      it("finds settings among files named by their URI") {
         val root = "file:///projects/acme/"
         val uriProfile = profile.copy(sourceName = root + profile.sourceName)
         val lockFile = SourceCode(root + "rdf/${NameLock.FILE_NAME}", NameLock().toJson())

         val settings = RdfProjectSettings.find(
            project,
            rdfFiles.map { it.copy(sourceName = root + it.sourceName) },
            listOf(uriProfile, lockFile)
         )

         settings.profileFile shouldBe uriProfile
         settings.lockFile shouldBe lockFile
      }

      it("ignores a profile and lock file in any other directory") {
         val elsewhere = listOf("other/", "", "rdf/more/").flatMap { directory ->
            listOf(
               profile.copy(sourceName = "$directory${RdfProjectSettings.PROFILE_FILE_NAME}"),
               SourceCode("$directory${NameLock.FILE_NAME}", NameLock().toJson())
            )
         }

         val settings = RdfProjectSettings.find(project, rdfFiles, elsewhere)

         settings shouldBe RdfProjectSettings(RdfImportProfile(), null, null, null)
      }

      it("names the profile when it can't be read") {
         val broken = profile.copy(content = "namespaces {")

         val exception = shouldThrow<RdfImportException> { RdfProjectSettings.find(project, rdfFiles, listOf(broken)) }

         exception.fileName shouldBe broken.sourceName
      }

      it("uses the default profile when there are no RDF files") {
         val settings = RdfProjectSettings.find(project, emptyList(), listOf(profile))

         settings shouldBe RdfProjectSettings(RdfImportProfile(), null, null, null)
      }
   }

   describe("finding them for a project on disk") {
      /**
       * A project naming [glob] as its RDF files, holding [files], each with the same Turtle.
       */
      fun settingsOf(glob: String, vararg files: String, parent: Path = Files.createTempDirectory("rdf-project")): Pair<Path, RdfProjectSettings> {
         val projectRoot = parent.toRealPath()
         projectRoot.resolve("taxi.conf").writeText("name: acme/ontology\nversion: 0.1.0\nadditionalSources: { \"@taxi/rdf\" = \"$glob\" }")
         files.forEach { file -> projectRoot.resolve(file).also { it.parent.createDirectories() }.writeText(turtle) }
         val project = TaxiPackageLoader.forDirectoryContainingTaxiFile(projectRoot).load()
         val found = rdfFilesFound(project).partition { RdfProjectSettings.isSettingsFile(it.fileName) }
         return projectRoot to RdfProjectSettings.find(project, found.second, found.first)
      }

      it("uses a profile only in the RDF directory, and puts the lock file there") {
         val projectRoot = Files.createTempDirectory("rdf-project").toRealPath()
         projectRoot.resolve(RdfProjectSettings.PROFILE_FILE_NAME).writeText("""defaultNamespace: "above"""")

         val (_, settings) = settingsOf("rdf/*.ttl", "rdf/fi.ttl", parent = projectRoot)

         settings.profileFile.shouldBeNull()
         settings.profile shouldBe RdfImportProfile()
         settings.lock.shouldBeNull()
         settings.lockPath shouldBe projectRoot.resolve("rdf").resolve(NameLock.FILE_NAME)
      }

      it("keeps the lock file in the RDF directory when files are added in another directory below it") {
         val (projectRoot, settings) = settingsOf("rdf/**/*.ttl", "rdf/fi/fi.ttl")
         val lockPath = settings.lockPath.shouldNotBeNull()
         lockPath shouldBe projectRoot.resolve("rdf").resolve(NameLock.FILE_NAME)
         lockPath.writeText(NameLock().toJson())

         val (_, later) = settingsOf("rdf/**/*.ttl", "rdf/party/party.ttl", parent = projectRoot)

         later.lockPath shouldBe lockPath
         later.lockFile.shouldNotBeNull().path shouldBe lockPath
      }

      it("finds the profile in the RDF directory, though the files are all in a directory below it") {
         val projectRoot = Files.createTempDirectory("rdf-project").toRealPath()
         val profileFile = projectRoot.resolve("rdf").createDirectories().resolve(RdfProjectSettings.PROFILE_FILE_NAME)
         profileFile.writeText("""namespaces { "https://ontology.acme.example/fi/": "acme.fi" }""")

         val (_, settings) = settingsOf("rdf/**/*.ttl", "rdf/fi/fi.ttl", parent = projectRoot)

         settings.profileFile.shouldNotBeNull().path shouldBe profileFile
      }

      it("uses the directory of a glob that names one file") {
         val (projectRoot, settings) = settingsOf("ontology/fi.ttl", "ontology/fi.ttl")

         settings.lockPath shouldBe projectRoot.resolve("ontology").resolve(NameLock.FILE_NAME)
      }

      it("refuses a lock file that is a link to a file outside the project") {
         val projectRoot = Files.createTempDirectory("rdf-project").toRealPath()
         val outside = Files.createTempFile("outside", ".json")
         outside.writeText(NameLock().toJson())
         Files.createSymbolicLink(projectRoot.resolve("rdf").createDirectories().resolve(NameLock.FILE_NAME), outside)

         shouldThrow<RdfImportException> { settingsOf("rdf/*.ttl", "rdf/fi.ttl", parent = projectRoot) }
            .message.shouldContain("is outside the project")
      }

      it("refuses a profile outside the project, when the RDF files are outside it") {
         val parent = Files.createTempDirectory("rdf-parent").toRealPath()
         parent.resolve("shared").createDirectories().resolve(RdfProjectSettings.PROFILE_FILE_NAME).writeText("""defaultNamespace: "shared"""")
         parent.resolve("shared/fi.ttl").writeText(turtle)

         shouldThrow<RdfImportException> { settingsOf("../shared/*.ttl", parent = parent.resolve("project").createDirectories()) }
            .message.shouldContain("The import profile")
      }
   }

   describe("working out a file's syntax") {
      it("reads the syntax from the file extension, and reads .owl files as RDF/XML") {
         RdfSource.formatOf("rdf/fi.ttl") shouldBe RDFFormat.TURTLE
         RdfSource.formatOf("rdf/fi.rdf") shouldBe RDFFormat.RDFXML
         RdfSource.formatOf("rdf/fi.owl") shouldBe RDFFormat.RDFXML
         RdfSource.formatOf("rdf/fi.nt") shouldBe RDFFormat.NTRIPLES
      }

      it("fails when the extension isn't an RDF syntax") {
         shouldThrow<IllegalStateException> { RdfSource.formatOf("rdf/fi.txt") }
      }
   }
})
