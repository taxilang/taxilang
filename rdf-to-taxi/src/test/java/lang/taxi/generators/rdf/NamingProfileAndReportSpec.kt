package lang.taxi.generators.rdf

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText

/**
 * Naming, the profile file, and the import report.
 * Test names start with the spec ID from rdf-to-taxi-by-example.
 */
class NamingProfileAndReportSpec : DescribeSpec({

   describe("N-01 names are derived from the IRI, then the label") {
      it("N-01 a profile override always wins") {
         val result = importTurtle(
            """
            fi:FI_0000417 a owl:DatatypeProperty ; rdfs:label "has coupon"@en ; rdfs:range xsd:decimal .
            """,
            acmeProfile.copy(names = mapOf(fi("FI_0000417") to "CouponRate"))
         )
         result shouldGenerate """
            [[ has coupon ]]
            @Iri("https://ontology.acme.example/fi/FI_0000417")
            type CouponRate inherits Decimal
         """
      }

      it("N-01 classes use the local name with an upper case first letter, and datatype properties drop a leading has") {
         importTurtle(
            """
            fi:bond a owl:Class .
            fi:hasMaturityDate a owl:DatatypeProperty ; rdfs:range xsd:date .
            fi:isin a owl:DatatypeProperty ; rdfs:range xsd:string .
            fi:isCallable a owl:DatatypeProperty ; rdfs:range xsd:boolean .
            fi:hash a owl:DatatypeProperty ; rdfs:range xsd:string .
            """
         ) shouldGenerate """
            @Iri("https://ontology.acme.example/fi/bond")
            concept Bond {}
            @Iri("https://ontology.acme.example/fi/hasMaturityDate")
            type MaturityDate inherits Date
            @Iri("https://ontology.acme.example/fi/isin")
            type Isin inherits String
            @Iri("https://ontology.acme.example/fi/isCallable")
            type IsCallable inherits Boolean
            @Iri("https://ontology.acme.example/fi/hash")
            type Hash inherits String
         """
      }

      it("N-01 relationships keep the local name unchanged") {
         importTurtle(
            """
            fi:Bond a owl:Class .
            fi:isGuaranteedBy a owl:ObjectProperty ; rdfs:domain fi:Bond ; rdfs:range fi:Bond .
            """
         ).document.relationships.single().qualifiedName shouldBe "acme.fi.isGuaranteedBy"
      }

      it("N-01 an opaque local name is replaced by a name built from the label, and reported") {
         val result = importTurtle(
            """
            fi:FI_0000522 a owl:DatatypeProperty ; rdfs:label "day count convention"@en ; rdfs:range xsd:string .
            fi:FI_0000523 a owl:DatatypeProperty ; rdfs:label "has day-count basis"@en ; rdfs:range xsd:string .
            """
         )
         result shouldGenerate """
            [[ day count convention ]]
            @Iri("https://ontology.acme.example/fi/FI_0000522")
            type DayCountConvention inherits String
            [[ has day-count basis ]]
            @Iri("https://ontology.acme.example/fi/FI_0000523")
            type DayCountBasis inherits String
         """
         result.reported(ReportCode.NAME_FROM_LABEL).shouldContainExactly(listOf(fi("FI_0000522")), listOf(fi("FI_0000523")))
      }

      it("N-01 an opaque local name with no label is kept, and reported") {
         val result = importTurtle("fi:FI_0000900 a owl:Class .")
         result shouldGenerate """
            @Iri("https://ontology.acme.example/fi/FI_0000900")
            concept FI_0000900 {}
         """
         result.reported(ReportCode.NAME_OPAQUE).shouldContainExactly(listOf(listOf(fi("FI_0000900"))))
      }

      it("N-01 a name that is a Taxi keyword or built-in type gets a _ suffix, and is reported") {
         val result = importTurtle(
            """
            fi:Bond a owl:Class .
            fi:hasString a owl:DatatypeProperty ; rdfs:range xsd:string .
            fi:type a owl:ObjectProperty ; rdfs:domain fi:Bond ; rdfs:range fi:Bond .
            """
         )
         result shouldGenerate """
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond {}
            @Iri("https://ontology.acme.example/fi/hasString")
            type String_ inherits String
            @Iri("https://ontology.acme.example/fi/type")
            relationship type_: Bond -> Bond[]
         """
         result.reported(ReportCode.NAME_RESERVED).shouldContainExactly(listOf(fi("hasString")), listOf(fi("type")))
      }

      it("N-01 characters that can't appear in a Taxi name become _") {
         importTurtle("<https://ontology.acme.example/fi/Bond-Issuer.v2> a owl:Class .")
            .document.types.single().qualifiedName shouldBe "acme.fi.Bond_Issuer_v2"
      }
   }

   describe("N-02 two terms that want the same name") {
      it("N-02 when a class and a datatype property want the same name, the class keeps it and the type gets a Value suffix") {
         val result = importTurtle(
            """
            fi:Isin a owl:Class .
            fi:hasIsin a owl:DatatypeProperty ; rdfs:range xsd:string .
            """
         )
         result shouldGenerate """
            @Iri("https://ontology.acme.example/fi/Isin")
            concept Isin {}
            @Iri("https://ontology.acme.example/fi/hasIsin")
            type IsinValue inherits String
         """
         result.report.entries(ReportCode.NAME_COLLISION).single().let { entry ->
            entry.iris shouldBe listOf(fi("Isin"), fi("hasIsin"))
            entry.taxiNames shouldBe listOf("acme.fi.Isin", "acme.fi.IsinValue")
         }
      }

      it("N-02 two terms from different modules that want the same name each move into a namespace named after their module, and are reported") {
         val result = importTurtle(
            """
            fi:Bond a owl:Class .
            party:Bond a owl:Class .
            fi:hasIssuer a owl:ObjectProperty ; rdfs:domain fi:Bond ; rdfs:range party:Bond .
            party:hasIssuer a owl:ObjectProperty ; rdfs:domain party:Bond ; rdfs:range fi:Bond .
            """,
            acmeProfile.copy(namespaces = acmeProfile.namespaces + ("https://ontology.acme.example/party/" to "acme.fi"))
         )
         result.shouldCompileWithoutErrors()
         result.document.types.map { it.qualifiedName }.toSet() shouldBe setOf("acme.fi.fi.Bond", "acme.fi.party.Bond")
         result.document.relationships.map { "${it.qualifiedName}: ${it.source?.qualifiedName} -> ${it.declaredTarget?.type?.qualifiedName}" }
            .toSet() shouldBe setOf(
               "acme.fi.fi.hasIssuer: acme.fi.fi.Bond -> acme.fi.party.Bond",
               "acme.fi.party.hasIssuer: acme.fi.party.Bond -> acme.fi.fi.Bond"
            )
         result.report.entries(ReportCode.NAME_COLLISION).map { it.iris to it.taxiNames }.shouldContainExactly(
            listOf(fi("Bond"), "https://ontology.acme.example/party/Bond") to listOf("acme.fi.fi.Bond", "acme.fi.party.Bond"),
            listOf(fi("hasIssuer"), "https://ontology.acme.example/party/hasIssuer") to listOf("acme.fi.fi.hasIssuer", "acme.fi.party.hasIssuer")
         )
      }

      it("N-02 two terms from the same module that want the same name are numbered") {
         val result = importTurtle(
            """
            fi:Bond a owl:Class .
            <https://ontology.acme.example/fi/bond> a owl:Class .
            """,
            acmeProfile.copy(names = mapOf(fi("bond") to "Bond"))
         )
         result.shouldCompileWithoutErrors()
         result.document.types.map { it.qualifiedName }.toSet() shouldBe setOf("acme.fi.Bond", "acme.fi.Bond2")
         result.report.entries(ReportCode.NAME_COLLISION).first().taxiNames shouldBe listOf("acme.fi.Bond", "acme.fi.Bond2")
      }

      it("N-02 a relationship that clashes with a type from the same module is numbered") {
         val result = importTurtle(
            """
            fi:Bond a owl:Class .
            fi:Bond_ a owl:ObjectProperty ; rdfs:domain fi:Bond ; rdfs:range fi:Bond .
            """,
            acmeProfile.copy(names = mapOf(fi("Bond_") to "Bond"))
         )
         result.shouldCompileWithoutErrors()
         result.document.relationships.single().qualifiedName shouldBe "acme.fi.Bond2"
      }

      // Found importing QUDT, whose qudt:EnumeratedValue inherits dtype:EnumeratedValue
      it("N-02 a term the profile doesn't map can share a name with a mapped term, as it's written in a namespace of its own") {
         val result = importTurtle(
            """
            fi:Instrument a owl:Class ; rdfs:subClassOf <https://other.example/dtype#Instrument> .
            <https://other.example/dtype#Instrument> a owl:Class .
            """
         )
         result.shouldCompileWithoutErrors()
         // With no owl:Ontology, every term belongs to one ontology, called ontology
         result.document.concept("acme.fi.Instrument").inheritsFrom.map { it.qualifiedName } shouldBe listOf("ontology.dtype.Instrument")
         result.report.entries(ReportCode.NAME_COLLISION).shouldBeEmpty()
      }
   }

   describe("N-03 the profile file") {
      it("N-03 reads the language, namespaces, names, opaque name pattern and cardinality switch from HOCON") {
         val profile = RdfImportProfile.parse(
            """
            source {
               language: "fr"
            }
            namespaces {
               "https://ontology.acme.example/fi/":    "acme.fi"
               "https://ontology.acme.example/party/": "acme.party"
            }
            names {
               "https://ontology.acme.example/fi/FI_0000417": "CouponRate"
            }
            opaqueLocalName: "^FI[0-9]+$"
            unstatedCardinality: "optional"
            """.trimIndent()
         )
         profile.source shouldBe SourceSettings(language = "fr")
         profile.namespaces shouldBe mapOf(
            "https://ontology.acme.example/fi/" to "acme.fi",
            "https://ontology.acme.example/party/" to "acme.party"
         )
         profile.names shouldBe mapOf("https://ontology.acme.example/fi/FI_0000417" to "CouponRate")
         profile.opaqueLocalName shouldBe "^FI[0-9]+$"
         profile.unstatedCardinality shouldBe UnstatedCardinality.OPTIONAL
      }

      it("N-03 refuses lockFile, as the lock file is always beside the profile") {
         shouldThrow<RdfImportException> { RdfImportProfile.parse("lockFile: \"names.lock.json\"") }
            .message shouldBe "lockFile isn't a setting. The lock file is always ontology-import.lock.json, in the same " +
            "directory as the profile. Remove lockFile from the profile, and move the lock file there if it's somewhere else."
      }

      it("N-03 doesn't resolve a setting from an environment variable or a system property") {
         val variable = System.getenv().keys.first { it.matches(Regex("[A-Z_]+")) }
         shouldThrow<RdfImportException> { RdfImportProfile.parse("defaultNamespace: \${$variable}") }
            .message shouldContain "Can't read the import profile"
         shouldThrow<RdfImportException> { RdfImportProfile.parse("defaultNamespace: \${user.home}") }
         // A setting can still refer to another in the profile
         RdfImportProfile.parse("ns: \"acme\"\ndefaultNamespace: \${ns}").defaultNamespace shouldBe "acme"
      }

      it("N-03 refuses to include other files or URLs") {
         val other = Files.createTempFile("other", ".conf")
         other.writeText("defaultNamespace: included")
         listOf("include file(\"$other\")", "include \"$other\"", "include url(\"${other.toUri()}\")", "include classpath(\"reference.conf\")")
            .forEach { include ->
               shouldThrow<RdfImportException> { RdfImportProfile.parse(include) }
                  .message shouldContain "can't include other files or URLs"
            }
      }

      it("N-03 everything has a default") {
         RdfImportProfile.parse("") shouldBe RdfImportProfile()
      }

      it("N-03 a namespace reserved for Taxi's own declarations is rejected, as nothing written into it would be kept") {
         shouldThrow<RdfImportException> { RdfImportProfile.parse("defaultNamespace: \"lang.taxi.example\"") }
            .message shouldContain "Can't import into lang.taxi.example"
         shouldThrow<RdfImportException> {
            acmeProfile.copy(namespaces = mapOf(FI to "taxi.stdlib.fi"))
         }.message shouldContain "Can't import into taxi.stdlib.fi"
      }

      it("N-03 a setting with a value the importer doesn't understand is an import error") {
         shouldThrow<RdfImportException> { RdfImportProfile.parse("unstatedCardinality: \"single\"") }
            .message shouldContain "unstatedCardinality must be one of many, optional"
         shouldThrow<RdfImportException> { RdfImportProfile.parse("allowBreakingChanges: \"perhaps\"") }
            .message shouldContain "allowBreakingChanges"
      }

      it("N-03 the longest matching namespace IRI wins") {
         val profile = RdfImportProfile(
            namespaces = mapOf(
               "https://ontology.acme.example/" to "acme",
               "https://ontology.acme.example/fi/" to "acme.fi"
            ),
            defaultNamespace = "imported"
         )
         profile.namespaceFor(fi("Bond")) shouldBe "acme.fi"
         profile.namespaceFor("https://ontology.acme.example/party/LegalEntity") shouldBe "acme"
         profile.namespaceFor("https://example.com/Thing") shouldBe null
      }

   }

   describe("N-04 the import report") {
      val result = importTurtle(
         """
         fi:FinancialInstrument a owl:Class .
         fi:LegalEntity a owl:Class .
         fi:ConvertibleBond a owl:Class ; rdfs:subClassOf fi:FinancialInstrument , fi:EquityLinkedInstrument .
         fi:hasIsin a owl:DatatypeProperty ; rdfs:range xsd:string ; rdfs:domain fi:FinancialInstrument .
         fi:hasParty a owl:ObjectProperty ; rdfs:range fi:LegalEntity .
         fi:hasIssuer a owl:ObjectProperty ; rdfs:subPropertyOf fi:hasParty ; rdfs:domain fi:FinancialInstrument .
         fi:isIssuerOf a owl:ObjectProperty ; owl:inverseOf fi:hasIssuer .
         """
      )

      it("N-04 every line sits in one bucket, and carries the IRIs behind it") {
         result.shouldCompileWithoutErrors()
         result.report.entries(ReportCode.CONCEPT).size shouldBe 4
         result.report.entries(ReportCode.SEMANTIC_TYPE).size shouldBe 1
         // hasParty has no domain, and no class uses it, so it's written with no source, and reported
         result.report.entries(ReportCode.RELATIONSHIP).size shouldBe 3
         result.report.entries(ReportCode.CONCEPT_MEMBER).size shouldBe 1
         result.reported(ReportCode.OBJECT_SUBPROPERTY_DROPPED).shouldContainExactly(listOf(listOf(fi("hasIssuer"), fi("hasParty"))))
         result.reported(ReportCode.INVERSE_DROPPED).shouldContainExactly(listOf(listOf(fi("hasIssuer"), fi("isIssuerOf"))))
         result.reported(ReportCode.DOMAIN_MISSING).shouldContainExactly(listOf(listOf(fi("hasParty"))))
         result.reported(ReportCode.UNDECLARED_TERM).shouldContainExactly(listOf(listOf(fi("EquityLinkedInstrument"))))
         result.report.entries.forEach { entry -> entry.bucket shouldBe entry.code.bucket }
      }

      it("N-04 a line reads as one line of text: its code and what it means, the IRIs behind it, and the names they got") {
         result.report.entries(ReportCode.UNDECLARED_TERM).single().toText() shouldBe
            "UNDECLARED_TERM: Referenced, but not declared in the loaded files. https://ontology.acme.example/fi/EquityLinkedInstrument " +
            "(referenced by https://ontology.acme.example/fi/ConvertibleBond, emitted as an empty concept)"
      }

      it("N-04 lines that need a decision are also logged as warnings") {
         result.code.warningCount shouldBe result.report.entries(ReportBucket.NEEDS_DECISION).size
      }
   }
})
