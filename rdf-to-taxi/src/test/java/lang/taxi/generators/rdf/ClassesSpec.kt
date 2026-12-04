package lang.taxi.generators.rdf

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldEndWith
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import org.eclipse.rdf4j.rio.RDFFormat
import java.nio.file.Files
import kotlin.io.path.writeText

/**
 * Classes become concepts.  Test names start with the spec ID from rdf-to-taxi-by-example.
 */
class ClassesSpec : DescribeSpec({

   describe("C-01 a class becomes a concept") {
      it("C-01 a named class becomes a concept carrying its full IRI") {
         importTurtle("fi:Bond a owl:Class .") shouldGenerate """
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond {}
         """
      }

      it("C-01 rdfs:Class is imported the same way as owl:Class") {
         importTurtle("fi:Bond a rdfs:Class .") shouldGenerate """
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond {}
         """
      }

      it("C-01 anonymous classes never produce a declaration of their own") {
         val result = importTurtle(
            """
            fi:Bond a owl:Class ;
               rdfs:subClassOf [ owl:unionOf ( fi:Bond ) ] .
            """
         )
         result shouldGenerate """
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond {}
         """
         result.reported(ReportCode.UNSUPPORTED_CLASS_EXPRESSION).shouldContainExactly(listOf(listOf(fi("Bond"))))
      }

      it("C-01 the concept is written with the full IRI, and an empty body") {
         val taxi = importTurtle("fi:Bond a owl:Class .").taxi.joinToString("\n")
         taxi.shouldContain("""@lang.taxi.formats.rdf.Iri(value = "https://ontology.acme.example/fi/Bond")""")
         taxi.shouldContain("concept Bond {")
      }
   }

   describe("C-02 labels and definitions become docs") {
      val bond = """
         fi:Bond a owl:Class ;
             rdfs:label "bond"@en ;
             skos:definition "A tradable debt instrument issued by a legal entity."@en ;
             skos:altLabel "fixed income security"@en ;
             rdfs:label "obligation"@fr .
      """

      it("C-02 label, definition and alternative labels become the doc block, separated by blank lines") {
         val result = importTurtle(bond)
         result shouldGenerate """
            [[
            bond

            A tradable debt instrument issued by a legal entity.

            Also known as: fixed income security
            ]]
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond {}
         """
         result.document.concept("acme.fi.Bond").typeDoc shouldBe
            "bond\n\nA tradable debt instrument issued by a legal entity.\n\nAlso known as: fixed income security"
      }

      it("C-02 text in other languages is left out") {
         val taxi = importTurtle(bond).taxi.joinToString("\n")
         taxi.contains("obligation") shouldBe false
      }

      it("C-02 untagged text counts as the profile's language, and the language can be changed") {
         val turtle = """
            fi:Bond a owl:Class ;
                rdfs:label "bond" ;
                rdfs:label "obligation"@fr ;
                rdfs:comment "Une obligation."@fr .
         """
         importTurtle(turtle).document.concept("acme.fi.Bond").typeDoc shouldBe "bond"
         importTurtle(turtle, acmeProfile.copy(source = SourceSettings(language = "fr")))
            .document.concept("acme.fi.Bond").typeDoc shouldBe "obligation\n\nUne obligation."
      }

      it("C-02 rdfs:comment is used when there is no skos:definition") {
         importTurtle(
            """
            fi:Bond a owl:Class ;
                rdfs:label "bond"@en ;
                rdfs:comment "A debt instrument."@en .
            """
         ) shouldGenerate """
            [[
            bond

            A debt instrument.
            ]]
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond {}
         """
      }

      it("C-02 the same rule applies to semantic types and relationships") {
         val result = importTurtle(
            """
            fi:Bond a owl:Class .
            fi:hasIsin a owl:DatatypeProperty ;
                rdfs:range xsd:string ;
                rdfs:label "has ISIN"@en ;
                skos:definition "The ISIN of an instrument."@en .
            fi:hasGuarantor a owl:ObjectProperty ;
                rdfs:domain fi:Bond ; rdfs:range fi:Bond ;
                rdfs:label "has guarantor"@en .
            """
         )
         result.document.objectType("acme.fi.Isin").typeDoc shouldBe "has ISIN\n\nThe ISIN of an instrument."
         result.document.relationship("acme.fi.hasGuarantor").typeDoc shouldBe "has guarantor"
      }

      it("C-02 a run of closing brackets in a label can't end the doc block") {
         val result = importTurtle(
            """
            fi:Bond a owl:Class ; rdfs:label "A]]]B"@en .
            """
         )
         result.shouldCompileWithoutErrors()
         result.document.concept("acme.fi.Bond").typeDoc shouldBe "A] ] ]B"
      }

      it("C-02 owl:deprecated written as 1 marks the term deprecated, as true does") {
         val result = importTurtle(
            """
            fi:Bond a owl:Class ; owl:deprecated "1"^^xsd:boolean .
            fi:Loan a owl:Class ; owl:deprecated "0"^^xsd:boolean .
            """
         )
         result.shouldCompileWithoutErrors()
         result.reported(ReportCode.DEPRECATED).shouldContainExactly(listOf(listOf(fi("Bond"))))
      }
   }

   describe("C-03 subclasses become inheritance") {
      val hierarchy = """
         fi:FinancialInstrument a owl:Class .

         fi:DebtInstrument a owl:Class ;
             rdfs:subClassOf fi:FinancialInstrument .

         fi:Bond a owl:Class ;
             rdfs:subClassOf fi:DebtInstrument .

         fi:ConvertibleBond a owl:Class ;
             rdfs:subClassOf fi:EquityLinkedInstrument , fi:Bond .
      """

      it("C-03 several parents become a comma-separated inherits list, in IRI order") {
         importTurtle(hierarchy) shouldGenerate """
            @Iri("https://ontology.acme.example/fi/FinancialInstrument")
            concept FinancialInstrument {}

            @Iri("https://ontology.acme.example/fi/DebtInstrument")
            concept DebtInstrument inherits FinancialInstrument {}

            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond inherits DebtInstrument {}

            @Iri("https://ontology.acme.example/fi/ConvertibleBond")
            concept ConvertibleBond inherits Bond, EquityLinkedInstrument {}

            @Iri("https://ontology.acme.example/fi/EquityLinkedInstrument")
            concept EquityLinkedInstrument {}
         """
      }

      it("C-03 a parent that is referenced but never declared is emitted as an empty concept and reported") {
         val result = importTurtle(hierarchy)
         result.reported(ReportCode.UNDECLARED_TERM).shouldContainExactly(listOf(listOf(fi("EquityLinkedInstrument"))))
         result.report.entries(ReportCode.UNDECLARED_TERM).single().bucket shouldBe ReportBucket.NEEDS_DECISION
      }

      it("C-03 there is no generated root: rdfs:subClassOf owl:Thing is ignored") {
         val result = importTurtle(
            """
            fi:FinancialInstrument a owl:Class ; rdfs:subClassOf owl:Thing .
            """
         )
         result shouldGenerate """
            @Iri("https://ontology.acme.example/fi/FinancialInstrument")
            concept FinancialInstrument {}
         """
         result.document.types.none { it.qualifiedName.endsWith("Thing") } shouldBe true
         result.reported(ReportCode.UNDECLARED_TERM).shouldBeEmpty()
      }

      it("C-03 a parent that is already inherited through another parent is left out, as in a reasoned ontology") {
         val result = importTurtle(
            """
            fi:FinancialInstrument a owl:Class .
            fi:DebtInstrument a owl:Class ; rdfs:subClassOf fi:FinancialInstrument .
            fi:Bond a owl:Class ; rdfs:subClassOf fi:Bond, fi:DebtInstrument, fi:FinancialInstrument, owl:Thing .
            """
         )
         result shouldGenerate """
            @Iri("https://ontology.acme.example/fi/FinancialInstrument")
            concept FinancialInstrument {}
            @Iri("https://ontology.acme.example/fi/DebtInstrument")
            concept DebtInstrument inherits FinancialInstrument {}
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond inherits DebtInstrument {}
         """
         result.reported(ReportCode.REDUNDANT_SUPERCLASS).shouldContainExactly(listOf(listOf(fi("Bond"), fi("FinancialInstrument"))))
      }

      it("C-03 an anonymous parent that contains itself is read once, and reported") {
         val result = importTurtle(
            """
            fi:DebtInstrument a owl:Class .
            fi:Bond a owl:Class ; rdfs:subClassOf _:parent .
            _:parent owl:intersectionOf ( _:parent fi:DebtInstrument ) .
            """
         )
         result shouldGenerate """
            @Iri("https://ontology.acme.example/fi/DebtInstrument")
            concept DebtInstrument {}
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond inherits DebtInstrument {}
         """
         result.reported(ReportCode.SUBCLASS_CYCLE).shouldContainExactly(listOf(listOf(fi("Bond"))))
      }

      it("C-03 a parent is kept when the other path to it runs through an enum") {
         val result = importTurtle(
            """
            fi:Base a owl:Class .
            fi:Currency a owl:Class ; rdfs:subClassOf fi:Base ; owl:oneOf ( fi:USD ) .
            fi:Child a owl:Class ; rdfs:subClassOf fi:Base , fi:Currency .
            """
         )
         result.shouldCompileWithoutErrors()
         result.document.concept("acme.fi.Child").inheritsFrom.map { it.qualifiedName }.shouldContainExactly("acme.fi.Base")
         result.reported(ReportCode.REDUNDANT_SUPERCLASS).shouldBeEmpty()
         result.reported(ReportCode.PARENT_NOT_A_CONCEPT).shouldContainExactly(
            listOf(fi("Child"), fi("Currency")),
            listOf(fi("Currency"), fi("Base"))
         )
      }

      it("C-03 classes that are each other's subclasses lose one link, and are reported") {
         val result = importTurtle(
            """
            fi:Bond a owl:Class ; rdfs:subClassOf fi:Obligation .
            fi:Obligation a owl:Class ; rdfs:subClassOf fi:Bond .
            """
         )
         result.shouldCompileWithoutErrors()
         result.reported(ReportCode.SUBCLASS_CYCLE).shouldContainExactly(listOf(listOf(fi("Obligation"), fi("Bond"))))
      }
   }

   describe("Reading RDF") {
      it("reads RDF/XML as well as Turtle") {
         val rdfXml = """
            <?xml version="1.0"?>
            <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
                     xmlns:rdfs="http://www.w3.org/2000/01/rdf-schema#"
                     xmlns:owl="http://www.w3.org/2002/07/owl#">
               <owl:Class rdf:about="https://ontology.acme.example/fi/Bond">
                  <rdfs:subClassOf rdf:resource="https://ontology.acme.example/fi/DebtInstrument"/>
               </owl:Class>
               <owl:Class rdf:about="https://ontology.acme.example/fi/DebtInstrument"/>
            </rdf:RDF>
         """.trimIndent()
         RdfTaxiGenerator(acmeProfile).generate(listOf(RdfSource("fi.rdf", rdfXml, RDFFormat.RDFXML))) shouldGenerate """
            @Iri("https://ontology.acme.example/fi/DebtInstrument")
            concept DebtInstrument {}
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond inherits DebtInstrument {}
         """
      }

      // Ontology editors such as Protégé write RDF/XML this way, eg: every FIBO file
      it("reads RDF/XML that declares entities in a DOCTYPE") {
         val rdfXml = """
            <?xml version="1.0"?>
            <!DOCTYPE rdf:RDF [
               <!ENTITY fi "https://ontology.acme.example/fi/">
               <!ENTITY owl "http://www.w3.org/2002/07/owl#">
            ]>
            <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
                     xmlns:rdfs="http://www.w3.org/2000/01/rdf-schema#"
                     xmlns:owl="&owl;">
               <owl:Class rdf:about="&fi;Bond"/>
            </rdf:RDF>
         """.trimIndent()
         RdfTaxiGenerator(acmeProfile).generate(listOf(RdfSource("fi.rdf", rdfXml, RDFFormat.RDFXML))) shouldGenerate """
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond {}
         """
      }

      // Java 24 and later stop at 100,000 characters of entity text in a document, which large ontologies pass
      it("reads a large RDF/XML file that uses entities for every IRI") {
         val classes = (1..4000).joinToString("\n") { """<owl:Class rdf:about="&fi;Class$it"/>""" }
         val rdfXml = """
            <?xml version="1.0"?>
            <!DOCTYPE rdf:RDF [
               <!ENTITY fi "https://ontology.acme.example/fi/">
            ]>
            <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
                     xmlns:owl="http://www.w3.org/2002/07/owl#">
            CLASSES
            </rdf:RDF>
         """.trimIndent().replace("CLASSES", classes)
         val result = RdfTaxiGenerator(acmeProfile).generate(listOf(RdfSource("fi.rdf", rdfXml, RDFFormat.RDFXML)))
         result.report.entries(ReportCode.CONCEPT).size shouldBe 4000
      }

      it("refuses RDF/XML whose entities expand without bound") {
         val entities = (1..9).joinToString("\n") { level ->
            val previous = "&lol${level - 1};"
            """<!ENTITY lol$level "${previous.repeat(10)}">"""
         }
         val rdfXml = """
            <?xml version="1.0"?>
            <!DOCTYPE rdf:RDF [
               <!ENTITY lol0 "lol">
               ENTITIES
            ]>
            <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
                     xmlns:rdfs="http://www.w3.org/2000/01/rdf-schema#"
                     xmlns:owl="http://www.w3.org/2002/07/owl#">
               <owl:Class rdf:about="https://ontology.acme.example/fi/Bond">
                  <rdfs:label>&lol9;</rdfs:label>
               </owl:Class>
            </rdf:RDF>
         """.trimIndent().replace("ENTITIES", entities)
         shouldThrow<RdfImportException> {
            RdfTaxiGenerator(acmeProfile).generate(listOf(RdfSource("lol.rdf", rdfXml, RDFFormat.RDFXML)))
         }.message.shouldStartWith("Can't read lol.rdf: ")
      }

      it("doesn't read files that an RDF/XML entity points to") {
         val secret = Files.createTempFile("secret", ".txt").apply { writeText("SECRET-CONTENT") }
         val rdfXml = """
            <?xml version="1.0"?>
            <!DOCTYPE rdf:RDF [ <!ENTITY secret SYSTEM "${secret.toUri()}"> ]>
            <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
                     xmlns:rdfs="http://www.w3.org/2000/01/rdf-schema#"
                     xmlns:owl="http://www.w3.org/2002/07/owl#">
               <owl:Class rdf:about="https://ontology.acme.example/fi/Bond">
                  <rdfs:label>bond &secret;</rdfs:label>
               </owl:Class>
            </rdf:RDF>
         """.trimIndent()
         val result = RdfTaxiGenerator(acmeProfile).generate(listOf(RdfSource("fi.rdf", rdfXml, RDFFormat.RDFXML)))
         result.taxi.joinToString().shouldNotContain("SECRET-CONTENT")
      }

      it("resolves relative IRIs in a file against the file's own address") {
         val file = Files.createTempDirectory("rdf-base").resolve("fi.rdf")
         file.writeText(
            """
            <?xml version="1.0"?>
            <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
                     xmlns:owl="http://www.w3.org/2002/07/owl#">
               <owl:Class rdf:about="#Bond"/>
            </rdf:RDF>
            """.trimIndent()
         )
         val result = RdfTaxiGenerator(acmeProfile).generate(listOf(RdfSource.fromFile(file)))
         val bond = result.reported(ReportCode.CONCEPT).single().single()
         bond.shouldStartWith("file:")
         bond.shouldEndWith("$file#Bond")
      }

      it("reads a file in the encoding it declares") {
         val file = Files.createTempDirectory("rdf-encoding").resolve("fi.rdf")
         file.writeText(
            """
            <?xml version="1.0" encoding="UTF-16"?>
            <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
                     xmlns:rdfs="http://www.w3.org/2000/01/rdf-schema#"
                     xmlns:owl="http://www.w3.org/2002/07/owl#">
               <owl:Class rdf:about="https://ontology.acme.example/fi/Bond">
                  <rdfs:label xml:lang="en">obligação</rdfs:label>
               </owl:Class>
            </rdf:RDF>
            """.trimIndent(),
            Charsets.UTF_16
         )
         val result = RdfTaxiGenerator(acmeProfile).generate(listOf(RdfSource.fromFile(file)))
         result.document.concept("acme.fi.Bond").typeDoc shouldBe "obligação"
      }

      it("names the file it can't read") {
         val error = shouldThrow<RdfImportException> {
            RdfTaxiGenerator(acmeProfile).generate(listOf(RdfSource("broken.ttl", "fi:Bond a owl:Class")))
         }
         error.message.shouldStartWith("Can't read broken.ttl: ")
      }
   }
})
