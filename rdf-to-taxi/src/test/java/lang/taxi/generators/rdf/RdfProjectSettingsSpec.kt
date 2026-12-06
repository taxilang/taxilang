package lang.taxi.generators.rdf

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import lang.taxi.utils.PathGlob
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

   fun rdfFile(projectRoot: Path, relativePath: String, content: String = turtle): Path {
      val path = projectRoot.resolve(relativePath)
      path.parent.createDirectories()
      path.writeText(content)
      return path
   }

   describe("finding the profile and lock file") {
      it("uses the profile in a parent directory of the RDF files, and the lock file beside it") {
         val projectRoot = Files.createTempDirectory("rdf-project")
         projectRoot.resolve("taxi.conf").writeText("name: acme/ontology\nversion: 0.1.0")
         val rdfDirectory = projectRoot.resolve("rdf").createDirectories()
         val profileFile = rdfDirectory.resolve(RdfProjectSettings.PROFILE_FILE_NAME)
         profileFile.writeText("""namespaces { "https://ontology.acme.example/fi/": "acme.fi" }""")
         val lock = RdfTaxiGenerator(RdfImportProfile.load(profileFile)).generate(turtle).lock
         rdfDirectory.resolve(NameLock.DEFAULT_FILE_NAME).writeText(lock.toJson())

         rdfFile(projectRoot, "rdf/fi/fi.ttl")
         rdfFile(projectRoot, "rdf/fi/more/bonds.ttl")

         val settings = RdfProjectSettings.find(PathGlob(projectRoot, "rdf/fi/**/*.ttl"))

         settings.profileFile shouldBe profileFile
         settings.profile.namespaceFor(fi("Bond")) shouldBe "acme.fi"
         settings.lock.shouldNotBeNull().lookup(fi("Bond")).shouldNotBeNull()
         settings.lockFile shouldBe rdfDirectory.resolve(NameLock.DEFAULT_FILE_NAME)
      }

      it("doesn't look above the project root for a profile, and without one, puts the lock file in the RDF directory") {
         val outside = Files.createTempDirectory("rdf-project")
         outside.resolve(RdfProjectSettings.PROFILE_FILE_NAME).writeText("""defaultNamespace: "outside"""")
         val projectRoot = outside.resolve("project").createDirectories()
         projectRoot.resolve("taxi.conf").writeText("name: acme/ontology\nversion: 0.1.0")

         rdfFile(projectRoot, "rdf/fi.ttl")

         val settings = RdfProjectSettings.find(PathGlob(projectRoot, "rdf/*.ttl"))

         settings.profileFile.shouldBeNull()
         settings.profile shouldBe RdfImportProfile()
         settings.lock.shouldBeNull()
         settings.lockFile shouldBe projectRoot.resolve("rdf").resolve(NameLock.DEFAULT_FILE_NAME)
      }

      it("keeps the lock file in the RDF directory when files are added in another directory below it") {
         val projectRoot = Files.createTempDirectory("rdf-project")
         projectRoot.resolve("taxi.conf").writeText("name: acme/ontology\nversion: 0.1.0")
         val rdfFiles = PathGlob(projectRoot, "rdf/**/*.ttl")
         rdfFile(projectRoot, "rdf/fi/fi.ttl")
         val lockFile = RdfProjectSettings.find(rdfFiles).lockFile

         rdfFile(projectRoot, "rdf/party/party.ttl")

         lockFile shouldBe projectRoot.resolve("rdf").resolve(NameLock.DEFAULT_FILE_NAME)
         RdfProjectSettings.find(rdfFiles).lockFile shouldBe lockFile
      }

      it("finds the profile in the RDF directory, though the files are all in a directory below it") {
         val projectRoot = Files.createTempDirectory("rdf-project")
         projectRoot.resolve("taxi.conf").writeText("name: acme/ontology\nversion: 0.1.0")
         rdfFile(projectRoot, "rdf/fi/fi.ttl")
         val profileFile = projectRoot.resolve("rdf").resolve(RdfProjectSettings.PROFILE_FILE_NAME)
         profileFile.writeText("""namespaces { "https://ontology.acme.example/fi/": "acme.fi" }""")

         RdfProjectSettings.find(PathGlob(projectRoot, "rdf/**/*.ttl")).profileFile shouldBe profileFile
      }

      it("uses the directory of a glob that names one file") {
         val projectRoot = Files.createTempDirectory("rdf-project")
         projectRoot.resolve("taxi.conf").writeText("name: acme/ontology\nversion: 0.1.0")
         rdfFile(projectRoot, "ontology/fi.ttl")

         RdfProjectSettings.find(PathGlob(projectRoot, "ontology/fi.ttl")).lockFile shouldBe
            projectRoot.resolve("ontology").resolve(NameLock.DEFAULT_FILE_NAME)
      }
   }

   describe("keeping to the project's directory") {
      fun project(): Path {
         val projectRoot = Files.createTempDirectory("rdf-project")
         projectRoot.resolve("taxi.conf").writeText("name: acme/ontology\nversion: 0.1.0")
         rdfFile(projectRoot, "rdf/fi.ttl")
         return projectRoot
      }

      it("refuses a lock file the profile names outside the project, before reading it") {
         listOf("../../outside.lock.json", "/etc/outside.lock.json").forEach { lockFile ->
            val projectRoot = project()
            projectRoot.resolve("rdf/${RdfProjectSettings.PROFILE_FILE_NAME}").writeText("""lockFile: "$lockFile"""")
            shouldThrow<RdfImportException> { RdfProjectSettings.find(PathGlob(projectRoot, "rdf/*.ttl")) }
               .message.shouldContain("is outside the project")
         }
      }

      it("refuses a lock file that is a link to a file outside the project") {
         val projectRoot = project()
         val outside = Files.createTempFile("outside", ".json")
         Files.createSymbolicLink(projectRoot.resolve("rdf/${NameLock.DEFAULT_FILE_NAME}"), outside)
         shouldThrow<RdfImportException> { RdfProjectSettings.find(PathGlob(projectRoot, "rdf/*.ttl")) }
            .message.shouldContain("is outside the project")
      }

      it("refuses a profile outside the project, when the RDF files are outside it") {
         val parent = Files.createTempDirectory("rdf-parent")
         rdfFile(parent, "shared/fi.ttl")
         parent.resolve("shared/${RdfProjectSettings.PROFILE_FILE_NAME}").writeText("""defaultNamespace: "shared"""")
         val projectRoot = parent.resolve("project").createDirectories()
         projectRoot.resolve("taxi.conf").writeText("name: acme/ontology\nversion: 0.1.0")
         shouldThrow<RdfImportException> { RdfProjectSettings.find(PathGlob(projectRoot, "../shared/*.ttl")) }
            .message.shouldContain("The import profile")
      }

      it("accepts a lock file in another directory of the project") {
         val projectRoot = project()
         projectRoot.resolve("rdf/${RdfProjectSettings.PROFILE_FILE_NAME}").writeText("""lockFile: "../locks/names.lock.json"""")
         RdfProjectSettings.find(PathGlob(projectRoot, "rdf/*.ttl")).lockFile.normalize() shouldBe projectRoot.resolve("locks/names.lock.json")
      }
   }

   describe("reading a profile on its own") {
      it("doesn't resolve a setting from an environment variable or a system property") {
         val variable = System.getenv().keys.first { it.matches(Regex("[A-Z_]+")) }
         shouldThrow<RdfImportException> { RdfImportProfile.parse("defaultNamespace: \${$variable}") }
            .message.shouldContain("Can't read the import profile")
         shouldThrow<RdfImportException> { RdfImportProfile.parse("defaultNamespace: \${user.home}") }
         // A setting can still refer to another in the profile
         RdfImportProfile.parse("ns: \"acme\"\ndefaultNamespace: \${ns}").defaultNamespace shouldBe "acme"
      }

      it("refuses to include other files or URLs") {
         val other = Files.createTempFile("other", ".conf")
         other.writeText("defaultNamespace: included")
         listOf("include file(\"$other\")", "include \"$other\"", "include url(\"${other.toUri()}\")", "include classpath(\"reference.conf\")")
            .forEach { include ->
               val profileFile = Files.createTempDirectory("profile").resolve(RdfProjectSettings.PROFILE_FILE_NAME)
               profileFile.writeText(include)
               shouldThrow<RdfImportException> { RdfImportProfile.load(profileFile) }
                  .message.shouldContain("can't include other files or URLs")
            }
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
