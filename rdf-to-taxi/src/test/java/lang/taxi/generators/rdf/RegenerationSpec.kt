package lang.taxi.generators.rdf

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

/**
 * Converting a new release of an ontology: the lock file, deprecation and the changes since the last release.
 * Test names start with the spec ID from rdf-to-taxi-by-example.
 */
class RegenerationSpec : DescribeSpec({
   val release2026_3 = """
      <https://ontology.acme.example/fi/> a owl:Ontology ; owl:versionInfo "2026.3" .
      fi:FI_0000522 a owl:DatatypeProperty ; rdfs:label "day count convention"@en ; rdfs:range xsd:string .
      fi:hasTicker a owl:DatatypeProperty ; rdfs:range xsd:string .
      fi:hasLegacyCode a owl:DatatypeProperty ; rdfs:range xsd:string .
      fi:hasInstrumentIdentifier a owl:DatatypeProperty ; rdfs:range xsd:string .
   """

   val release2026_4 = """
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
   """

   fun convert(turtle: String, lock: NameLock? = null, profile: RdfImportProfile = acmeProfile): RdfImportResult =
      RdfTaxiGenerator(profile, previousLock = lock).generate(PREFIXES + turtle.trimIndent())

   describe("N-05 converting a new release of an ontology") {
      it("N-05 the lock file records the name and kind of every declaration, and reads back the same") {
         val lock = convert(release2026_3).lock
         lock.lookup(fi("FI_0000522")) shouldBe LockedName(
            fi("FI_0000522"), DeclarationKind.SEMANTIC_TYPE, "acme.fi.DayCountConvention", "day count convention"
         )
         NameLock.fromJson(lock.toJson()) shouldBe lock
      }

      it("N-05 a lock file written by an older version, with fields this one doesn't know, is still read") {
         val lock = NameLock.fromJson(
            """
            {
              "packages" : { "acme/ontology-fi" : "2026.3.0" },
              "names" : [ {
                "key" : "${fi("hasTicker")}",
                "kind" : "SEMANTIC_TYPE",
                "name" : "acme.fi.Ticker",
                "packageName" : "acme/ontology-fi"
              } ]
            }
            """.trimIndent()
         )
         lock.lookup(fi("hasTicker"))!!.name shouldBe "acme.fi.Ticker"
      }

      it("N-05 every change since the last release is listed, and a removed term is a breaking change") {
         val changes = convert(release2026_4, convert(release2026_3).lock).changes!!
         changes.changes.map { it.change to it.key }.shouldContainExactly(
            ChangeKind.ADDED to fi("hasFigi"),
            ChangeKind.DEPRECATED to fi("hasTicker"),
            ChangeKind.LABEL_CHANGED to fi("FI_0000522"),
            ChangeKind.REMOVED to fi("hasLegacyCode")
         )
         changes.breaking shouldBe true
      }

      it("N-05 names are kept from the lock file, and deprecated terms are marked") {
         val result = convert(release2026_4, convert(release2026_3).lock)
         result.shouldCompileWithoutErrors()
         val source = result.taxi.joinToString("\n")
         // The label was reworded, but the name is kept
         source shouldContain "type DayCountConvention"
         source shouldNotContain "DayCountBasis"
         source shouldNotContain "LegacyCode"
         source shouldContain """@lang.taxi.formats.rdf.Deprecated(replacedBy = "https://ontology.acme.example/fi/hasFigi")"""
         result.document.objectType("acme.fi.Ticker").typeDoc shouldBe "Deprecated. Replaced by https://ontology.acme.example/fi/hasFigi."
         result.document.objectType("acme.fi.Figi").inheritsFrom.single().qualifiedName shouldBe "acme.fi.InstrumentIdentifier"
      }

      it("N-05 a class that becomes a different kind of declaration is a breaking change") {
         val ontology = """
            fi:hasTag a owl:DatatypeProperty ; rdfs:range xsd:string .
            fi:Identifier a owl:Class ; rdfs:subClassOf [ a owl:Restriction ; owl:onProperty fi:hasTag ; owl:cardinality 1 ] .
         """
         val lock = convert(ontology).lock
         val changes = convert(ontology, lock, acmeProfile.copy(collapse = listOf(fi("Identifier")))).changes!!
         changes.breaking shouldBe true
         changes.changes.first { it.key == fi("Identifier") }.change shouldBe ChangeKind.KIND_CHANGED
      }

      it("N-05 a new class that wants a datatype property's locked name doesn't rename the property") {
         val lock = convert("fi:hasCode a owl:DatatypeProperty ; rdfs:range xsd:string .").lock

         val result = convert("fi:hasCode a owl:DatatypeProperty ; rdfs:range xsd:string .\nfi:Code a owl:Class .", lock)
         result.lock.lookup(fi("hasCode"))!!.name shouldBe "acme.fi.Code"
         // Both come from the same module, so the new class is numbered
         result.lock.lookup(fi("Code"))!!.name shouldBe "acme.fi.Code2"
         result.changes!!.changes.map { it.change to it.key }.shouldContainExactly(ChangeKind.ADDED to fi("Code"))
         result.changes!!.breaking shouldBe false
         result.shouldCompileWithoutErrors()
      }

      describe("N-05 a term a clash moved into its module's namespace") {
         val contracts = "https://ontology.acme.example/fi/contracts/"
         val loans = "https://ontology.acme.example/fi/loans/"
         val contractsParty = contracts + "Party"
         val loansParty = loans + "Party"
         val bothParties = "<${contractsParty}> a owl:Class .\n<${loansParty}> a owl:Class ."
         val profile = acmeProfile.copy(namespaces = acmeProfile.namespaces + (contracts to "acme.fi") + (loans to "acme.fi"))

         /**
          * The lock from converting both `Party` classes, which clash, so each moves into its module's namespace under `acme.fi`.
          */
         fun lockFromClash(): NameLock {
            val lock = convert(bothParties, profile = profile).lock
            lock.lookup(contractsParty)!!.name shouldBe "acme.fi.contracts.Party"
            lock.lookup(loansParty)!!.name shouldBe "acme.fi.loans.Party"
            return lock
         }

         it("N-05 keeps its name once the term it clashed with is removed") {
            val result = convert("<${contractsParty}> a owl:Class .", lockFromClash(), profile)
            result.lock.lookup(contractsParty)!!.name shouldBe "acme.fi.contracts.Party"
            result.shouldCompileWithoutErrors()
         }

         it("N-05 keeps its name while the clash remains") {
            val result = convert(bothParties, lockFromClash(), profile)
            result.lock.lookup(contractsParty)!!.name shouldBe "acme.fi.contracts.Party"
            result.lock.lookup(loansParty)!!.name shouldBe "acme.fi.loans.Party"
            result.changes!!.changes.shouldBeEmpty()
         }

         it("N-05 follows the profile when it maps the term to a different namespace") {
            val remapped = profile.copy(namespaces = profile.namespaces + (loans to "acme.loans"))
            val result = convert(bothParties, lockFromClash(), remapped)
            result.lock.lookup(loansParty)!!.name shouldBe "acme.loans.Party"
            // The other term no longer clashes, but keeps its name
            result.lock.lookup(contractsParty)!!.name shouldBe "acme.fi.contracts.Party"
            result.shouldCompileWithoutErrors()
         }

         it("N-05 doesn't stop a new term taking the name it would have had without the clash") {
            val result = convert("<${contractsParty}> a owl:Class .\nfi:Party a owl:Class .", lockFromClash(), profile)
            result.lock.lookup(contractsParty)!!.name shouldBe "acme.fi.contracts.Party"
            result.lock.lookup(fi("Party"))!!.name shouldBe "acme.fi.Party"
            result.shouldCompileWithoutErrors()
         }
      }

      it("N-05 the same ontology, profile and lock file give the same Taxi and the same lock file") {
         val first = convert(release2026_3)
         val second = convert(release2026_3, first.lock)
         val third = convert(release2026_3, second.lock)

         second.lock.toJson() shouldBe first.lock.toJson()
         third.taxi shouldBe second.taxi
         second.taxi shouldBe first.taxi
         second.changes!!.changes shouldBe emptyList()
      }
   }
})
