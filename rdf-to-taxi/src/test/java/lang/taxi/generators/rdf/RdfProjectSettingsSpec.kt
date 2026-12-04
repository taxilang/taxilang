package lang.taxi.generators.rdf

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import lang.taxi.sources.SourceCode
import org.eclipse.rdf4j.rio.RDFFormat

/**
 * Finding the profile and lock file for the RDF files stored in a Taxi project, and working out each file's syntax.
 */
class RdfProjectSettingsSpec : DescribeSpec({
   val turtle = PREFIXES + "fi:Bond a owl:Class ."

   describe("finding the profile and lock file") {
      val profile = SourceCode("rdf/${RdfProjectSettings.PROFILE_FILE_NAME}", """namespaces { "https://ontology.acme.example/fi/": "acme.fi" }""")
      val rdfFiles = listOf(SourceCode("rdf/fi/fi.ttl", turtle), SourceCode("rdf/fi/more/bonds.ttl", turtle))

      it("uses the profile in a parent directory of the RDF files, and the lock file beside it") {
         val lock = RdfTaxiGenerator(RdfImportProfile.parse(profile.content)).generate(turtle).lock
         val lockFile = SourceCode("rdf/${NameLock.DEFAULT_FILE_NAME}", lock.toJson())

         val settings = RdfProjectSettings.find(rdfFiles, listOf(lockFile, profile))

         settings.profileFile shouldBe profile
         settings.profile.namespaceFor(fi("Bond")) shouldBe "acme.fi"
         settings.lock.shouldNotBeNull().lookup(fi("Bond")).shouldNotBeNull()
         settings.lockFile shouldBe lockFile
      }

      it("uses the nearest profile, and finds the lock file the profile names") {
         val nearer = SourceCode(
            "rdf/fi/${RdfProjectSettings.PROFILE_FILE_NAME}",
            """
            defaultNamespace: "nearer"
            lockFile: "../names.lock.json"
            """.trimIndent()
         )
         val lockFile = SourceCode("rdf/names.lock.json", NameLock().toJson())

         val settings = RdfProjectSettings.find(rdfFiles, listOf(profile, nearer, lockFile))

         settings.profileFile shouldBe nearer
         settings.lockFile shouldBe lockFile
      }

      it("finds settings among files named by their URI") {
         val root = "file:///projects/acme/"
         val uriProfile = profile.copy(sourceName = root + profile.sourceName)
         val lockFile = SourceCode(root + "rdf/${NameLock.DEFAULT_FILE_NAME}", NameLock().toJson())

         val settings = RdfProjectSettings.find(
            rdfFiles.map { it.copy(sourceName = root + it.sourceName) },
            listOf(uriProfile, lockFile)
         )

         settings.profileFile shouldBe uriProfile
         settings.lockFile shouldBe lockFile
      }

      it("ignores a profile that isn't in a directory holding the RDF files") {
         val elsewhere = profile.copy(sourceName = "other/${RdfProjectSettings.PROFILE_FILE_NAME}")

         val settings = RdfProjectSettings.find(rdfFiles, listOf(elsewhere))

         settings shouldBe RdfProjectSettings(RdfImportProfile(), null, null, null)
      }

      it("names the profile when it can't be read") {
         val broken = profile.copy(content = "namespaces {")

         val exception = shouldThrow<RdfImportException> { RdfProjectSettings.find(rdfFiles, listOf(broken)) }

         exception.fileName shouldBe broken.sourceName
      }

      it("uses the default profile when there are no RDF files") {
         val settings = RdfProjectSettings.find(emptyList(), listOf(profile))

         settings shouldBe RdfProjectSettings(RdfImportProfile(), null, null, null)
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
