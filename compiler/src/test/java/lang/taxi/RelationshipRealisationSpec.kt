package lang.taxi

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import lang.taxi.ontology.Cardinality
import lang.taxi.ontology.EffectiveSignature
import lang.taxi.ontology.RelationshipRealisation
import lang.taxi.ontology.SatisfactionFailure

/**
 * Models realising relationships, and concepts restricting them.
 * Test names start with the rule (eg: R7, C13) or test number from the ontology primitives spec, where one applies.
 */
class RelationshipRealisationSpec : DescribeSpec({
   val scalars = """
      type PersonId inherits String
      type FirstName inherits String
      type LastName inherits String
      type EmailAddress inherits String
      type LegalEntityId inherits String
      type LegalEntityName inherits String
   """.trimIndent()

   val schema = """
      $scalars
      concept Person { FirstName, LastName }
      concept LegalEntity { LegalEntityId, LegalEntityName }
      relationship worksFor: Person -> LegalEntity?
      relationship banksWith: Person -> LegalEntity[]
      relationship employedBy: Person -> LegalEntity
      model Employer satisfies LegalEntity { lei: LegalEntityId, legalName: LegalEntityName }
      model Bank satisfies LegalEntity { lei: LegalEntityId, name: LegalEntityName }
   """.trimIndent()

   // The ontology from example C in the spec
   val securities = """
      type Isin inherits String
      type SecurityName inherits String
      type CouponRate inherits Decimal
      type MaturityDate inherits Date
      type CreditRating inherits String
      type LegalEntityId inherits String
      type LegalEntityName inherits String
      type Price inherits Decimal

      concept Security { Isin, SecurityName }
      concept Issuer   { LegalEntityId, LegalEntityName }
      relationship hasIssuer: Security -> Issuer?

      concept BondIssuer inherits Issuer { CreditRating }
   """.trimIndent()

   val bond = """
      $securities
      concept Bond inherits Security {
          CouponRate, MaturityDate,
          hasIssuer -> BondIssuer
      }
   """.trimIndent()

   fun TaxiDocument.realisation(model: String, relationship: String): RelationshipRealisation {
      return this.satisfaction.realisationOf(this.model(model), this.relationship(relationship))
         .fold({ failures -> throw AssertionError("Expected $model to realise $relationship, but: $failures") }, { it })
   }

   fun TaxiDocument.realisers(relationship: String): List<Pair<String, String?>> {
      return this.satisfaction.realisers(this.relationship(relationship))
         .map { it.model.qualifiedName to it.targetPath?.dottedPath }
   }

   fun TaxiDocument.signature(relationship: String, vararg concepts: String): EffectiveSignature {
      return this.satisfaction.effectiveSignature(this.relationship(relationship), concepts.map { this.concept(it) })
   }

   fun List<CompilationError>.withCode(errorCode: ErrorCodes): List<CompilationError> {
      shouldHaveErrorCode(errorCode)
      return filter { it.errorCode == errorCode.errorCode }
   }

   describe("28. nested realisation") {
      it("28. records the field that holds the target") {
         val doc = """
            $schema
            model Employee satisfies Person, worksFor {
               first: FirstName
               last: LastName
               employer: Employer?
            }
         """.compiled()
         doc.realisation("Employee", "worksFor").targetPath!!.dottedPath.shouldBe("employer")
         doc.realisers("worksFor").shouldContainExactly("Employee" to "employer")
      }

      it("28. finds the target inside an inline type") {
         val doc = """
            $schema
            model Employee satisfies Person, worksFor {
               first: FirstName
               last: LastName
               job: {
                  employer: Employer
               }
            }
         """.compiled()
         doc.realisation("Employee", "worksFor").targetPath!!.dottedPath.shouldBe("job.employer")
      }
   }

   describe("29. flat realisation") {
      val doc = """
         $schema
         model EmploymentRecord satisfies worksFor {
            first: FirstName
            last: LastName
            legalName: LegalEntityName
            lei: LegalEntityId
         }
      """.compiled()

      it("29. records no target path") {
         doc.realisation("EmploymentRecord", "worksFor").targetPath.shouldBeNull()
         doc.realisers("worksFor").shouldContainExactly("EmploymentRecord" to null)
      }

      it("R4, 29. satisfying a relationship implies satisfying its source") {
         doc.satisfaction.declaredConcepts(doc.model("EmploymentRecord")).map { it.qualifiedName }
            .shouldContainExactly("Person")
         doc.satisfaction.satisfies(doc.model("EmploymentRecord"), doc.concept("Person")).shouldBe(true)
         doc.satisfaction.satisfiers(doc.concept("Person")).map { it.qualifiedName }.shouldContainExactly("EmploymentRecord")
      }

      it("R4. satisfying a relationship doesn't imply satisfying its target") {
         doc.satisfaction.satisfies(doc.model("EmploymentRecord"), doc.concept("LegalEntity")).shouldBe(false)
         doc.satisfaction.satisfiers(doc.concept("LegalEntity")).map { it.qualifiedName }
            .shouldContainExactlyInAnyOrder("Employer", "Bank")
      }

      it("R4. listing the source alongside the relationship is permitted") {
         """
            $schema
            model EmploymentRecord satisfies Person, worksFor {
               first: FirstName
               last: LastName
               legalName: LegalEntityName
               lei: LegalEntityId
            }
         """.validated().errors().shouldBeEmpty()
      }

      it("R4. a model that satisfies a relationship can bind members of the source concept") {
         val doc = """
            $schema
            model EmploymentRecord satisfies worksFor {
               first: FirstName satisfies Person::FirstName
               nickname: FirstName
               last: LastName
               legalName: LegalEntityName
               lei: LegalEntityId
            }
         """.compiled()
         doc.realisation("EmploymentRecord", "worksFor").targetPath.shouldBeNull()
      }
   }

   describe("R5, 30. the model must satisfy the source") {
      it("R5, 30. reports a model that doesn't satisfy the source") {
         val errors = """
            $schema
            model Employee satisfies worksFor {
               first: FirstName
               employer: Employer?
            }
         """.validated().withCode(ErrorCodes.RELATIONSHIP_SOURCE_NOT_SATISFIED)
         errors.single().detailMessage.shouldContain("no field provides LastName")
      }
   }

   describe("R6, 30. the model must hold the target") {
      it("R6, 30. reports a model with no field that satisfies the target") {
         """
            $schema
            model Company { lei: LegalEntityId }
            model Employee satisfies worksFor {
               first: FirstName
               last: LastName
               employer: Company?
            }
         """.validated().shouldHaveErrorCode(ErrorCodes.RELATIONSHIP_TARGET_NOT_SATISFIED)
      }

      it("30. a flat model can't hold a collection target") {
         val errors = """
            $schema
            model BankingRecord satisfies banksWith {
               first: FirstName
               last: LastName
               legalName: LegalEntityName
               lei: LegalEntityId
            }
         """.validated().withCode(ErrorCodes.RELATIONSHIP_TARGET_NOT_SATISFIED)
         errors.single().detailMessage.shouldContain("can't hold a collection target")
      }

      it("30. a collection target is held by a collection field") {
         val doc = """
            $schema
            model Customer satisfies banksWith {
               first: FirstName
               last: LastName
               banks: Bank[]
            }
         """.compiled()
         doc.realisation("Customer", "banksWith").targetPath!!.dottedPath.shouldBe("banks")
      }
   }

   describe("R7, 30. the target field's cardinality must match the relationship's") {
      fun customer(target: String, field: String) = """
         $schema
         model Customer satisfies $target {
            first: FirstName
            last: LastName
            entity: $field
         }
      """

      it("R7, 30. a single field can't hold a collection target") {
         customer("banksWith", "Employer").validated()
            .shouldHaveErrorCode(ErrorCodes.RELATIONSHIP_TARGET_CARDINALITY_MISMATCH)
      }

      it("R7. an optional field can't hold a collection target") {
         customer("banksWith", "Employer?").validated()
            .shouldHaveErrorCode(ErrorCodes.RELATIONSHIP_TARGET_CARDINALITY_MISMATCH)
      }

      it("R7. an optional field can't hold a required target") {
         customer("employedBy", "Employer?").validated()
            .shouldHaveErrorCode(ErrorCodes.RELATIONSHIP_TARGET_CARDINALITY_MISMATCH)
      }

      it("R7. a collection field can't hold a single target") {
         customer("worksFor", "Employer[]").validated()
            .shouldHaveErrorCode(ErrorCodes.RELATIONSHIP_TARGET_CARDINALITY_MISMATCH)
      }

      it("R7. a required field holds a required or optional target") {
         customer("employedBy", "Employer").validated().errors().shouldBeEmpty()
         customer("worksFor", "Employer").validated().errors().shouldBeEmpty()
      }

      it("R7. an optional field holds an optional target") {
         customer("worksFor", "Employer?").validated().errors().shouldBeEmpty()
      }
   }

   describe("R8, 31. the target must be unambiguous") {
      it("R8, 31. reports two fields that could hold the target") {
         val errors = """
            $schema
            model Employee satisfies worksFor {
               first: FirstName
               last: LastName
               employer: Employer?
               bank: Bank?
            }
         """.validated().withCode(ErrorCodes.RELATIONSHIP_TARGET_AMBIGUOUS)
         errors.single().detailMessage.shouldContain("employer: Employer?")
         errors.single().detailMessage.shouldContain("bank: Bank?")
         errors.single().detailMessage.shouldContain("Resolve with 'satisfies worksFor'")
      }

      it("R8. reports a model that holds the target both nested and flat") {
         val errors = """
            $schema
            model Employee satisfies worksFor {
               first: FirstName
               last: LastName
               lei: LegalEntityId
               legalName: LegalEntityName
               employer: Employer?
            }
         """.validated().withCode(ErrorCodes.RELATIONSHIP_TARGET_AMBIGUOUS)
         errors.single().detailMessage.shouldContain("the model's own fields")
      }

      it("R8. collection targets must be unambiguous too") {
         """
            $schema
            model Customer satisfies banksWith {
               first: FirstName
               last: LastName
               banks: Bank[]
               lenders: Bank[]
            }
         """.validated().shouldHaveErrorCode(ErrorCodes.RELATIONSHIP_TARGET_AMBIGUOUS)
      }

      it("31. a field binding chooses the target") {
         val doc = """
            $schema
            model Employee satisfies worksFor {
               first: FirstName
               last: LastName
               employer: Employer? satisfies worksFor
               bank: Bank?
            }
         """.compiled()
         doc.realisation("Employee", "worksFor").targetPath!!.dottedPath.shouldBe("employer")
      }

      it("31. a field binding chooses the nested target over a flat one") {
         val doc = """
            $schema
            model Employee satisfies worksFor {
               first: FirstName
               last: LastName
               lei: LegalEntityId
               legalName: LegalEntityName
               employer: Employer? satisfies worksFor
            }
         """.compiled()
         doc.realisation("Employee", "worksFor").targetPath!!.dottedPath.shouldBe("employer")
      }
   }

   describe("R9. a model can realise several relationships") {
      it("R9. realises each relationship it declares") {
         val doc = """
            $schema
            model Customer satisfies worksFor, banksWith {
               first: FirstName
               last: LastName
               employer: Employer?
               banks: Bank[]
            }
         """.compiled()
         doc.realisation("Customer", "worksFor").targetPath!!.dottedPath.shouldBe("employer")
         doc.realisation("Customer", "banksWith").targetPath!!.dottedPath.shouldBe("banks")
      }
   }

   describe("R10, 32. realisation must be declared") {
      val doc = """
         $schema
         model Employee satisfies Person {
            first: FirstName
            last: LastName
            employer: Employer?
         }
         model EmploymentRecord {
            first: FirstName
            last: LastName
            legalName: LegalEntityName
            lei: LegalEntityId
         }
      """.compiled()

      it("R10, 32. a model that holds both ends without declaring the relationship doesn't realise it") {
         doc.realisers("worksFor").shouldBeEmpty()
         doc.satisfaction.realisationOf(doc.model("Employee"), doc.relationship("worksFor"))
            .fold({ it }, { null }).shouldBe(listOf(SatisfactionFailure.NotDeclared))
         doc.satisfaction.realises(doc.model("EmploymentRecord"), doc.relationship("worksFor")).shouldBe(false)
      }

      it("R10. a model that declares the relationship does realise it") {
         """
            $schema
            model Employee satisfies Person, worksFor {
               first: FirstName
               last: LastName
               employer: Employer?
            }
         """.compiled().realisers("worksFor").shouldContainExactly("Employee" to "employer")
      }
   }

   describe("R11, 31. a field binding needs the relationship in the model's satisfies list") {
      it("R11, 31. reports a binding in a model that satisfies other things") {
         """
            $schema
            model Employee satisfies Person {
               first: FirstName
               last: LastName
               employer: Employer? satisfies worksFor
            }
         """.validated().shouldHaveErrorCode(ErrorCodes.RELATIONSHIP_BINDING_WITHOUT_SATISFIES)
      }

      it("R11. reports a binding in a model that doesn't declare satisfies") {
         """
            $schema
            model Employee {
               employer: Employer? satisfies worksFor
            }
         """.validated().shouldHaveErrorCode(ErrorCodes.RELATIONSHIP_BINDING_WITHOUT_SATISFIES)
      }
   }

   describe("R12, 31. the bound field must be able to hold the target") {
      it("R12, 31. rejects a scalar field") {
         """
            $schema
            model Employee satisfies worksFor {
               first: FirstName
               last: LastName
               employerId: LegalEntityId satisfies worksFor
            }
         """.validated().shouldHaveErrorCode(ErrorCodes.RELATIONSHIP_BINDING_TARGET_MISMATCH)
      }

      it("R12. rejects a model that doesn't satisfy the target") {
         """
            $schema
            model Company { lei: LegalEntityId }
            model Employee satisfies worksFor {
               first: FirstName
               last: LastName
               employer: Company? satisfies worksFor
            }
         """.validated().shouldHaveErrorCode(ErrorCodes.RELATIONSHIP_BINDING_TARGET_MISMATCH)
      }

      it("R12. rejects a field with the wrong cardinality") {
         """
            $schema
            model Employee satisfies worksFor {
               first: FirstName
               last: LastName
               employers: Employer[] satisfies worksFor
            }
         """.validated().shouldHaveErrorCode(ErrorCodes.RELATIONSHIP_BINDING_TARGET_MISMATCH)
      }
   }

   describe("R13, 31. a relationship can be bound once") {
      it("R13, 31. reports a relationship bound on two fields") {
         """
            $schema
            model Employee satisfies worksFor {
               first: FirstName
               last: LastName
               employer: Employer? satisfies worksFor
               bank: Bank? satisfies worksFor
            }
         """.validated().shouldHaveErrorCode(ErrorCodes.RELATIONSHIP_BINDING_DUPLICATE)
      }
   }

   describe("R14. a field can bind several relationships") {
      it("R14. the field is the target of each relationship") {
         val doc = """
            $schema
            model Employee satisfies worksFor, employedBy {
               first: FirstName
               last: LastName
               employer: Employer satisfies worksFor, employedBy
               bank: Bank
            }
         """.compiled()
         doc.realisation("Employee", "worksFor").targetPath!!.dottedPath.shouldBe("employer")
         doc.realisation("Employee", "employedBy").targetPath!!.dottedPath.shouldBe("employer")
      }
   }

   describe("17a. concepts restricting relationships") {
      it("17a. accepts a restriction to a sub-concept, exactly one") {
         """
            $bond
         """.validated().errors().shouldBeEmpty()
      }

      it("17a. accepts a bare relationship name, which lists a relationship the concept takes part in") {
         val doc = """
            $securities
            concept Bond inherits Security { CouponRate, hasIssuer }
         """.compiled()
         doc.concept("Bond").participations.single().relationship.qualifiedName.shouldBe("hasIssuer")
         doc.concept("Bond").members.map { it.type.qualifiedName }.shouldContainExactly("CouponRate")
      }

      it("C13, 17a. rejects a target that isn't a sub-concept of the relationship's target") {
         """
            $securities
            concept Rating { CreditRating }
            concept Bond inherits Security { hasIssuer -> Rating }
         """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_RESTRICTION_WIDENS_TARGET)
      }

      it("C13. rejects a target that widens a parent's restriction") {
         """
            $bond
            concept CallableBond inherits Bond { hasIssuer -> Issuer }
         """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_RESTRICTION_WIDENS_TARGET)
      }

      it("C13. accepts a target that narrows a parent's restriction") {
         """
            $bond
            concept CallableIssuer inherits BondIssuer { LegalEntityName }
            concept CallableBond inherits Bond { hasIssuer -> CallableIssuer }
         """.validated().errors().shouldBeEmpty()
      }

      it("C14, 17a. rejects widening an optional target to a collection") {
         """
            $securities
            concept Bond inherits Security { hasIssuer -> BondIssuer[] }
         """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_RESTRICTION_WIDENS_CARDINALITY)
      }

      it("C14. rejects widening a parent's restriction") {
         """
            $bond
            concept CallableBond inherits Bond { hasIssuer -> BondIssuer? }
         """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_RESTRICTION_WIDENS_CARDINALITY)
      }

      it("C14. accepts narrowing the cardinality alone") {
         """
            $securities
            concept Bond inherits Security { hasIssuer -> Issuer }
         """.validated().errors().shouldBeEmpty()
      }

      describe("C15. parents restricting the same relationship") {
         val parents = """
            $securities
            concept RatedSecurity inherits Security { hasIssuer -> BondIssuer }
            concept ListedSecurity inherits Security { hasIssuer -> Issuer }
         """.trimIndent()

         it("C15, 17a. rejects parents that restrict it differently") {
            """
               $parents
               concept Bond inherits RatedSecurity, ListedSecurity { CouponRate }
            """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_RESTRICTION_CONFLICT)
         }

         it("C15, 17a. accepts the conflict when the child restates the restriction") {
            """
               $parents
               concept Bond inherits RatedSecurity, ListedSecurity { CouponRate, hasIssuer -> BondIssuer }
            """.validated().errors().shouldBeEmpty()
         }

         it("C15. accepts parents that restrict it the same way") {
            """
               $securities
               concept RatedSecurity inherits Security { hasIssuer -> BondIssuer }
               concept OtherRatedSecurity inherits Security { hasIssuer -> BondIssuer }
               concept Bond inherits RatedSecurity, OtherRatedSecurity { CouponRate }
            """.validated().errors().shouldBeEmpty()
         }
      }
   }

   describe("C17, 17b. restrictions take no part in satisfying a concept") {
      it("C17, 17b. a model with no issuer satisfies Bond") {
         val doc = """
            $bond
            model BondSummary satisfies Bond {
               isin: Isin
               name: SecurityName
               coupon: CouponRate
               maturity: MaturityDate
            }
         """.compiled()
         doc.satisfaction.satisfies(doc.model("BondSummary"), doc.concept("Bond")).shouldBe(true)
         doc.satisfaction.satisfactionOf(doc.model("BondSummary"), doc.concept("Bond")).getOrNull()!!
            .bindings.keys.map { it.type.qualifiedName }
            .shouldContainExactlyInAnyOrder("Isin", "SecurityName", "CouponRate", "MaturityDate")
      }

      it("C17. a model that holds a plain issuer, without realising hasIssuer, still satisfies Bond") {
         """
            $bond
            model PlainIssuer satisfies Issuer { id: LegalEntityId, name: LegalEntityName }
            model BondSummary satisfies Bond {
               isin: Isin
               name: SecurityName
               coupon: CouponRate
               maturity: MaturityDate
               issuer: PlainIssuer?
            }
         """.validated().errors().shouldBeEmpty()
      }
   }

   describe("effective signature") {
      val doc = """
         $bond
         concept CallableIssuer inherits BondIssuer { LegalEntityName }
         concept CallableBond inherits Bond { hasIssuer -> CallableIssuer }
         concept RatedIssuer inherits Issuer { CreditRating }
         concept RatedSecurity inherits Security { hasIssuer -> RatedIssuer? }
      """.compiled()

      it("from Bond, hasIssuer is exactly one BondIssuer") {
         val signature = doc.signature("hasIssuer", "Bond")
         signature.target.shouldBe(doc.concept("BondIssuer"))
         signature.cardinality.shouldBe(Cardinality.One)
         signature.cardinalityRestrictedBy.shouldBe(doc.concept("Bond"))
         signature.restrictedBy.shouldContainExactly(doc.concept("Bond"))
      }

      it("from Security, hasIssuer is an optional Issuer, as declared") {
         val signature = doc.signature("hasIssuer", "Security")
         signature.target.shouldBe(doc.concept("Issuer"))
         signature.cardinality.shouldBe(Cardinality.ZeroOrOne)
         signature.restrictedBy.shouldBeEmpty()
      }

      it("uses the most specific restriction in a chain") {
         val signature = doc.signature("hasIssuer", "CallableBond")
         signature.target.shouldBe(doc.concept("CallableIssuer"))
         signature.cardinality.shouldBe(Cardinality.One)
         doc.signature("hasIssuer", "Bond", "Security").target.shouldBe(doc.concept("BondIssuer"))
      }

      it("keeps every target when restrictions from unrelated concepts apply, with the narrowest cardinality") {
         val signature = doc.signature("hasIssuer", "Bond", "RatedSecurity")
         signature.targets.map { it.target.type.qualifiedName }.shouldContainExactlyInAnyOrder("BondIssuer", "RatedIssuer")
         signature.target.shouldBeNull()
         signature.cardinality.shouldBe(Cardinality.One)
      }
   }

   describe("example A: one relationship, three systems") {
      val doc = """
         $scalars
         concept Person      { PersonId, FirstName, LastName }
         concept LegalEntity { LegalEntityId, LegalEntityName }

         relationship worksFor: Person -> LegalEntity?

         model HrEmployer satisfies LegalEntity { id: LegalEntityId, name: LegalEntityName }
         model HrEmployee satisfies Person, worksFor {
             id:       PersonId
             first:    FirstName
             last:     LastName
             employer: HrEmployer?
         }
         service HrApi {
             operation employee(PersonId): HrEmployee
         }

         model PayrollRow satisfies worksFor {
             personId:   PersonId
             first:      FirstName
             last:       LastName
             entityId:   LegalEntityId
             entityName: LegalEntityName
         }
         service PayrollFeed {
             operation rows(): PayrollRow[]
         }

         model CrmContact satisfies Person { id: PersonId, first: FirstName, last: LastName, email: EmailAddress }
         service CrmApi {
             operation contact(PersonId): CrmContact
         }
      """.compiled()

      it("the realisers are HrEmployee, through employer, and PayrollRow, flat") {
         doc.realisers("worksFor").shouldContainExactlyInAnyOrder("HrEmployee" to "employer", "PayrollRow" to null)
      }

      it("CrmContact satisfies Person, but is not a realiser") {
         doc.satisfaction.satisfies(doc.model("CrmContact"), doc.concept("Person")).shouldBe(true)
         doc.satisfaction.realises(doc.model("CrmContact"), doc.relationship("worksFor")).shouldBe(false)
      }
   }

   describe("example B: two relationships between the same concepts") {
      it("bindings choose the target of each relationship") {
         val doc = """
            $scalars
            concept Person      { PersonId, FirstName, LastName }
            concept LegalEntity { LegalEntityId, LegalEntityName }
            relationship worksFor:  Person -> LegalEntity?
            relationship banksWith: Person -> LegalEntity[]

            model HrEmployer satisfies LegalEntity { id: LegalEntityId, name: LegalEntityName }
            model Bank satisfies LegalEntity { id: LegalEntityId, name: LegalEntityName }

            model KycProfile satisfies Person, worksFor, banksWith {
                id:       PersonId
                first:    FirstName
                last:     LastName
                employer: HrEmployer? satisfies worksFor
                banks:    Bank[]      satisfies banksWith
            }
         """.compiled()
         doc.realisation("KycProfile", "worksFor").targetPath!!.dottedPath.shouldBe("employer")
         doc.realisation("KycProfile", "banksWith").targetPath!!.dottedPath.shouldBe("banks")
      }
   }

   describe("example C: layered ontology with narrowing") {
      fun exampleC(issuerField: String) = """
         $bond
         model RefDataIssuer satisfies BondIssuer { id: LegalEntityId, name: LegalEntityName, rating: CreditRating }
         model RefDataBond   satisfies Bond, hasIssuer {
             isin:     Isin
             name:     SecurityName
             coupon:   CouponRate
             maturity: MaturityDate
             issuer:   $issuerField
         }

         model PricedBond satisfies Bond {
             isin: Isin, name: SecurityName, coupon: CouponRate, maturity: MaturityDate, price: Price
         }

         model LegacyIssuance satisfies hasIssuer {
             isin: Isin, name: SecurityName, issuerId: LegalEntityId, issuerName: LegalEntityName
         }
      """

      it("RefDataBond, PricedBond and LegacyIssuance all compile") {
         val doc = exampleC("RefDataIssuer").compiled()
         doc.realisers("hasIssuer").shouldContainExactlyInAnyOrder("RefDataBond" to "issuer", "LegacyIssuance" to null)
         doc.satisfaction.satisfies(doc.model("PricedBond"), doc.concept("Bond")).shouldBe(true)
         doc.satisfaction.realises(doc.model("PricedBond"), doc.relationship("hasIssuer")).shouldBe(false)
      }

      it("R6. an optional issuer on RefDataBond doesn't meet Bond's restriction") {
         val errors = exampleC("RefDataIssuer?").validated().withCode(ErrorCodes.RELATIONSHIP_TARGET_NOT_SATISFIED)
         errors.single().detailMessage.shouldContain("restricted by Bond")
         errors.single().detailMessage.shouldContain("BondIssuer (exactly one)")
      }
   }

   describe("33c. realisation uses the effective signature") {
      fun bondWithIssuer(issuerField: String) = """
         $bond
         model PlainIssuer satisfies Issuer { id: LegalEntityId, name: LegalEntityName }
         model RatedIssuer satisfies BondIssuer { id: LegalEntityId, name: LegalEntityName, rating: CreditRating }
         model X satisfies Bond, hasIssuer {
            isin: Isin
            name: SecurityName
            coupon: CouponRate
            maturity: MaturityDate
            issuer: $issuerField
         }
      """

      it("33c. an issuer that only satisfies Issuer doesn't meet Bond's restriction") {
         val errors = bondWithIssuer("PlainIssuer?").validated().withCode(ErrorCodes.RELATIONSHIP_TARGET_NOT_SATISFIED)
         errors.single().detailMessage.shouldContain("restricted by Bond")
      }

      it("33c. an issuer that satisfies BondIssuer passes") {
         val doc = bondWithIssuer("RatedIssuer").compiled()
         doc.realisation("X", "hasIssuer").targetPath!!.dottedPath.shouldBe("issuer")
      }
   }
})
