package lang.taxi.generators.rdf

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe

/**
 * Object properties become relationships.  Classes whose restrictions use one take part in it, and an
 * `owl:allValuesFrom` narrows it inside the concept.  Anything else a restriction says is kept as an `@OwlStatement`.
 * Test names start with the spec ID from rdf-to-taxi-by-example.
 */
class LinksSpec : DescribeSpec({
   val classes = """
      fi:FinancialInstrument a owl:Class .
      fi:DebtInstrument a owl:Class ; rdfs:subClassOf fi:FinancialInstrument .
      fi:LegalEntity a owl:Class .
   """
   val concepts = """
      @Iri("https://ontology.acme.example/fi/FinancialInstrument")
      concept FinancialInstrument {}
      @Iri("https://ontology.acme.example/fi/DebtInstrument")
      concept DebtInstrument inherits FinancialInstrument {}
      @Iri("https://ontology.acme.example/fi/LegalEntity")
      concept LegalEntity {}
   """.trimIndent()

   describe("L-01 an object property becomes a relationship") {
      it("L-01 the domain is the source and the range the target, and a functional property's target is optional") {
         importTurtle(
            """
            $classes
            fi:hasIssuer a owl:ObjectProperty , owl:FunctionalProperty ;
                rdfs:label "has issuer"@en ;
                rdfs:domain fi:FinancialInstrument ;
                rdfs:range  fi:LegalEntity .
            """
         ) shouldGenerate """
            $concepts
            [[ has issuer ]]
            @Iri("https://ontology.acme.example/fi/hasIssuer")
            relationship hasIssuer: FinancialInstrument -> LegalEntity?
         """
      }

      it("L-01 a property that isn't functional points to many") {
         importTurtle(
            """
            $classes
            fi:hasGuarantor a owl:ObjectProperty ;
                rdfs:domain fi:FinancialInstrument ;
                rdfs:range  fi:LegalEntity .
            """
         ) shouldGenerate """
            $concepts
            @Iri("https://ontology.acme.example/fi/hasGuarantor")
            relationship hasGuarantor: FinancialInstrument -> LegalEntity[]
         """
      }

      it("L-01 a domain or range that isn't declared is emitted as an empty concept and reported") {
         val result = importTurtle(
            """
            fi:hasIssuer a owl:ObjectProperty ;
                rdfs:domain fi:FinancialInstrument ;
                rdfs:range  party:LegalEntity .
            """
         )
         result.shouldCompileWithoutErrors()
         result.document.relationship("acme.fi.hasIssuer").target!!.toQualifiedName().parameterizedName shouldBe "lang.taxi.Array<acme.party.LegalEntity>"
         result.reported(ReportCode.UNDECLARED_TERM).shouldContainExactly(
            listOf(fi("FinancialInstrument")),
            listOf("https://ontology.acme.example/party/LegalEntity")
         )
      }
   }

   describe("L-01 a term that is both a class and an object property") {
      it("L-01 is imported as a class, and no relationship is written for it, which is reported") {
         val result = importTurtle(
            """
            $classes
            fi:Issuer a owl:Class , owl:ObjectProperty ; rdfs:domain fi:DebtInstrument ; rdfs:range fi:LegalEntity .
            """
         )
         result.shouldCompileWithoutErrors()
         result.document.concept("acme.fi.Issuer")
         result.document.relationships.shouldBeEmpty()
         result.report.entries(ReportCode.RELATIONSHIP_NAME_TAKEN).single().let { entry ->
            entry.iris shouldBe listOf(fi("Issuer"))
            entry.taxiName shouldBe "acme.fi.Issuer"
         }
      }
   }

   describe("L-02 a property with no domain") {
      it("L-02 a property with no domain is written with no source, and reported as DOMAIN_MISSING when no class uses it") {
         val result = importTurtle(
            """
            $classes
            fi:hasParty a owl:ObjectProperty ;
                skos:definition "Relates an agreement or instrument to any entity that plays a role in it."@en ;
                rdfs:range fi:LegalEntity .
            """
         )
         result shouldGenerate """
            $concepts
            [[ Relates an agreement or instrument to any entity that plays a role in it. ]]
            @Iri("https://ontology.acme.example/fi/hasParty")
            relationship hasParty -> LegalEntity[]
         """
         result.reported(ReportCode.DOMAIN_MISSING).shouldContainExactly(listOf(listOf(fi("hasParty"))))
         result.report.entries(ReportCode.DOMAIN_MISSING).single().bucket shouldBe ReportBucket.NEEDS_DECISION
      }

      it("L-02 owl:Thing as the domain or range counts as missing, so the relationship has no source or no target") {
         val result = importTurtle(
            """
            $classes
            fi:hasParty a owl:ObjectProperty ; rdfs:domain owl:Thing ; rdfs:range fi:LegalEntity .
            fi:relatesTo a owl:ObjectProperty ; rdfs:domain fi:FinancialInstrument ; rdfs:range owl:Thing .
            """
         )
         result shouldGenerate """
            $concepts
            @Iri("https://ontology.acme.example/fi/hasParty")
            relationship hasParty -> LegalEntity[]
            @Iri("https://ontology.acme.example/fi/relatesTo")
            relationship relatesTo: FinancialInstrument
         """
         result.reported(ReportCode.DOMAIN_MISSING).shouldContainExactly(listOf(listOf(fi("hasParty"))))
         result.reported(ReportCode.RANGE_MISSING).shouldBeEmpty()
      }

      it("L-02 a class whose restrictions use a property with no domain takes part in it") {
         val result = importTurtle(
            """
            $classes
            fi:hasParty a owl:ObjectProperty ; rdfs:range fi:LegalEntity .
            fi:DebtInstrument rdfs:subClassOf
                [ a owl:Restriction ; owl:onProperty fi:hasParty ; owl:someValuesFrom fi:LegalEntity ] .
            """
         )
         result shouldGenerate """
            @Iri("https://ontology.acme.example/fi/FinancialInstrument")
            concept FinancialInstrument {}
            @Iri("https://ontology.acme.example/fi/DebtInstrument")
            concept DebtInstrument inherits FinancialInstrument {
               @OwlStatement("<https://ontology.acme.example/fi/hasParty> some <https://ontology.acme.example/fi/LegalEntity>")
               hasParty
            }
            @Iri("https://ontology.acme.example/fi/LegalEntity")
            concept LegalEntity {}
            @Iri("https://ontology.acme.example/fi/hasParty")
            relationship hasParty -> LegalEntity[]
         """
         result.reported(ReportCode.DOMAIN_MISSING).shouldBeEmpty()
         result.reported(ReportCode.RELATIONSHIP_PARTICIPATION).shouldContainExactly(listOf(listOf(fi("DebtInstrument"), fi("hasParty"))))
      }

      it("L-02 the profile can name a class to use when the domain or range is missing, and the report says it was used") {
         val result = importTurtle(
            """
            $classes
            fi:Party a owl:Class .
            fi:hasParty a owl:ObjectProperty ; rdfs:range fi:LegalEntity .
            fi:relatesTo a owl:ObjectProperty ; rdfs:domain fi:FinancialInstrument .
            fi:isHeldBy a owl:ObjectProperty ;
                rdfs:domain fi:FinancialInstrument ;
                rdfs:range [ owl:unionOf ( fi:LegalEntity fi:DebtInstrument ) ] .
            """,
            acmeProfile.copy(missingDomain = fi("Party"), missingRange = fi("Party"))
         )
         result shouldGenerate """
            $concepts
            @Iri("https://ontology.acme.example/fi/Party")
            concept Party {}
            @Iri("https://ontology.acme.example/fi/hasParty")
            relationship hasParty: Party -> LegalEntity[]
            @Iri("https://ontology.acme.example/fi/relatesTo")
            relationship relatesTo: FinancialInstrument -> Party[]
            @Iri("https://ontology.acme.example/fi/isHeldBy")
            @OwlStatement("Range: <https://ontology.acme.example/fi/LegalEntity> or <https://ontology.acme.example/fi/DebtInstrument>")
            relationship isHeldBy: FinancialInstrument -> Party[]
         """
         result.report.entries(ReportCode.DOMAIN_MISSING).single().detail!!.shouldContain("missingDomain (Party) was used")
         result.report.entries(ReportCode.RANGE_MISSING).single().detail!!.shouldContain("missingRange (Party) was used")
         result.report.entries(ReportCode.UNION_RANGE_DROPPED).single().detail!!.shouldContain("missingRange (Party) was used")
      }

      it("L-02 a fallback class that isn't in the ontology is an error") {
         shouldThrow<RdfImportException> {
            importTurtle(classes, acmeProfile.copy(missingDomain = fi("Party")))
         }.message!!.shouldContain("missingDomain: https://ontology.acme.example/fi/Party isn't in the ontology")
      }

      it("L-02 a fallback class that won't be a concept is an error") {
         val ontology = """
            $classes
            fi:Bond a owl:Class ; rdfs:subClassOf owl:Thing .
            fi:Currency a owl:Class ; owl:oneOf ( fi:USD fi:EUR ) .
         """
         shouldThrow<RdfImportException> {
            importTurtle(ontology, acmeProfile.copy(missingRange = fi("Currency")))
         }.message!!.shouldContain("missingRange: https://ontology.acme.example/fi/Currency is an enum or a collapsed class")
         shouldThrow<RdfImportException> {
            importTurtle(ontology, acmeProfile.copy(missingDomain = "http://www.w3.org/2002/07/owl#Thing"))
         }.message!!.shouldContain("missingDomain: http://www.w3.org/2002/07/owl#Thing is a built-in class or a datatype")
      }

      it("L-02 a property with several domains uses the first in IRI order, and is reported") {
         val result = importTurtle(
            """
            $classes
            fi:hasIssuer a owl:ObjectProperty ;
                rdfs:domain fi:FinancialInstrument , fi:DebtInstrument ;
                rdfs:range fi:LegalEntity .
            """
         )
         result shouldGenerate """
            $concepts
            @Iri("https://ontology.acme.example/fi/hasIssuer")
            relationship hasIssuer: DebtInstrument -> LegalEntity[]
         """
         result.reported(ReportCode.MULTIPLE_DOMAINS)
            .shouldContainExactly(listOf(listOf(fi("hasIssuer"), fi("DebtInstrument"), fi("FinancialInstrument"))))
      }
   }

   describe("L-03 a restriction narrows a relationship inside a concept") {
      val issuer = """
         $classes
         fi:hasIssuer a owl:ObjectProperty , owl:FunctionalProperty ;
             rdfs:domain fi:FinancialInstrument ;
             rdfs:range  fi:LegalEntity .
         fi:BondIssuer a owl:Class ;
             rdfs:subClassOf fi:LegalEntity .
      """
      val issuerTaxi = """
         $concepts
         @Iri("https://ontology.acme.example/fi/hasIssuer")
         relationship hasIssuer: FinancialInstrument -> LegalEntity?
         @Iri("https://ontology.acme.example/fi/BondIssuer")
         concept BondIssuer inherits LegalEntity {}
      """.trimIndent()

      it("L-03 an allValuesFrom restriction narrows the target, keeping the relationship's cardinality") {
         importTurtle(
            """
            $issuer
            fi:Bond rdfs:subClassOf fi:DebtInstrument ,
                [ a owl:Restriction ;
                  owl:onProperty fi:hasIssuer ;
                  owl:allValuesFrom fi:BondIssuer ] .
            """
         ) shouldGenerate """
            $issuerTaxi
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond inherits DebtInstrument {
               hasIssuer -> BondIssuer?
            }
         """
      }

      it("L-03 a qualified cardinality on a class other than the range only counts values of that class, so is kept as an axiom (P-02)") {
         importTurtle(
            """
            $issuer
            fi:Bond rdfs:subClassOf fi:DebtInstrument ,
                [ a owl:Restriction ;
                  owl:onProperty fi:hasIssuer ;
                  owl:onClass fi:BondIssuer ;
                  owl:qualifiedCardinality "1"^^xsd:nonNegativeInteger ] .
            """
         ) shouldGenerate """
            $issuerTaxi
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond inherits DebtInstrument {
               @OwlStatement("<https://ontology.acme.example/fi/hasIssuer> exactly 1 <https://ontology.acme.example/fi/BondIssuer>")
               hasIssuer
            }
         """
      }

      it("L-03 an existential restriction doesn't narrow: the class takes part, and the axiom is kept (P-01)") {
         val result = importTurtle(
            """
            $classes
            fi:hasGuarantor a owl:ObjectProperty .
            fi:Bond rdfs:subClassOf fi:DebtInstrument ,
                [ a owl:Restriction ; owl:onProperty fi:hasGuarantor ; owl:someValuesFrom fi:LegalEntity ] .
            """
         )
         result shouldGenerate """
            $concepts
            @Iri("https://ontology.acme.example/fi/hasGuarantor")
            relationship hasGuarantor
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond inherits DebtInstrument {
               @OwlStatement("<https://ontology.acme.example/fi/hasGuarantor> some <https://ontology.acme.example/fi/LegalEntity>")
               hasGuarantor
            }
         """
         result.reported(ReportCode.OWL_STATEMENT_PRESERVED).shouldContainExactly(listOf(listOf(fi("Bond"), fi("hasGuarantor"))))
      }

      it("L-03 a value restriction and a nested restriction are kept as axioms (P-03, P-04)") {
         importTurtle(
            """
            $classes
            fi:Syndicate a owl:Class .
            fi:hasIssuer a owl:ObjectProperty ; rdfs:range fi:LegalEntity .
            fi:isMemberOf a owl:ObjectProperty .
            fi:Acme a owl:NamedIndividual , fi:LegalEntity .
            fi:AcmeBond rdfs:subClassOf fi:DebtInstrument ,
                [ a owl:Restriction ; owl:onProperty fi:hasIssuer ; owl:hasValue fi:Acme ] ,
                [ a owl:Restriction ; owl:onProperty fi:hasIssuer ;
                  owl:someValuesFrom [ a owl:Restriction ; owl:onProperty fi:isMemberOf ; owl:allValuesFrom fi:Syndicate ] ] .
            """
         ).document.concept("acme.fi.AcmeBond").participations.single().annotations.map { it.parameters["value"] }.shouldContainExactly(
            "<${fi("hasIssuer")}> value <${fi("Acme")}>",
            "<${fi("hasIssuer")}> some (<${fi("isMemberOf")}> only <${fi("Syndicate")}>)"
         )
      }

      it("L-03 a union in an owl:allValuesFrom can't be a narrowing, so is kept as an axiom (P-04)") {
         importTurtle(
            """
            $classes
            fi:Bank a owl:Class ; rdfs:subClassOf fi:LegalEntity .
            fi:Fund a owl:Class ; rdfs:subClassOf fi:LegalEntity .
            fi:isHeldBy a owl:ObjectProperty ; rdfs:range fi:LegalEntity .
            fi:Bond rdfs:subClassOf fi:DebtInstrument ,
                [ a owl:Restriction ; owl:onProperty fi:isHeldBy ; owl:allValuesFrom [ owl:unionOf ( fi:Bank fi:Fund ) ] ] .
            """
         ) shouldGenerate """
            $concepts
            @Iri("https://ontology.acme.example/fi/Bank")
            concept Bank inherits LegalEntity {}
            @Iri("https://ontology.acme.example/fi/Fund")
            concept Fund inherits LegalEntity {}
            @Iri("https://ontology.acme.example/fi/isHeldBy")
            relationship isHeldBy -> LegalEntity[]
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond inherits DebtInstrument {
               @OwlStatement("<https://ontology.acme.example/fi/isHeldBy> only (<https://ontology.acme.example/fi/Bank> or <https://ontology.acme.example/fi/Fund>)")
               isHeldBy
            }
         """
      }

      it("L-03 an owl:allValuesFrom on a property with no range narrows it for the class") {
         importTurtle(
            """
            $classes
            fi:isIssuedBy a owl:ObjectProperty .
            fi:Bond rdfs:subClassOf fi:DebtInstrument ,
                [ a owl:Restriction ; owl:onProperty fi:isIssuedBy ; owl:allValuesFrom fi:LegalEntity ] .
            """
         ) shouldGenerate """
            $concepts
            @Iri("https://ontology.acme.example/fi/isIssuedBy")
            relationship isIssuedBy
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond inherits DebtInstrument {
               isIssuedBy -> LegalEntity[]
            }
         """
      }

      it("L-03 a qualified maximum on a class other than the range is kept as an axiom") {
         val result = importTurtle(
            """
            $issuer
            fi:Bond rdfs:subClassOf fi:DebtInstrument ,
                [ a owl:Restriction ;
                  owl:onProperty fi:hasIssuer ;
                  owl:onClass fi:BondIssuer ;
                  owl:maxQualifiedCardinality "0"^^xsd:nonNegativeInteger ] .
            """
         )
         result shouldGenerate """
            $issuerTaxi
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond inherits DebtInstrument {
               @OwlStatement("<https://ontology.acme.example/fi/hasIssuer> max 0 <https://ontology.acme.example/fi/BondIssuer>")
               hasIssuer
            }
         """
         result.reported(ReportCode.UNSUPPORTED_RESTRICTION).shouldBeEmpty()
         result.reported(ReportCode.CARDINALITY_ZERO).shouldBeEmpty()
      }

      it("L-03 a qualified maximum on the range limits every value") {
         importTurtle(
            """
            $classes
            fi:hasGuarantor a owl:ObjectProperty ;
                rdfs:domain fi:FinancialInstrument ;
                rdfs:range  fi:LegalEntity .
            fi:Bond rdfs:subClassOf fi:DebtInstrument ,
                [ a owl:Restriction ;
                  owl:onProperty fi:hasGuarantor ;
                  owl:onClass fi:LegalEntity ;
                  owl:maxQualifiedCardinality "1"^^xsd:nonNegativeInteger ] .
            """
         ) shouldGenerate """
            $concepts
            @Iri("https://ontology.acme.example/fi/hasGuarantor")
            relationship hasGuarantor: FinancialInstrument -> LegalEntity[]
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond inherits DebtInstrument {
               hasGuarantor -> LegalEntity?
            }
         """
      }

      it("L-03 a restriction that only states a cardinality narrows the cardinality, keeping the target") {
         importTurtle(
            """
            $issuer
            fi:Bond rdfs:subClassOf fi:DebtInstrument ,
                [ a owl:Restriction ; owl:onProperty fi:hasIssuer ; owl:cardinality 1 ] .
            """
         ) shouldGenerate """
            $issuerTaxi
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond inherits DebtInstrument {
               hasIssuer -> LegalEntity
            }
         """
      }

      it("L-03 a restriction that says nothing new lists the relationship without narrowing it, and is counted") {
         val result = importTurtle(
            """
            $issuer
            fi:Bond rdfs:subClassOf fi:DebtInstrument ,
                [ a owl:Restriction ; owl:onProperty fi:hasIssuer ; owl:allValuesFrom fi:LegalEntity ] .
            """
         )
         result shouldGenerate """
            $issuerTaxi
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond inherits DebtInstrument {
               hasIssuer
            }
         """
         result.reported(ReportCode.RESTRICTION_REDUNDANT).shouldContainExactly(listOf(listOf(fi("Bond"), fi("hasIssuer"))))
      }

      it("L-03 a class the relationship doesn't start from takes part in it by narrowing it (A-04)") {
         val result = importTurtle(
            """
            $issuer
            fi:Loan a owl:Class ; rdfs:subClassOf
                [ a owl:Restriction ; owl:onProperty fi:hasIssuer ; owl:allValuesFrom fi:BondIssuer ] .
            """
         )
         result shouldGenerate """
            $issuerTaxi
            @Iri("https://ontology.acme.example/fi/Loan")
            concept Loan {
               hasIssuer -> BondIssuer?
            }
         """
         result.reported(ReportCode.RELATIONSHIP_REFINEMENT_CONFLICT).shouldBeEmpty()
      }

      it("L-03 a narrowing to a class that isn't the target or a sub-class of it is kept as an axiom, and reported (C13)") {
         val result = importTurtle(
            """
            $issuer
            fi:Bond rdfs:subClassOf fi:DebtInstrument ,
                [ a owl:Restriction ; owl:onProperty fi:hasIssuer ; owl:allValuesFrom fi:DebtInstrument ] .
            """
         )
         result shouldGenerate """
            $issuerTaxi
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond inherits DebtInstrument {
               @OwlStatement("<https://ontology.acme.example/fi/hasIssuer> only <https://ontology.acme.example/fi/DebtInstrument>")
               hasIssuer
            }
         """
         result.reported(ReportCode.RELATIONSHIP_REFINEMENT_CONFLICT).shouldContainExactly(listOf(listOf(fi("Bond"), fi("hasIssuer"))))
      }

      it("L-03 a narrowing that would widen the cardinality is kept as an axiom, and reported (C14)") {
         val result = importTurtle(
            """
            $classes
            fi:hasGuarantor a owl:ObjectProperty ;
                rdfs:domain fi:FinancialInstrument ;
                rdfs:range  fi:LegalEntity .
            fi:DebtInstrument rdfs:subClassOf
                [ a owl:Restriction ; owl:onProperty fi:hasGuarantor ; owl:maxCardinality 1 ] .
            fi:Bond rdfs:subClassOf fi:DebtInstrument ,
                [ a owl:Restriction ; owl:onProperty fi:hasGuarantor ; owl:minCardinality 2 ] .
            """
         )
         result shouldGenerate """
            @Iri("https://ontology.acme.example/fi/FinancialInstrument")
            concept FinancialInstrument {}
            @Iri("https://ontology.acme.example/fi/DebtInstrument")
            concept DebtInstrument inherits FinancialInstrument {
               hasGuarantor -> LegalEntity?
            }
            @Iri("https://ontology.acme.example/fi/LegalEntity")
            concept LegalEntity {}
            @Iri("https://ontology.acme.example/fi/hasGuarantor")
            relationship hasGuarantor: FinancialInstrument -> LegalEntity[]
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond inherits DebtInstrument {
               @OwlStatement("<https://ontology.acme.example/fi/hasGuarantor> min 2")
               hasGuarantor
            }
         """
         result.reported(ReportCode.RELATIONSHIP_REFINEMENT_CONFLICT).shouldContainExactly(listOf(listOf(fi("Bond"), fi("hasGuarantor"))))
      }

      it("L-03 when parents narrow a relationship along one line of inheritance, the child restates the most specific (C15)") {
         importTurtle(
            """
            $issuer
            fi:RegulatedIssuer a owl:Class ; rdfs:subClassOf fi:LegalEntity .
            fi:RegulatedBondIssuer a owl:Class ; rdfs:subClassOf fi:BondIssuer .
            fi:Bond rdfs:subClassOf fi:DebtInstrument ,
                [ a owl:Restriction ; owl:onProperty fi:hasIssuer ; owl:allValuesFrom fi:BondIssuer ] .
            fi:RegulatedInstrument rdfs:subClassOf fi:FinancialInstrument ,
                [ a owl:Restriction ; owl:onProperty fi:hasIssuer ; owl:allValuesFrom fi:RegulatedBondIssuer ] .
            fi:RegulatedBond rdfs:subClassOf fi:Bond , fi:RegulatedInstrument .
            """
         ) shouldGenerate """
            $issuerTaxi
            @Iri("https://ontology.acme.example/fi/RegulatedIssuer")
            concept RegulatedIssuer inherits LegalEntity {}
            @Iri("https://ontology.acme.example/fi/RegulatedBondIssuer")
            concept RegulatedBondIssuer inherits BondIssuer {}
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond inherits DebtInstrument {
               hasIssuer -> BondIssuer?
            }
            @Iri("https://ontology.acme.example/fi/RegulatedInstrument")
            concept RegulatedInstrument inherits FinancialInstrument {
               hasIssuer -> RegulatedBondIssuer?
            }
            @Iri("https://ontology.acme.example/fi/RegulatedBond")
            concept RegulatedBond inherits Bond, RegulatedInstrument {
               hasIssuer -> RegulatedBondIssuer?
            }
         """
      }

      it("L-03 when parents narrow a relationship to unrelated classes, their narrowings are kept as axioms and reported (C15)") {
         val result = importTurtle(
            """
            $issuer
            fi:RegulatedIssuer a owl:Class ; rdfs:subClassOf fi:LegalEntity .
            fi:Bond rdfs:subClassOf fi:DebtInstrument ,
                [ a owl:Restriction ; owl:onProperty fi:hasIssuer ; owl:allValuesFrom fi:BondIssuer ] .
            fi:RegulatedInstrument rdfs:subClassOf fi:FinancialInstrument ,
                [ a owl:Restriction ; owl:onProperty fi:hasIssuer ; owl:allValuesFrom fi:RegulatedIssuer ] .
            fi:RegulatedBond rdfs:subClassOf fi:Bond , fi:RegulatedInstrument .
            """
         )
         result shouldGenerate """
            $issuerTaxi
            @Iri("https://ontology.acme.example/fi/RegulatedIssuer")
            concept RegulatedIssuer inherits LegalEntity {}
            @Iri("https://ontology.acme.example/fi/Bond")
            concept Bond inherits DebtInstrument {
               @OwlStatement("<https://ontology.acme.example/fi/hasIssuer> only <https://ontology.acme.example/fi/BondIssuer>")
               hasIssuer
            }
            @Iri("https://ontology.acme.example/fi/RegulatedInstrument")
            concept RegulatedInstrument inherits FinancialInstrument {
               @OwlStatement("<https://ontology.acme.example/fi/hasIssuer> only <https://ontology.acme.example/fi/RegulatedIssuer>")
               hasIssuer
            }
            @Iri("https://ontology.acme.example/fi/RegulatedBond")
            concept RegulatedBond inherits Bond, RegulatedInstrument {}
         """
         result.reported(ReportCode.RELATIONSHIP_REFINEMENT_CONFLICT).shouldContainExactly(
            listOf(listOf(fi("RegulatedBond"), fi("hasIssuer"), fi("Bond"), fi("RegulatedInstrument")))
         )
      }

      it("L-03 a restriction on a property that isn't imported as a relationship is kept on the concept") {
         val result = importTurtle(
            """
            $classes
            fi:Issuer a owl:Class , owl:ObjectProperty ; rdfs:range fi:LegalEntity .
            fi:DebtInstrument rdfs:subClassOf
                [ a owl:Restriction ; owl:onProperty fi:Issuer ; owl:someValuesFrom fi:LegalEntity ] .
            """
         )
         result.shouldCompileWithoutErrors()
         result.document.concept("acme.fi.DebtInstrument").annotations.map { it.parameters["value"] }.shouldContainExactly(
            fi("DebtInstrument"),
            "<${fi("Issuer")}> some <${fi("LegalEntity")}>"
         )
      }
   }

   describe("L-04 sub-properties of links are flattened") {
      it("L-04 each sub-property is its own relationship, taking the parent's domain and range when it has none") {
         val result = importTurtle(
            """
            $classes
            fi:hasParty a owl:ObjectProperty ;
                rdfs:range fi:LegalEntity .

            fi:hasIssuer a owl:ObjectProperty ;
                rdfs:subPropertyOf fi:hasParty ;
                rdfs:domain fi:FinancialInstrument .

            fi:hasGuarantor a owl:ObjectProperty ;
                rdfs:subPropertyOf fi:hasParty ;
                rdfs:domain fi:FinancialInstrument .
            """
         )
         result shouldGenerate """
            $concepts
            @Iri("https://ontology.acme.example/fi/hasParty")
            relationship hasParty -> LegalEntity[]

            @Iri("https://ontology.acme.example/fi/hasIssuer")
            relationship hasIssuer: FinancialInstrument -> LegalEntity[]

            @Iri("https://ontology.acme.example/fi/hasGuarantor")
            relationship hasGuarantor: FinancialInstrument -> LegalEntity[]
         """
         result.reported(ReportCode.DOMAIN_MISSING).shouldContainExactly(listOf(listOf(fi("hasParty"))))
         result.report.entries(ReportCode.OBJECT_SUBPROPERTY_DROPPED).size shouldBe 2
         result.reported(ReportCode.OBJECT_SUBPROPERTY_DROPPED).shouldContainExactly(
            listOf(fi("hasGuarantor"), fi("hasParty")),
            listOf(fi("hasIssuer"), fi("hasParty"))
         )
      }

      it("L-04 a sub-property takes the parent's domain when it has none") {
         importTurtle(
            """
            $classes
            fi:hasParty a owl:ObjectProperty ; rdfs:domain fi:FinancialInstrument ; rdfs:range fi:LegalEntity .
            fi:hasIssuer a owl:ObjectProperty ; rdfs:subPropertyOf fi:hasParty .
            """
         ) shouldGenerate """
            $concepts
            @Iri("https://ontology.acme.example/fi/hasParty")
            relationship hasParty: FinancialInstrument -> LegalEntity[]
            @Iri("https://ontology.acme.example/fi/hasIssuer")
            relationship hasIssuer: FinancialInstrument -> LegalEntity[]
         """
      }
   }

   describe("L-05 inverses become two separate relationships") {
      it("L-05 an inverse with no domain or range takes them from the other side, swapped, and points to many") {
         val result = importTurtle(
            """
            $classes
            fi:hasIssuer a owl:ObjectProperty , owl:FunctionalProperty ;
                rdfs:domain fi:FinancialInstrument ;
                rdfs:range  fi:LegalEntity .
            fi:isIssuerOf a owl:ObjectProperty ;
                owl:inverseOf fi:hasIssuer .
            """
         )
         result shouldGenerate """
            $concepts
            @Iri("https://ontology.acme.example/fi/hasIssuer")
            relationship hasIssuer: FinancialInstrument -> LegalEntity?

            @Iri("https://ontology.acme.example/fi/isIssuerOf")
            relationship isIssuerOf: LegalEntity -> FinancialInstrument[]
         """
         result.reported(ReportCode.INVERSE_DROPPED).shouldContainExactly(listOf(listOf(fi("hasIssuer"), fi("isIssuerOf"))))
      }

      it("L-05 an end found through an inverse can come from the other end of the same property") {
         val result = importTurtle(
            """
            fi:Bond a owl:Class .
            fi:relatesTo a owl:ObjectProperty ; owl:inverseOf fi:relatedFrom ; rdfs:range fi:Bond .
            fi:relatedFrom a owl:ObjectProperty ; rdfs:subPropertyOf fi:relatesTo .
            """
         )
         result.reported(ReportCode.DOMAIN_MISSING).shouldBeEmpty()
         result.document.relationship("acme.fi.relatesTo").source?.qualifiedName shouldBe "acme.fi.Bond"
         result.document.relationship("acme.fi.relatedFrom").source?.qualifiedName shouldBe "acme.fi.Bond"
      }

      it("L-05 an inverse stated from either side is counted once") {
         val result = importTurtle(
            """
            $classes
            fi:hasIssuer a owl:ObjectProperty ; rdfs:domain fi:FinancialInstrument ; rdfs:range fi:LegalEntity ;
                owl:inverseOf fi:isIssuerOf .
            fi:isIssuerOf a owl:ObjectProperty ; owl:inverseOf fi:hasIssuer .
            """
         )
         result.shouldCompileWithoutErrors()
         result.reported(ReportCode.INVERSE_DROPPED).shouldHaveSize(1)
      }
   }
})
