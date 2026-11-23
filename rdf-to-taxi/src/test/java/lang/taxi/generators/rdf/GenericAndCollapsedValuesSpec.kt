package lang.taxi.generators.rdf

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * Generic datatype properties get a synthesized subtype per class, and classes that only wrap a value collapse into types.
 * Test names start with the spec ID from rdf-to-taxi-by-example.
 */
class GenericAndCollapsedValuesSpec : DescribeSpec({

   describe("V-04 generic properties get a subtype per class") {
      val names = """
         fi:hasName a owl:DatatypeProperty ;
             rdfs:range xsd:string .

         fi:Person rdfs:subClassOf
             [ a owl:Restriction ;
               owl:onProperty fi:hasName ;
               owl:cardinality "1"^^xsd:nonNegativeInteger ] .

         fi:LegalEntity rdfs:subClassOf
             [ a owl:Restriction ;
               owl:onProperty fi:hasName ;
               owl:cardinality "1"^^xsd:nonNegativeInteger ] .
      """

      it("V-04 a property used by unrelated classes gets a synthesized subtype for each, with no @Iri") {
         val result = importTurtle(names)
         result shouldGenerate """
            @Iri("https://ontology.acme.example/fi/hasName")
            type Name inherits String

            @Synthesized
            type PersonName inherits Name

            @Synthesized
            type LegalEntityName inherits Name

            @Iri("https://ontology.acme.example/fi/Person")
            concept Person {
               PersonName
            }

            @Iri("https://ontology.acme.example/fi/LegalEntity")
            concept LegalEntity {
               LegalEntityName
            }
         """
         result.report.entries(ReportCode.GENERIC_PROPERTY_SPLIT).single().let { entry ->
            entry.iris shouldBe listOf(fi("hasName"), fi("LegalEntity"), fi("Person"))
            entry.taxiNames shouldBe listOf("LegalEntityName", "PersonName")
            entry.bucket shouldBe ReportBucket.NEEDS_DECISION
         }
      }

      it("V-04 a class that inherits from one of them uses its ancestor's subtype") {
         importTurtle(
            """
            $names
            fi:Employee rdfs:subClassOf fi:Person ,
                [ a owl:Restriction ; owl:onProperty fi:hasName ; owl:cardinality 1 ] .
            fi:Contractor rdfs:subClassOf fi:Person .
            fi:Contractor rdfs:subClassOf [ a owl:Restriction ; owl:onProperty fi:hasName ; owl:maxCardinality 1 ] .
            """
         ).document.let { document ->
            document.concept("acme.fi.Employee").members.shouldBeEmpty()
            document.concept("acme.fi.Contractor").members.shouldBeEmpty()
            document.concept("acme.fi.Person").members.single().type.qualifiedName shouldBe "acme.fi.PersonName"
         }
      }

      it("V-04 a property used only by a class and its descendants isn't split") {
         val result = importTurtle(
            """
            fi:hasName a owl:DatatypeProperty ; rdfs:range xsd:string .
            fi:Person rdfs:subClassOf [ a owl:Restriction ; owl:onProperty fi:hasName ; owl:maxCardinality 1 ] .
            fi:Employee rdfs:subClassOf fi:Person ,
                [ a owl:Restriction ; owl:onProperty fi:hasName ; owl:cardinality 1 ] .
            """
         )
         result shouldGenerate """
            @Iri("https://ontology.acme.example/fi/hasName")
            type Name inherits String
            @Iri("https://ontology.acme.example/fi/Person")
            concept Person { Name? }
            @Iri("https://ontology.acme.example/fi/Employee")
            concept Employee inherits Person { Name }
         """
         result.reported(ReportCode.GENERIC_PROPERTY_SPLIT).shouldBeEmpty()
      }

      it("V-04 domains count as uses, as restrictions do") {
         importTurtle(
            """
            fi:Person a owl:Class .
            fi:LegalEntity a owl:Class .
            fi:hasName a owl:DatatypeProperty ; rdfs:range xsd:string ; rdfs:domain fi:Person .
            fi:LegalEntity rdfs:subClassOf [ a owl:Restriction ; owl:onProperty fi:hasName ; owl:cardinality 1 ] .
            """
         ).document.concept("acme.fi.Person").members.single().type.toQualifiedName().parameterizedName shouldBe
            "lang.taxi.Array<acme.fi.PersonName>"
      }

      it("V-04 the profile's keepGeneric turns the split off for a property") {
         val result = importTurtle(names, acmeProfile.copy(keepGeneric = listOf(fi("hasName"))))
         result shouldGenerate """
            @Iri("https://ontology.acme.example/fi/hasName")
            type Name inherits String
            @Iri("https://ontology.acme.example/fi/Person")
            concept Person { Name }
            @Iri("https://ontology.acme.example/fi/LegalEntity")
            concept LegalEntity { Name }
         """
         result.reported(ReportCode.GENERIC_PROPERTY_SPLIT).shouldBeEmpty()
      }

      it("V-04 the profile can rename a synthesized type, keyed by the class IRI and the property IRI") {
         importTurtle(names, acmeProfile.copy(names = mapOf("${fi("Person")} ${fi("hasName")}" to "PersonFullName")))
            .document.concept("acme.fi.Person").members.single().type.qualifiedName shouldBe "acme.fi.PersonFullName"
      }

      it("V-04 a class that inherits two subtypes of the property, and restates it, needs a decision") {
         val result = importTurtle(
            """
            $names
            fi:SoleTrader rdfs:subClassOf fi:Person , fi:LegalEntity ,
                [ a owl:Restriction ; owl:onProperty fi:hasName ; owl:cardinality 1 ] .
            """
         )
         result.shouldCompileWithoutErrors()
         result.reported(ReportCode.GENERIC_PROPERTY_AMBIGUOUS)
            .shouldContainExactly(listOf(listOf(fi("SoleTrader"), fi("hasName"), fi("LegalEntity"), fi("Person"))))
      }
   }

   describe("V-05 classes that only wrap a value collapse into types") {
      val identifiers = """
         fi:hasTag a owl:DatatypeProperty ;
             rdfs:range xsd:string .

         fi:Identifier a owl:Class ;
             rdfs:subClassOf
                 [ a owl:Restriction ;
                   owl:onProperty fi:hasTag ;
                   owl:cardinality "1"^^xsd:nonNegativeInteger ] .

         fi:Isin a owl:Class ; rdfs:subClassOf fi:Identifier .
         fi:Lei  a owl:Class ; rdfs:subClassOf fi:Identifier .

         fi:isIdentifiedBy a owl:ObjectProperty ;
             rdfs:range fi:Identifier .

         fi:DebtInstrument a owl:Class .
         fi:Bond rdfs:subClassOf fi:DebtInstrument ,
             [ a owl:Restriction ;
               owl:onProperty fi:isIdentifiedBy ;
               owl:onClass fi:Isin ;
               owl:qualifiedCardinality "1"^^xsd:nonNegativeInteger ] .
      """
      val collapseProfile = acmeProfile.copy(collapse = listOf(fi("Identifier")))

      it("V-05 a pinned class and its subclasses become semantic types, and links to them become members") {
         val result = importTurtle(identifiers, collapseProfile)
         result shouldGenerate """
            @Iri("https://ontology.acme.example/fi/Identifier")
            type Identifier inherits String

            @Iri("https://ontology.acme.example/fi/Isin")
            type Isin inherits Identifier

            @Iri("https://ontology.acme.example/fi/Lei")
            type Lei inherits Identifier

            @Iri("https://ontology.acme.example/fi/DebtInstrument")
            concept DebtInstrument {}

            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond inherits DebtInstrument {
               Isin
            }
         """
         result.document.relationships.shouldBeEmpty()
      }

      it("V-05 the value-carrying property and the linking property produce no declarations, and everything collapsed is counted") {
         val result = importTurtle(identifiers, collapseProfile)
         result.reported(ReportCode.COLLAPSED).map { it.first() }.toSet() shouldBe
            setOf(fi("Identifier"), fi("Isin"), fi("Lei"), fi("hasTag"), fi("isIdentifiedBy"))
         result.report.entries(ReportCode.COLLAPSED).forEach { it.bucket shouldBe ReportBucket.COLLAPSED }
         result.reported(ReportCode.UNHANDLED_STATEMENT).shouldBeEmpty()
      }

      it("V-05 a link with only a domain becomes a member of the domain, using the range") {
         importTurtle(
            """
            $identifiers
            fi:isIdentifiedBy rdfs:domain fi:DebtInstrument .
            """,
            collapseProfile
         ).document.concept("acme.fi.DebtInstrument").members.single().type.toQualifiedName().parameterizedName shouldBe
            "lang.taxi.Array<acme.fi.Identifier>"
      }

      it("V-05 an unpinned class of the same shape is reported as a candidate") {
         val result = importTurtle(identifiers)
         result.shouldCompileWithoutErrors()
         result.reported(ReportCode.COLLAPSE_CANDIDATE).shouldContainExactly(listOf(listOf(fi("Identifier"), fi("hasTag"))))
      }

      it("V-05 a pinned class with no value-carrying property inherits String, and is reported") {
         val result = importTurtle("fi:Identifier a owl:Class .", collapseProfile)
         result shouldGenerate """
            @Iri("https://ontology.acme.example/fi/Identifier")
            type Identifier inherits String
         """
         result.reported(ReportCode.COLLAPSE_SHAPE_MISMATCH).shouldContainExactly(listOf(listOf(fi("Identifier"))))
      }

      it("V-05 a value-carrying property something else still uses keeps its declaration") {
         val result = importTurtle(
            """
            $identifiers
            fi:Label a owl:Class ; rdfs:subClassOf
                [ a owl:Restriction ; owl:onProperty fi:hasTag ; owl:cardinality 1 ] .
            """,
            collapseProfile
         )
         result.shouldCompileWithoutErrors()
         result.document.concept("acme.fi.Label").members.single().type.qualifiedName shouldBe "acme.fi.Tag"
      }
   }

   describe("N-03 profile entries must match the ontology") {
      it("N-03 an entry in collapse or enums that isn't in the ontology is an error") {
         val error = shouldThrow<RdfImportException> {
            importTurtle(
               "fi:Bond a owl:Class .",
               acmeProfile.copy(collapse = listOf(fi("Identifier")), enums = listOf(fi("Currency")))
            )
         }
         error.message!! shouldContain "enums: https://ontology.acme.example/fi/Currency isn't in the ontology"
         error.message!! shouldContain "collapse: https://ontology.acme.example/fi/Identifier isn't in the ontology"
      }

      it("N-03 reads enums, collapse and keepGeneric from HOCON") {
         val profile = RdfImportProfile.parse(
            """
            enums: ["https://ontology.acme.example/fi/Currency"]
            collapse: ["https://ontology.acme.example/fi/Identifier"]
            keepGeneric: ["https://ontology.acme.example/fi/hasName"]
            """.trimIndent()
         )
         profile.enums shouldBe listOf(fi("Currency"))
         profile.collapse shouldBe listOf(fi("Identifier"))
         profile.keepGeneric shouldBe listOf(fi("hasName"))
      }
   }
})
