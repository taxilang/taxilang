package lang.taxi.generators.rdf

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

/**
 * Closed sets of individuals become enums, unions are split or dropped, and logic only a reasoner can use is counted.
 * Test names start with the spec ID from rdf-to-taxi-by-example.
 */
class SetsAndLeftoversSpec : DescribeSpec({

   describe("S-01 a closed set of individuals becomes an enum") {
      val currencies = """
         fi:Currency a owl:Class .

         fi:GBP a fi:Currency ; rdfs:label "Pound sterling"@en .
         fi:USD a fi:Currency ; rdfs:label "US dollar"@en .
         fi:EUR a fi:Currency ; rdfs:label "Euro"@en .

         fi:isDenominatedIn a owl:ObjectProperty ;
             rdfs:range fi:Currency .

         fi:DebtInstrument a owl:Class .
         fi:Bond rdfs:subClassOf fi:DebtInstrument ,
             [ a owl:Restriction ;
               owl:onProperty fi:isDenominatedIn ;
               owl:onClass fi:Currency ;
               owl:qualifiedCardinality "1"^^xsd:nonNegativeInteger ] .
      """
      val enumProfile = acmeProfile.copy(enums = listOf(fi("Currency")))
      val currencyEnum = """
         @Iri("https://ontology.acme.example/fi/Currency")
         enum Currency {
            [[ Euro ]]
            @Iri("https://ontology.acme.example/fi/EUR")
            EUR,

            [[ Pound sterling ]]
            @Iri("https://ontology.acme.example/fi/GBP")
            GBP,

            [[ US dollar ]]
            @Iri("https://ontology.acme.example/fi/USD")
            USD
         }
      """.trimIndent()

      it("S-01 a class the profile lists becomes an enum, and a property pointing at it becomes a member") {
         val result = importTurtle(currencies, enumProfile)
         result shouldGenerate """
            $currencyEnum
            @Iri("https://ontology.acme.example/fi/DebtInstrument")
            concept DebtInstrument {}
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond inherits DebtInstrument {
               Currency
            }
         """
         result.document.relationships.shouldBeEmpty()
         result.reported(ReportCode.LINK_AS_MEMBER).shouldContainExactly(listOf(listOf(fi("isDenominatedIn"))))
      }

      it("S-01 a property pointing at an enum with no domain, that no class restricts, is reported as DOMAIN_MISSING") {
         val result = importTurtle(
            """
            fi:Currency a owl:Class .
            fi:USD a fi:Currency .
            fi:isDenominatedIn a owl:ObjectProperty ; rdfs:range fi:Currency .
            """,
            enumProfile
         )
         result.reported(ReportCode.DOMAIN_MISSING).shouldContainExactly(listOf(listOf(fi("isDenominatedIn"))))
         result.reported(ReportCode.LINK_AS_MEMBER).shouldBeEmpty()
      }

      it("S-01 every statement in the example is accounted for") {
         importTurtle(currencies, enumProfile).reported(ReportCode.UNHANDLED_STATEMENT).shouldBeEmpty()
      }

      it("S-01 a property's domain makes the enum a member of the domain class") {
         importTurtle(
            """
            fi:Currency a owl:Class .
            fi:GBP a fi:Currency .
            fi:Bond a owl:Class .
            fi:isDenominatedIn a owl:ObjectProperty , owl:FunctionalProperty ;
                rdfs:domain fi:Bond ;
                rdfs:range fi:Currency .
            """,
            enumProfile
         ) shouldGenerate """
            @Iri("https://ontology.acme.example/fi/Currency")
            enum Currency {
               @Iri("https://ontology.acme.example/fi/GBP")
               GBP
            }
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond { Currency? }
         """
      }

      it("S-01 a class defined with owl:oneOf becomes an enum without being listed in the profile") {
         importTurtle(
            """
            fi:Seniority a owl:Class ;
                owl:oneOf ( fi:Subordinated fi:Senior ) .
            fi:Subordinated rdfs:label "subordinated"@en .
            """
         ) shouldGenerate """
            @Iri("https://ontology.acme.example/fi/Seniority")
            enum Seniority {
               @Iri("https://ontology.acme.example/fi/Senior")
               Senior,
               [[ subordinated ]]
               @Iri("https://ontology.acme.example/fi/Subordinated")
               Subordinated
            }
         """
      }

      it("S-01 a class defined as equivalent to a list of individuals becomes an enum") {
         importTurtle(
            """
            fi:Seniority a owl:Class ;
                owl:equivalentClass [ a owl:Class ; owl:oneOf ( fi:Senior fi:Subordinated ) ] .
            """
         ) shouldGenerate """
            @Iri("https://ontology.acme.example/fi/Seniority")
            enum Seniority {
               @Iri("https://ontology.acme.example/fi/Senior")
               Senior,
               @Iri("https://ontology.acme.example/fi/Subordinated")
               Subordinated
            }
         """
      }

      it("S-01 individuals of other classes are instance data, and are dropped and counted per class") {
         val result = importTurtle(
            """
            fi:LegalEntity a owl:Class .
            fi:Acme a fi:LegalEntity , owl:NamedIndividual ; rdfs:label "Acme"@en .
            fi:Globex a fi:LegalEntity .
            fi:Initech a owl:NamedIndividual .
            """
         )
         result shouldGenerate """
            @Iri("https://ontology.acme.example/fi/LegalEntity")
            concept LegalEntity {}
         """
         result.reported(ReportCode.INDIVIDUALS_DROPPED).shouldContainExactly(
            listOf("http://www.w3.org/2002/07/owl#NamedIndividual", fi("Initech")),
            listOf(fi("LegalEntity"), fi("Acme"), fi("Globex"))
         )
         result.reported(ReportCode.UNHANDLED_STATEMENT).shouldBeEmpty()
      }
   }

   describe("S-02 unions in a domain or range are kept as axioms") {
      val obligor = """
         fi:Bond a owl:Class .
         fi:Loan a owl:Class .
         fi:LegalEntity a owl:Class .
         fi:hasObligor a owl:ObjectProperty ;
             rdfs:domain [ owl:unionOf ( fi:Bond fi:Loan ) ] ;
             rdfs:range fi:LegalEntity .
      """
      val obligorTaxi = """
         @Iri("https://ontology.acme.example/fi/Bond")
         concept Bond {
            hasObligor
         }
         @Iri("https://ontology.acme.example/fi/Loan")
         concept Loan {
            hasObligor
         }
         @Iri("https://ontology.acme.example/fi/LegalEntity")
         concept LegalEntity {}

         @Iri("https://ontology.acme.example/fi/hasObligor")
         @OwlStatement("Domain: <https://ontology.acme.example/fi/Bond> or <https://ontology.acme.example/fi/Loan>")
         relationship hasObligor -> LegalEntity[]
      """.trimIndent()

      it("S-02 a union in the domain is one relationship with no source, each member takes part, and the domain is kept") {
         val result = importTurtle(obligor)
         result shouldGenerate obligorTaxi
         result.reported(ReportCode.OWL_STATEMENT_PRESERVED).shouldContainExactly(listOf(listOf(fi("hasObligor"))))
      }

      it("S-02 datatypes in a union domain are left out, and a union with nothing left counts as missing") {
         val result = importTurtle(
            """
            fi:Bond a owl:Class .
            fi:Party a owl:Class .
            fi:hasCode a owl:ObjectProperty ;
                rdfs:domain [ owl:unionOf ( fi:Bond xsd:string ) ] ;
                rdfs:range fi:Party .
            fi:hasNote a owl:ObjectProperty ;
                rdfs:domain [ owl:unionOf ( xsd:string xsd:date ) ] ;
                rdfs:range fi:Party .
            """,
            acmeProfile.copy(missingDomain = fi("Party"))
         )
         result shouldGenerate """
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond {
               hasCode
            }
            @Iri("https://ontology.acme.example/fi/Party")
            concept Party {}
            @Iri("https://ontology.acme.example/fi/hasCode")
            @OwlStatement("Domain: <https://ontology.acme.example/fi/Bond> or <http://www.w3.org/2001/XMLSchema#string>")
            relationship hasCode -> Party[]
            @Iri("https://ontology.acme.example/fi/hasNote")
            @OwlStatement("Domain: <http://www.w3.org/2001/XMLSchema#string> or <http://www.w3.org/2001/XMLSchema#date>")
            relationship hasNote: Party -> Party[]
         """
         result.reported(ReportCode.DOMAIN_MISSING).shouldContainExactly(listOf(listOf(fi("hasNote"))))
      }

      it("S-02 a restriction narrows the relationship in a union member's sub-class") {
         importTurtle(
            """
            $obligor
            fi:Bank a owl:Class ; rdfs:subClassOf fi:LegalEntity .
            fi:SecuredBond rdfs:subClassOf fi:Bond ,
                [ a owl:Restriction ; owl:onProperty fi:hasObligor ; owl:allValuesFrom fi:Bank ] .
            """
         ) shouldGenerate """
            $obligorTaxi
            @Iri("https://ontology.acme.example/fi/Bank")
            concept Bank inherits LegalEntity {}
            @Iri("https://ontology.acme.example/fi/SecuredBond")
            concept SecuredBond inherits Bond {
               hasObligor -> Bank[]
            }
         """
      }

      it("S-02 a union in the range gives a relationship with no target, and the range is kept") {
         val result = importTurtle(
            """
            fi:Bond a owl:Class .
            fi:Bank a owl:Class .
            fi:Fund a owl:Class .
            fi:isHeldBy a owl:ObjectProperty ;
                rdfs:domain fi:Bond ;
                rdfs:range [ owl:unionOf ( fi:Bank fi:Fund ) ] .
            """
         )
         result shouldGenerate """
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond {}
            @Iri("https://ontology.acme.example/fi/Bank")
            concept Bank {}
            @Iri("https://ontology.acme.example/fi/Fund")
            concept Fund {}
            @Iri("https://ontology.acme.example/fi/isHeldBy")
            @OwlStatement("Range: <https://ontology.acme.example/fi/Bank> or <https://ontology.acme.example/fi/Fund>")
            relationship isHeldBy: Bond
         """
         result.reported(ReportCode.UNION_RANGE_DROPPED).shouldBeEmpty()
      }

      it("S-02 intersections and complements in a domain or range are kept as axioms") {
         val result = importTurtle(
            """
            fi:Bond a owl:Class .
            fi:Callable a owl:Class .
            fi:LegalEntity a owl:Class .
            fi:hasCallAgent a owl:ObjectProperty ;
                rdfs:domain [ owl:intersectionOf ( fi:Bond fi:Callable ) ] ;
                rdfs:range fi:LegalEntity .
            fi:hasCounterparty a owl:ObjectProperty ;
                rdfs:domain fi:Bond ;
                rdfs:range [ owl:complementOf fi:Bond ] .
            """
         )
         result shouldGenerate """
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond {}
            @Iri("https://ontology.acme.example/fi/Callable")
            concept Callable {}
            @Iri("https://ontology.acme.example/fi/LegalEntity")
            concept LegalEntity {}
            @Iri("https://ontology.acme.example/fi/hasCallAgent")
            @OwlStatement("Domain: <https://ontology.acme.example/fi/Bond> and <https://ontology.acme.example/fi/Callable>")
            relationship hasCallAgent -> LegalEntity[]
            @Iri("https://ontology.acme.example/fi/hasCounterparty")
            @OwlStatement("Range: not <https://ontology.acme.example/fi/Bond>")
            relationship hasCounterparty: Bond
         """
         result.reported(ReportCode.UNSUPPORTED_CLASS_EXPRESSION).shouldBeEmpty()
         result.reported(ReportCode.COMPLEMENT_OF_DROPPED).shouldBeEmpty()
         result.reported(ReportCode.DOMAIN_MISSING).shouldContainExactly(listOf(listOf(fi("hasCallAgent"))))
         result.reported(ReportCode.RANGE_MISSING).shouldBeEmpty()
      }
   }

   describe("S-03 logic for reasoners is dropped and counted") {
      it("S-03 a defined class is imported as if it were written with rdfs:subClassOf") {
         importTurtle(
            """
            fi:Pool a owl:Class .
            fi:CoverPool a owl:Class ; rdfs:subClassOf fi:Pool .
            fi:Bond a owl:Class .
            fi:hasCollateralPool a owl:ObjectProperty ; rdfs:domain fi:Bond ; rdfs:range fi:Pool .

            fi:CoveredBond a owl:Class ;
                owl:equivalentClass [
                    owl:intersectionOf (
                        fi:Bond
                        [ a owl:Restriction ;
                          owl:onProperty fi:hasCollateralPool ;
                          owl:someValuesFrom fi:CoverPool ] ) ] .
            """
         ) shouldGenerate """
            @Iri("https://ontology.acme.example/fi/Pool")
            concept Pool {}
            @Iri("https://ontology.acme.example/fi/CoverPool")
            concept CoverPool inherits Pool {}
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond {}
            @Iri("https://ontology.acme.example/fi/hasCollateralPool")
            relationship hasCollateralPool: Bond -> Pool[]

            @Iri("https://ontology.acme.example/fi/CoveredBond")
            concept CoveredBond inherits Bond {
               @OwlStatement("<https://ontology.acme.example/fi/hasCollateralPool> some <https://ontology.acme.example/fi/CoverPool>")
               hasCollateralPool
            }
         """
      }

      it("S-03 transitive, symmetric and reflexive markers are dropped, and the relationship is still written") {
         val result = importTurtle(
            """
            fi:LegalEntity a owl:Class .
            fi:controls a owl:ObjectProperty , owl:TransitiveProperty ;
                rdfs:domain fi:LegalEntity ;
                rdfs:range  fi:LegalEntity .
            fi:isAffiliateOf a owl:ObjectProperty , owl:SymmetricProperty , owl:ReflexiveProperty ;
                rdfs:domain fi:LegalEntity ;
                rdfs:range  fi:LegalEntity .
            """
         )
         result shouldGenerate """
            @Iri("https://ontology.acme.example/fi/LegalEntity")
            concept LegalEntity {}
            @Iri("https://ontology.acme.example/fi/controls")
            relationship controls: LegalEntity -> LegalEntity[]
            @Iri("https://ontology.acme.example/fi/isAffiliateOf")
            relationship isAffiliateOf: LegalEntity -> LegalEntity[]
         """
         result.reported(ReportCode.TRANSITIVE_PROPERTY_DROPPED).shouldContainExactly(listOf(listOf(fi("controls"))))
         result.reported(ReportCode.SYMMETRIC_PROPERTY_DROPPED).shouldContainExactly(listOf(listOf(fi("isAffiliateOf"))))
         result.reported(ReportCode.REFLEXIVE_PROPERTY_DROPPED).shouldContainExactly(listOf(listOf(fi("isAffiliateOf"))))
      }

      it("S-03 disjointness, named equivalence, property chains, hasValue, sameAs and complements are each counted") {
         val result = importTurtle(
            """
            fi:Bond a owl:Class ; owl:disjointWith fi:Equity .
            fi:Equity a owl:Class .
            fi:Obligation a owl:Class ; owl:equivalentClass fi:Bond .
            fi:NonBond a owl:Class ; rdfs:subClassOf [ owl:complementOf fi:Bond ] .
            fi:hasParent a owl:ObjectProperty ; rdfs:domain fi:Bond ; rdfs:range fi:Bond .
            fi:hasUltimateParent a owl:ObjectProperty ; rdfs:domain fi:Bond ; rdfs:range fi:Bond ;
                owl:propertyChainAxiom ( fi:hasParent fi:hasParent ) .
            fi:hasRating a owl:DatatypeProperty ; rdfs:range xsd:string .
            fi:AaaBond a owl:Class ; rdfs:subClassOf fi:Bond ,
                [ a owl:Restriction ; owl:onProperty fi:hasRating ; owl:hasValue "AAA" ] .
            fi:Acme owl:sameAs fi:AcmeCorp .
            """
         )
         result.shouldCompileWithoutErrors()
         result.reported(ReportCode.DISJOINT_WITH_DROPPED).shouldContainExactly(listOf(listOf(fi("Bond"), fi("Equity"))))
         result.reported(ReportCode.EQUIVALENT_CLASS_DROPPED).shouldContainExactly(listOf(listOf(fi("Obligation"), fi("Bond"))))
         result.reported(ReportCode.COMPLEMENT_OF_DROPPED).shouldContainExactly(listOf(listOf(fi("NonBond"))))
         result.reported(ReportCode.PROPERTY_CHAIN_DROPPED)
            .shouldContainExactly(listOf(listOf(fi("hasUltimateParent"), fi("hasParent"), fi("hasParent"))))
         // A literal value can't be held in a Taxi annotation as written, so this restriction can't be kept
         result.reported(ReportCode.UNSUPPORTED_RESTRICTION).shouldContainExactly(listOf(listOf(fi("AaaBond"), fi("hasRating"))))
         result.reported(ReportCode.SAME_AS_DROPPED).shouldContainExactly(listOf(listOf(fi("Acme"), fi("AcmeCorp"))))
         result.reported(ReportCode.UNHANDLED_STATEMENT).shouldBeEmpty()
      }

      it("S-03 statements no rule uses are counted, so nothing is lost silently") {
         val result = importTurtle(
            """
            <https://ontology.acme.example/fi/> a owl:Ontology ;
                owl:versionInfo "2026.3" .
            fi:Bond a owl:Class ;
                fi:reviewedBy "J. Smith" .
            """
         )
         // The ontology's header is read for packaging (C-04), so only the unknown property is left over
         result.reported(ReportCode.UNHANDLED_STATEMENT).shouldContainExactly(
            listOf(listOf(fi("Bond"), fi("reviewedBy")))
         )
         result.report.toText() shouldContainLine "UNHANDLED_STATEMENT"
      }
   }
})

private infix fun String.shouldContainLine(text: String) {
   this.lines().any { it.trim().startsWith(text) } shouldBe true
}
