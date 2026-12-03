package lang.taxi.generators.rdf

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import lang.taxi.Compiler
import lang.taxi.messages.Severity
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.relativeTo
import kotlin.io.path.writeText

/**
 * Regenerating after an ontology release: the lock file, deprecation and the change summary.
 * Test names start with the spec ID from rdf-to-taxi-by-example.
 */
class RegenerationSpec : DescribeSpec({
   val release2026_3 = """
      $PREFIXES
      <https://ontology.acme.example/fi/> a owl:Ontology ; owl:versionInfo "2026.3" .
      fi:FI_0000522 a owl:DatatypeProperty ; rdfs:label "day count convention"@en ; rdfs:range xsd:string .
      fi:hasTicker a owl:DatatypeProperty ; rdfs:range xsd:string .
      fi:hasLegacyCode a owl:DatatypeProperty ; rdfs:range xsd:string .
      fi:hasInstrumentIdentifier a owl:DatatypeProperty ; rdfs:range xsd:string .
   """.trimIndent()

   val release2026_4 = """
      $PREFIXES
      @prefix dcterms: <http://purl.org/dc/terms/> .
      <https://ontology.acme.example/fi/> a owl:Ontology ; owl:versionInfo "2026.4" .

      # label reworded
      fi:FI_0000522 a owl:DatatypeProperty ; rdfs:label "day count basis"@en ; rdfs:range xsd:string .

      # term retired
      fi:hasTicker a owl:DatatypeProperty ; rdfs:range xsd:string ;
          owl:deprecated true ;
          dcterms:isReplacedBy fi:hasFigi .

      # term removed entirely: fi:hasLegacyCode

      fi:hasInstrumentIdentifier a owl:DatatypeProperty ; rdfs:range xsd:string .

      # new term
      fi:hasFigi a owl:DatatypeProperty ;
          rdfs:subPropertyOf fi:hasInstrumentIdentifier .
   """.trimIndent()

   /**
    * A project directory holding a profile and one ontology file.
    */
   fun project(ontology: String, profileExtras: String = ""): Path {
      val directory = Files.createTempDirectory("rdf-regeneration")
      directory.resolve("fi.ttl").writeText(ontology)
      directory.resolve("ontology-import.conf").writeText(
         """
         source { files: ["fi.ttl"] }
         namespaces { "https://ontology.acme.example/fi/": "acme.fi" }
         packages { "acme/ontology-fi": ["https://ontology.acme.example/fi/"] }
         $profileExtras
         """.trimIndent()
      )
      return directory
   }

   fun run(projectDirectory: Path, output: Path = projectDirectory.resolve("out"), allowBreaking: Boolean = false, baseline: Path? = null): RdfImportOutcome {
      val profile = RdfImportProfile.load(projectDirectory.resolve("ontology-import.conf"))
      return RdfImportRunner(profile).run(RdfImportOptions(output, baselineReport = baseline, allowBreakingChanges = allowBreaking))
   }

   fun filesUnder(directory: Path): Map<String, ByteArray> = Files.walk(directory).use { paths ->
      paths.filter { it.isRegularFile() }.toList().associate { it.relativeTo(directory).toString() to it.readBytes() }
   }

   describe("N-05 regenerating after an ontology release") {
      it("N-05 the lock file records the name and kind of every declaration") {
         val directory = project(release2026_3)
         run(directory).succeeded shouldBe true
         val lock = NameLock.fromJson(directory.resolve(NameLock.DEFAULT_FILE_NAME).readText())
         lock.packages shouldBe mapOf("acme/ontology-fi" to "2026.3.0")
         lock.lookup(fi("FI_0000522")) shouldBe LockedName(
            fi("FI_0000522"), DeclarationKind.SEMANTIC_TYPE, "acme.fi.DayCountConvention", "acme/ontology-fi", "day count convention"
         )
      }

      it("N-05 a breaking change stops the run, and the report lists every change with a suggested version") {
         val directory = project(release2026_3)
         run(directory)
         directory.resolve("fi.ttl").writeText(release2026_4)

         val outcome = run(directory)
         outcome.succeeded shouldBe false
         outcome.blockedByBreakingChanges shouldBe true
         // The packages from the previous run are left alone
         directory.resolve("out/acme-ontology-fi/src/acme.fi.taxi").readText() shouldContain "LegacyCode"

         val changes = outcome.result.changes!!
         changes.changes.map { it.change to it.key }.shouldContainExactly(
            ChangeKind.ADDED to fi("hasFigi"),
            ChangeKind.DEPRECATED to fi("hasTicker"),
            ChangeKind.LABEL_CHANGED to fi("FI_0000522"),
            ChangeKind.REMOVED to fi("hasLegacyCode")
         )
         changes.suggestedVersions shouldBe mapOf("acme/ontology-fi" to "2027.0.0")
         val report = directory.resolve("out/${RdfImportWriter.REPORT_TEXT_FILE}").readText()
         report shouldContain "REMOVED (breaking)"
         report shouldContain "Suggested version for acme/ontology-fi: 2027.0.0"
      }

      it("N-05 when breaking changes are allowed, names are kept from the lock file and deprecated terms are marked") {
         val directory = project(release2026_3)
         run(directory)
         directory.resolve("fi.ttl").writeText(release2026_4)

         val outcome = run(directory, allowBreaking = true)
         outcome.succeeded shouldBe true
         val source = directory.resolve("out/acme-ontology-fi/src/acme.fi.taxi").readText()
         // The label was reworded, but the name is kept
         source shouldContain "type DayCountConvention"
         source shouldNotContain "DayCountBasis"
         source shouldNotContain "LegacyCode"
         source shouldContain """@lang.taxi.formats.rdf.Deprecated(replacedBy = "https://ontology.acme.example/fi/hasFigi")"""
         outcome.result.document.objectType("acme.fi.Ticker").typeDoc shouldBe "Deprecated. Replaced by https://ontology.acme.example/fi/hasFigi."
         outcome.result.document.objectType("acme.fi.Figi").inheritsFrom.single().qualifiedName shouldBe "acme.fi.InstrumentIdentifier"

         val sources = outcome.writtenFiles.filter { it.toString().endsWith(".taxi") }.map { it.readText() }
         Compiler.forStrings(sources).validate().filter { it.severity == Severity.ERROR }.shouldBeEmpty()
      }

      it("N-05 a class that becomes a different kind of declaration is a breaking change") {
         val ontology = """
            $PREFIXES
            fi:hasTag a owl:DatatypeProperty ; rdfs:range xsd:string .
            fi:Identifier a owl:Class ; rdfs:subClassOf [ a owl:Restriction ; owl:onProperty fi:hasTag ; owl:cardinality 1 ] .
         """.trimIndent()
         val directory = project(ontology)
         run(directory)
         directory.resolve("ontology-import.conf").writeText(
            directory.resolve("ontology-import.conf").readText() + "\ncollapse: [\"https://ontology.acme.example/fi/Identifier\"]"
         )
         val outcome = run(directory)
         outcome.blockedByBreakingChanges shouldBe true
         outcome.result.changes!!.changes.first { it.key == fi("Identifier") }.change shouldBe ChangeKind.KIND_CHANGED
      }

      it("N-05 a new class that wants a datatype property's locked name doesn't rename the property") {
         val directory = project("$PREFIXES\nfi:hasCode a owl:DatatypeProperty ; rdfs:range xsd:string .")
         run(directory).succeeded shouldBe true

         directory.resolve("fi.ttl").writeText("$PREFIXES\nfi:hasCode a owl:DatatypeProperty ; rdfs:range xsd:string .\nfi:Code a owl:Class .")
         val outcome = run(directory)
         outcome.succeeded shouldBe true
         outcome.result.lock.lookup(fi("hasCode"))!!.name shouldBe "acme.fi.Code"
         // Both come from the same module, so the new class is numbered
         outcome.result.lock.lookup(fi("Code"))!!.name shouldBe "acme.fi.Code2"
         outcome.result.changes!!.changes.map { it.change to it.key }.shouldContainExactly(ChangeKind.ADDED to fi("Code"))
         outcome.result.shouldCompileWithoutErrors()
      }

      describe("N-05 a term a clash moved into its module's namespace") {
         val contracts = "https://ontology.acme.example/fi/contracts/"
         val loans = "https://ontology.acme.example/fi/loans/"
         val contractsParty = contracts + "Party"
         val loansParty = loans + "Party"
         val bothParties = "$PREFIXES\n<${contractsParty}> a owl:Class .\n<${loansParty}> a owl:Class ."

         /**
          * Imports both `Party` classes, which clash, so each moves into its module's namespace under `acme.fi`.
          */
         fun importedClash(): Path {
            val directory = project(
               bothParties,
               """
               namespaces { "$contracts": "acme.fi", "$loans": "acme.fi" }
               packages { "acme/ontology-fi": ["https://ontology.acme.example/fi/", "$contracts", "$loans"] }
               """.trimIndent()
            )
            val outcome = run(directory)
            outcome.succeeded shouldBe true
            outcome.result.lock.lookup(contractsParty)!!.name shouldBe "acme.fi.contracts.Party"
            outcome.result.lock.lookup(loansParty)!!.name shouldBe "acme.fi.loans.Party"
            return directory
         }

         it("N-05 keeps its name once the term it clashed with is removed") {
            val directory = importedClash()
            directory.resolve("fi.ttl").writeText("$PREFIXES\n<${contractsParty}> a owl:Class .")
            val outcome = run(directory, allowBreaking = true)
            outcome.succeeded shouldBe true
            outcome.result.lock.lookup(contractsParty)!!.name shouldBe "acme.fi.contracts.Party"
            outcome.result.shouldCompileWithoutErrors()
         }

         it("N-05 keeps its name while the clash remains") {
            val directory = importedClash()
            val outcome = run(directory)
            outcome.succeeded shouldBe true
            outcome.result.lock.lookup(contractsParty)!!.name shouldBe "acme.fi.contracts.Party"
            outcome.result.lock.lookup(loansParty)!!.name shouldBe "acme.fi.loans.Party"
            outcome.result.changes!!.changes.shouldBeEmpty()
         }

         it("N-05 follows the profile when it maps the term to a different namespace") {
            val directory = importedClash()
            directory.resolve("ontology-import.conf").writeText(
               directory.resolve("ontology-import.conf").readText() + "\nnamespaces { \"$loans\": \"acme.loans\" }"
            )
            val outcome = run(directory, allowBreaking = true)
            outcome.succeeded shouldBe true
            outcome.result.lock.lookup(loansParty)!!.name shouldBe "acme.loans.Party"
            // The other term no longer clashes, but keeps its name
            outcome.result.lock.lookup(contractsParty)!!.name shouldBe "acme.fi.contracts.Party"
            outcome.result.shouldCompileWithoutErrors()
         }

         it("N-05 doesn't stop a new term taking the name it would have had without the clash") {
            val directory = importedClash()
            directory.resolve("fi.ttl").writeText("$PREFIXES\n<${contractsParty}> a owl:Class .\nfi:Party a owl:Class .")
            val outcome = run(directory, allowBreaking = true)
            outcome.succeeded shouldBe true
            outcome.result.lock.lookup(contractsParty)!!.name shouldBe "acme.fi.contracts.Party"
            outcome.result.lock.lookup(fi("Party"))!!.name shouldBe "acme.fi.Party"
            outcome.result.shouldCompileWithoutErrors()
         }
      }

      it("N-05 the same ontology, profile and lock file give byte-identical output") {
         val directory = project(release2026_3)
         val first = directory.resolve("first")
         val second = directory.resolve("second")
         val third = directory.resolve("third")
         run(directory, first)
         val lockAfterFirst = directory.resolve(NameLock.DEFAULT_FILE_NAME).readText()
         run(directory, second)
         run(directory, third)

         directory.resolve(NameLock.DEFAULT_FILE_NAME).readText() shouldBe lockAfterFirst
         val secondFiles = filesUnder(second)
         val thirdFiles = filesUnder(third)
         secondFiles.keys shouldBe thirdFiles.keys
         secondFiles.forEach { (file, bytes) -> String(bytes) shouldBe String(thirdFiles.getValue(file)) }
         // The first run had no lock file, so only its report differs (it has no change summary)
         filesUnder(first).filterKeys { !it.startsWith("import-report") }.mapValues { String(it.value) } shouldBe
            secondFiles.filterKeys { !it.startsWith("import-report") }.mapValues { String(it.value) }
      }

      it("N-04 a run fails when more lines need a decision than in the baseline report") {
         val directory = project(release2026_3)
         run(directory)
         val baseline = directory.resolve("baseline.json")
         Files.copy(directory.resolve("out/${RdfImportWriter.REPORT_JSON_FILE}"), baseline)
         directory.resolve("fi.ttl").writeText(release2026_3 + "\nfi:Bond a owl:Class ; rdfs:subClassOf fi:DebtInstrument .")

         val outcome = run(directory, baseline = baseline)
         outcome.succeeded shouldBe false
         outcome.needsDecision!!.increasedCodes.keys shouldBe setOf(ReportCode.UNDECLARED_TERM)
         outcome.problems.single() shouldContain "UNDECLARED_TERM: 0 -> 1"
      }

      it("N-04 the baseline report can be the report in the output directory, which the run then replaces") {
         val directory = project(release2026_3)
         run(directory)
         directory.resolve("fi.ttl").writeText(release2026_3 + "\nfi:Bond a owl:Class ; rdfs:subClassOf fi:DebtInstrument .")

         val outcome = run(directory, baseline = directory.resolve("out/${RdfImportWriter.REPORT_JSON_FILE}"))
         outcome.succeeded shouldBe false
         outcome.needsDecision!!.increasedCodes.keys shouldBe setOf(ReportCode.UNDECLARED_TERM)
      }

      it("N-05 a package the ontology no longer has is removed from the output, and other directories are left alone") {
         val twoModules = """
            $PREFIXES
            <https://ontology.acme.example/fi/> a owl:Ontology .
            fi:Bond a owl:Class .
            <https://ontology.acme.example/party/> a owl:Ontology .
            party:LegalEntity a owl:Class .
         """.trimIndent()
         val packages = """packages { "acme/ontology-fi": ["https://ontology.acme.example/fi/"], "acme/ontology-party": ["https://ontology.acme.example/party/"] }"""
         val directory = project(twoModules, packages)
         run(directory).succeeded shouldBe true
         directory.resolve("out/acme-ontology-party/taxi.conf").exists() shouldBe true
         Files.createDirectories(directory.resolve("out/hand-written"))
         directory.resolve("out/hand-written/notes.txt").writeText("keep me")

         directory.resolve("fi.ttl").writeText(release2026_3)
         run(directory, allowBreaking = true).succeeded shouldBe true
         directory.resolve("out/acme-ontology-party").exists() shouldBe false
         directory.resolve("out/acme-ontology-fi/taxi.conf").exists() shouldBe true
         directory.resolve("out/hand-written/notes.txt").readText() shouldBe "keep me"
      }
   }
})
