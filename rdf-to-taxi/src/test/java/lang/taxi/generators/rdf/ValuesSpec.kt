package lang.taxi.generators.rdf

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

/**
 * Datatype properties become semantic types, and restrictions on them become concept members.
 * Test names start with the spec ID from rdf-to-taxi-by-example.
 */
class ValuesSpec : DescribeSpec({

   describe("V-01 a datatype property becomes a semantic type") {
      it("V-01 each datatype property becomes a semantic type, with a base type from its range") {
         importTurtle(
            """
            fi:hasIsin a owl:DatatypeProperty ;
                rdfs:label "has ISIN"@en ;
                rdfs:range xsd:string .

            fi:hasMaturityDate a owl:DatatypeProperty ;
                rdfs:range xsd:date .

            fi:hasCouponRate a owl:DatatypeProperty ;
                rdfs:range xsd:decimal .
            """
         ) shouldGenerate """
            [[ has ISIN ]]
            @Iri("https://ontology.acme.example/fi/hasIsin")
            type Isin inherits String

            @Iri("https://ontology.acme.example/fi/hasMaturityDate")
            type MaturityDate inherits Date

            @Iri("https://ontology.acme.example/fi/hasCouponRate")
            type CouponRate inherits Decimal
         """
      }

      it("V-01 the rest of the XSD table: anyURI, integer, boolean and dateTime") {
         importTurtle(
            """
            fi:hasHomepage a owl:DatatypeProperty ; rdfs:range xsd:anyURI .
            fi:hasIssueSize a owl:DatatypeProperty ; rdfs:range xsd:integer .
            fi:isCallable a owl:DatatypeProperty ; rdfs:range xsd:boolean .
            fi:hasIssueTime a owl:DatatypeProperty ; rdfs:range xsd:dateTime .
            """
         ) shouldGenerate """
            @Iri("https://ontology.acme.example/fi/hasHomepage")
            type Homepage inherits String
            @Iri("https://ontology.acme.example/fi/hasIssueSize")
            type IssueSize inherits Int
            @Iri("https://ontology.acme.example/fi/isCallable")
            type IsCallable inherits Boolean
            @Iri("https://ontology.acme.example/fi/hasIssueTime")
            type IssueTime inherits Instant
         """
      }

      it("V-01 a property with no range, or a range not in the table, inherits String and is reported") {
         val result = importTurtle(
            """
            fi:hasNote a owl:DatatypeProperty .
            fi:hasIssueYear a owl:DatatypeProperty ; rdfs:range xsd:gYear .
            """
         )
         result shouldGenerate """
            @Iri("https://ontology.acme.example/fi/hasNote")
            type Note inherits String
            @Iri("https://ontology.acme.example/fi/hasIssueYear")
            type IssueYear inherits String
         """
         result.reported(ReportCode.RANGE_MISSING).shouldContainExactly(listOf(listOf(fi("hasNote"))))
         result.reported(ReportCode.RANGE_UNMAPPED).shouldContainExactly(listOf(listOf(fi("hasIssueYear"))))
      }
   }

   describe("V-02 restrictions make values members of a concept") {
      val properties = """
         fi:DebtInstrument a owl:Class .
         fi:hasIsin a owl:DatatypeProperty ; rdfs:range xsd:string .
         fi:hasMaturityDate a owl:DatatypeProperty ; rdfs:range xsd:date .
         fi:hasCallDate a owl:DatatypeProperty ; rdfs:range xsd:date .
      """
      val types = """
         @Iri("https://ontology.acme.example/fi/hasIsin")
         type Isin inherits String
         @Iri("https://ontology.acme.example/fi/hasMaturityDate")
         type MaturityDate inherits Date
         @Iri("https://ontology.acme.example/fi/hasCallDate")
         type CallDate inherits Date
      """.trimIndent()

      it("V-02 restrictions become members, with cardinality from the table, in IRI order of their property") {
         importTurtle(
            """
            $properties
            fi:Bond rdfs:subClassOf fi:DebtInstrument ,
                [ a owl:Restriction ;
                  owl:onProperty fi:hasIsin ;
                  owl:cardinality "1"^^xsd:nonNegativeInteger ] ,
                [ a owl:Restriction ;
                  owl:onProperty fi:hasMaturityDate ;
                  owl:maxCardinality "1"^^xsd:nonNegativeInteger ] ,
                [ a owl:Restriction ;
                  owl:onProperty fi:hasCallDate ;
                  owl:someValuesFrom xsd:date ] .
            """
         ) shouldGenerate """
            $types
            @Iri("https://ontology.acme.example/fi/DebtInstrument")
            concept DebtInstrument {}

            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond inherits DebtInstrument {
               CallDate[]
               Isin
               MaturityDate?
            }
         """
      }

      it("V-02 several restrictions on the same property are combined before the table is applied") {
         importTurtle(
            """
            $properties
            fi:Bond rdfs:subClassOf
                [ a owl:Restriction ; owl:onProperty fi:hasIsin ; owl:minCardinality 1 ] ,
                [ a owl:Restriction ; owl:onProperty fi:hasIsin ; owl:maxCardinality 1 ] .
            """
         ) shouldGenerate """
            $types
            @Iri("https://ontology.acme.example/fi/DebtInstrument")
            concept DebtInstrument {}
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond { Isin }
         """
      }

      it("V-02 rdfs:domain adds the member, as [] when nothing says how many, or ? when the property is functional") {
         importTurtle(
            """
            $properties
            fi:hasIsin rdfs:domain fi:DebtInstrument .
            fi:hasMaturityDate a owl:FunctionalProperty ; rdfs:domain fi:DebtInstrument .
            """
         ) shouldGenerate """
            $types
            @Iri("https://ontology.acme.example/fi/DebtInstrument")
            concept DebtInstrument {
               Isin[]
               MaturityDate?
            }
         """
      }

      it("V-02 the profile can make members with no stated cardinality optional instead") {
         importTurtle(
            """
            $properties
            fi:hasIsin rdfs:domain fi:DebtInstrument .
            """,
            acmeProfile.copy(unstatedCardinality = UnstatedCardinality.OPTIONAL)
         ) shouldGenerate """
            $types
            @Iri("https://ontology.acme.example/fi/DebtInstrument")
            concept DebtInstrument { Isin? }
         """
      }

      it("V-02 any other number becomes [] and is reported as CARDINALITY_ROUNDED") {
         val result = importTurtle(
            """
            $properties
            fi:DebtInstrument rdfs:subClassOf
                [ a owl:Restriction ; owl:onProperty fi:hasIsin ; owl:cardinality 2 ] .
            """
         )
         result shouldGenerate """
            $types
            @Iri("https://ontology.acme.example/fi/DebtInstrument")
            concept DebtInstrument { Isin[] }
         """
         result.reported(ReportCode.CARDINALITY_ROUNDED).shouldContainExactly(listOf(listOf(fi("DebtInstrument"), fi("hasIsin"))))
      }

      it("V-02 a number too large for an Int still counts as stated, and becomes []") {
         val result = importTurtle(
            """
            $properties
            fi:DebtInstrument rdfs:subClassOf
                [ a owl:Restriction ; owl:onProperty fi:hasIsin ; owl:minCardinality 2147483648 ] .
            """,
            acmeProfile.copy(unstatedCardinality = UnstatedCardinality.OPTIONAL)
         )
         result shouldGenerate """
            $types
            @Iri("https://ontology.acme.example/fi/DebtInstrument")
            concept DebtInstrument { Isin[] }
         """
         result.reported(ReportCode.CARDINALITY_ROUNDED).shouldContainExactly(listOf(listOf(fi("DebtInstrument"), fi("hasIsin"))))
      }

      it("V-02 a member stated on a parent is not repeated on its children, unless the child narrows it") {
         importTurtle(
            """
            $properties
            fi:DebtInstrument rdfs:subClassOf
                [ a owl:Restriction ; owl:onProperty fi:hasIsin ; owl:cardinality 1 ] ,
                [ a owl:Restriction ; owl:onProperty fi:hasMaturityDate ; owl:minCardinality 1 ] .
            fi:Bond rdfs:subClassOf fi:DebtInstrument ,
                [ a owl:Restriction ; owl:onProperty fi:hasIsin ; owl:cardinality 1 ] ,
                [ a owl:Restriction ; owl:onProperty fi:hasMaturityDate ; owl:cardinality 1 ] .
            """
         ) shouldGenerate """
            $types
            @Iri("https://ontology.acme.example/fi/DebtInstrument")
            concept DebtInstrument {
               Isin
               MaturityDate[]
            }
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond inherits DebtInstrument {
               MaturityDate
            }
         """
      }

      it("V-02 when parents give a member different cardinalities, the child restates the narrowest (C6)") {
         importTurtle(
            """
            $properties
            fi:Security a owl:Class ; rdfs:subClassOf
                [ a owl:Restriction ; owl:onProperty fi:hasIsin ; owl:cardinality 1 ] .
            fi:DebtInstrument rdfs:subClassOf
                [ a owl:Restriction ; owl:onProperty fi:hasIsin ; owl:maxCardinality 1 ] .
            fi:Bond rdfs:subClassOf fi:DebtInstrument , fi:Security .
            """,
            // Security and DebtInstrument are unrelated, so without this each would get its own subtype (V-04)
            acmeProfile.copy(keepGeneric = listOf(fi("hasIsin")))
         ) shouldGenerate """
            $types
            @Iri("https://ontology.acme.example/fi/Security")
            concept Security { Isin }
            @Iri("https://ontology.acme.example/fi/DebtInstrument")
            concept DebtInstrument { Isin? }
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond inherits DebtInstrument, Security { Isin }
         """
      }

      it("V-02 a child that would widen an inherited member is left out and reported (C7)") {
         val result = importTurtle(
            """
            $properties
            fi:DebtInstrument rdfs:subClassOf
                [ a owl:Restriction ; owl:onProperty fi:hasIsin ; owl:cardinality 1 ] .
            fi:Bond rdfs:subClassOf fi:DebtInstrument ,
                [ a owl:Restriction ; owl:onProperty fi:hasIsin ; owl:minCardinality 1 ] .
            """
         )
         result shouldGenerate """
            $types
            @Iri("https://ontology.acme.example/fi/DebtInstrument")
            concept DebtInstrument { Isin }
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond inherits DebtInstrument {}
         """
         result.reported(ReportCode.MEMBER_CARDINALITY_CONFLICT)
            .shouldContainExactly(listOf(listOf(fi("Bond"), fi("hasIsin"), fi("DebtInstrument"))))
      }

      it("V-02 a property used in a restriction with a datatype, but never declared, is imported as a datatype property and reported") {
         val result = importTurtle(
            """
            fi:Bond a owl:Class ; rdfs:subClassOf
                [ a owl:Restriction ; owl:onProperty fi:hasCallDate ; owl:someValuesFrom xsd:date ] .
            """
         )
         result shouldGenerate """
            @Iri("https://ontology.acme.example/fi/hasCallDate")
            type CallDate inherits Date
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond { CallDate[] }
         """
         result.reported(ReportCode.UNDECLARED_TERM).shouldContainExactly(listOf(listOf(fi("hasCallDate"))))
      }

      it("V-02 a restriction read before the one that shows an undeclared property is a datatype property is still used") {
         // fi:Agreement is read before fi:Bond, whose restriction shows hasCallDate holds dates
         val result = importTurtle(
            """
            fi:Agreement a owl:Class ; rdfs:subClassOf
                [ a owl:Restriction ; owl:onProperty fi:hasCallDate ; owl:cardinality 1 ] .
            fi:Bond a owl:Class ; rdfs:subClassOf
                [ a owl:Restriction ; owl:onProperty fi:hasCallDate ; owl:allValuesFrom xsd:date ] .
            """,
            acmeProfile.copy(keepGeneric = listOf(fi("hasCallDate")))
         )
         result shouldGenerate """
            @Iri("https://ontology.acme.example/fi/hasCallDate")
            type CallDate inherits Date
            @Iri("https://ontology.acme.example/fi/Agreement")
            concept Agreement { CallDate }
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond { CallDate[] }
         """
         result.reported(ReportCode.UNDECLARED_TERM).shouldContainExactly(listOf(listOf(fi("hasCallDate"))))
      }
   }

   describe("V-03 sub-properties of values become type inheritance") {
      it("V-03 a datatype property with a parent property inherits from the parent's type") {
         val result = importTurtle(
            """
            fi:hasInstrumentIdentifier a owl:DatatypeProperty ;
                rdfs:range xsd:string .

            fi:hasIsin a owl:DatatypeProperty ;
                rdfs:subPropertyOf fi:hasInstrumentIdentifier .

            fi:hasCusip a owl:DatatypeProperty ;
                rdfs:subPropertyOf fi:hasInstrumentIdentifier .
            """
         )
         result shouldGenerate """
            @Iri("https://ontology.acme.example/fi/hasInstrumentIdentifier")
            type InstrumentIdentifier inherits String

            @Iri("https://ontology.acme.example/fi/hasIsin")
            type Isin inherits InstrumentIdentifier

            @Iri("https://ontology.acme.example/fi/hasCusip")
            type Cusip inherits InstrumentIdentifier
         """
         result.reported(ReportCode.RANGE_MISSING).shouldBeEmpty()
      }

      it("V-03 a sub-property that restates a different range is reported, and the parent's range wins") {
         val result = importTurtle(
            """
            fi:hasInstrumentIdentifier a owl:DatatypeProperty ; rdfs:range xsd:string .
            fi:hasIsin a owl:DatatypeProperty ;
                rdfs:subPropertyOf fi:hasInstrumentIdentifier ;
                rdfs:range xsd:integer .
            fi:hasCusip a owl:DatatypeProperty ;
                rdfs:subPropertyOf fi:hasInstrumentIdentifier ;
                rdfs:range xsd:string .
            """
         )
         result shouldGenerate """
            @Iri("https://ontology.acme.example/fi/hasInstrumentIdentifier")
            type InstrumentIdentifier inherits String
            @Iri("https://ontology.acme.example/fi/hasIsin")
            type Isin inherits InstrumentIdentifier
            @Iri("https://ontology.acme.example/fi/hasCusip")
            type Cusip inherits InstrumentIdentifier
         """
         result.reported(ReportCode.RANGE_CONFLICT).shouldContainExactly(listOf(listOf(fi("hasIsin"), fi("hasInstrumentIdentifier"))))
      }

      it("V-03 a datatype property with two parent properties inherits from the first in IRI order, and is reported") {
         val result = importTurtle(
            """
            fi:hasSecurityIdentifier a owl:DatatypeProperty ; rdfs:range xsd:string .
            fi:hasInstrumentIdentifier a owl:DatatypeProperty ; rdfs:range xsd:string .
            fi:hasIsin a owl:DatatypeProperty ;
                rdfs:subPropertyOf fi:hasSecurityIdentifier , fi:hasInstrumentIdentifier .
            """
         )
         result shouldGenerate """
            @Iri("https://ontology.acme.example/fi/hasSecurityIdentifier")
            type SecurityIdentifier inherits String
            @Iri("https://ontology.acme.example/fi/hasInstrumentIdentifier")
            type InstrumentIdentifier inherits String
            @Iri("https://ontology.acme.example/fi/hasIsin")
            type Isin inherits InstrumentIdentifier
         """
         result.reported(ReportCode.MULTIPLE_SUPER_PROPERTIES)
            .shouldContainExactly(listOf(listOf(fi("hasIsin"), fi("hasInstrumentIdentifier"), fi("hasSecurityIdentifier"))))
      }

      it("V-03 members of a parent property's type and a sub-property's type are separate members") {
         importTurtle(
            """
            fi:hasInstrumentIdentifier a owl:DatatypeProperty ; rdfs:range xsd:string .
            fi:hasIsin a owl:DatatypeProperty ; rdfs:subPropertyOf fi:hasInstrumentIdentifier .
            fi:FinancialInstrument a owl:Class ; rdfs:subClassOf
                [ a owl:Restriction ; owl:onProperty fi:hasInstrumentIdentifier ; owl:minCardinality 1 ] .
            fi:Bond a owl:Class ; rdfs:subClassOf fi:FinancialInstrument ,
                [ a owl:Restriction ; owl:onProperty fi:hasIsin ; owl:cardinality 1 ] .
            """
         ).document.concept("acme.fi.Bond").members.single().type.qualifiedName shouldBe "acme.fi.Isin"
      }
   }
})
