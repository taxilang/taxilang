package lang.taxi

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.kotest.matchers.types.shouldNotBeInstanceOf
import lang.taxi.compiler.TokenProcessor
import lang.taxi.expressions.TypeResolver
import lang.taxi.ontology.Cardinality
import lang.taxi.ontology.ConceptSatisfaction
import lang.taxi.ontology.EffectiveMember
import lang.taxi.ontology.Relationship
import lang.taxi.ontology.Satisfaction
import lang.taxi.ontology.SatisfactionFailure
import lang.taxi.types.Concept
import lang.taxi.types.ConceptMemberBinding
import lang.taxi.types.RelationshipBinding
import lang.taxi.utils.leftOrNull

/**
 * Models satisfying concepts: the `satisfies` clause on models, field bindings, and the satisfaction rules.
 * Test names start with the rule (eg: S4, C6) or test number from the ontology primitives spec, where one applies.
 */
class ConceptSatisfactionSpec : DescribeSpec({
   val scalars = """
      type Name inherits String
      type FirstName inherits Name
      type LastName inherits Name
      type DateOfBirth inherits Date
      type EmailAddress inherits String
      type PhoneNumber inherits String
      type EmployeeId inherits String
      type LegalEntityName inherits String
      type LegalEntityId inherits String
   """.trimIndent()

   // The Person concept from section 1.2 of the spec
   val person = """
      $scalars
      concept Person {
          FirstName,
          LastName,
          DateOfBirth,
          EmailAddress?,
          PhoneNumber[]
      }
   """.trimIndent()

   fun TaxiDocument.satisfaction(model: String, concept: String): ConceptSatisfaction {
      return this.satisfaction.satisfactionOf(this.model(model), this.concept(concept))
         .fold({ failures -> throw AssertionError("Expected $model to satisfy $concept, but: $failures") }, { it })
   }

   fun ConceptSatisfaction.paths(memberType: String): List<String> {
      return bindings.entries.single { (member, _) -> member.type.qualifiedName == memberType }
         .value.map { it.dottedPath }
   }

   fun List<CompilationError>.withCode(errorCode: ErrorCodes): List<CompilationError> {
      shouldHaveErrorCode(errorCode)
      return filter { it.errorCode == errorCode.errorCode }
   }

   describe("the models in spec section 1.5") {
      it("Human satisfies Person, with its nested fields") {
         val doc = """
            $person
            model Human satisfies Person {
                names: {
                    first: FirstName
                    surname: LastName
                }
                dob: DateOfBirth
                contact: EmailAddress?
                phones: PhoneNumber[]
            }
         """.compiled()
         doc.satisfaction.satisfies(doc.model("Human"), doc.concept("Person")).shouldBe(true)
      }

      it("Contact resolves its ambiguous EmailAddress with a binding, but has no PhoneNumber, so doesn't satisfy Person") {
         // Person requires at least one PhoneNumber (D1), which the spec's Contact example doesn't have
         val errors = """
            $person
            model Contact satisfies Person {
                first: FirstName
                last: LastName
                dob: DateOfBirth
                primary: EmailAddress satisfies Person::EmailAddress
                secondary: EmailAddress
            }
         """.validated().errors()
         errors.map { it.errorCode }.shouldContainExactly(ErrorCodes.CONCEPT_NOT_SATISFIED.errorCode)
         errors.single().detailMessage.shouldContain("no field provides PhoneNumber (one or more, gathered)")
      }
   }

   describe("resolving satisfies on models") {
      it("S2. accepts concepts and relationships, and records them in the order declared") {
         val doc = """
            $person
            concept LegalEntity { LegalEntityName }
            relationship worksFor: Person -> LegalEntity?
            model Employer satisfies LegalEntity { name: LegalEntityName }
            model Employee satisfies Person, worksFor {
               first: FirstName
               last: LastName
               dob: DateOfBirth
               phones: PhoneNumber[]
               employer: Employer?
            }
         """.compiled()
         val employee = doc.model("Employee")
         employee.declaredSatisfies.map { it.qualifiedName }.shouldContainExactly("Person", "worksFor")
         employee.declaredSatisfies[1].shouldBeInstanceOf<Relationship>()
      }

      it("S2. reports satisfies on something that isn't a concept or relationship") {
         """
            $scalars
            model Other {}
            model Human satisfies Other, FirstName { }
         """.validated().withCode(ErrorCodes.SATISFIES_INVALID_TARGET).shouldHaveSize(2)
      }

      it("S2. reports satisfies on a name that isn't declared") {
         """
            model Human satisfies Unknown { }
         """.validated().shouldHaveErrorCode(ErrorCodes.UNRESOLVED_TYPE)
      }

      it("S12. only models can declare satisfies") {
         """
            $person
            type Human satisfies Person
         """.validated().shouldHaveErrorCode(ErrorCodes.SATISFIES_ON_SCALAR)
      }

      it("S8, 17. a model that has the concept's members but doesn't declare satisfies does not satisfy it") {
         val doc = """
            $person
            model Human {
               first: FirstName
               last: LastName
               dob: DateOfBirth
               phones: PhoneNumber[]
            }
            model Declared satisfies Person {
               first: FirstName
               last: LastName
               dob: DateOfBirth
               phones: PhoneNumber[]
            }
         """.compiled()
         val person = doc.concept("Person")
         doc.satisfaction.satisfies(doc.model("Human"), person).shouldBe(false)
         doc.satisfaction.satisfactionOf(doc.model("Human"), person).leftOrNull()
            .shouldBe(listOf(SatisfactionFailure.NotDeclared))
         doc.satisfaction.satisfiers(person).map { it.qualifiedName }.shouldContainExactly("Declared")
      }

      it("S8. a model that declares a sub-concept satisfies the parent concept too") {
         val doc = """
            $person
            concept Employee inherits Person { EmployeeId }
            model Staff satisfies Employee {
               first: FirstName
               last: LastName
               dob: DateOfBirth
               phones: PhoneNumber[]
               id: EmployeeId
            }
         """.compiled()
         doc.satisfaction.satisfies(doc.model("Staff"), doc.concept("Person")).shouldBe(true)
         doc.satisfaction.satisfiers(doc.concept("Person")).map { it.qualifiedName }.shouldContainExactly("Staff")
         doc.satisfaction.satisfies(doc.model("Staff"), doc.concept("Employee")).shouldBe(true)
      }
   }

   describe("the satisfaction rules (spec 1.4)") {
      it("6. binds members to nested fields, recording the path") {
         val doc = """
            $person
            model Human satisfies Person {
               names: {
                  first: FirstName
                  surname: LastName
               }
               dob: DateOfBirth
               details: Details
            }
            model Details {
               contact: { email: EmailAddress? }
               phones: PhoneNumber[]
            }
         """.compiled()
         val satisfaction = doc.satisfaction("Human", "Person")
         satisfaction.paths("FirstName").shouldContainExactly("names.first")
         satisfaction.paths("LastName").shouldContainExactly("names.surname")
         satisfaction.paths("EmailAddress").shouldContainExactly("details.contact.email")
         satisfaction.paths("PhoneNumber").shouldContainExactly("details.phones")
      }

      it("S1. reports each member that isn't provided, with its type, cardinality and the fields available") {
         val errors = """
            $person
            model Human satisfies Person {
               first: FirstName?
               dob: DateOfBirth
               phones: PhoneNumber[]
            }
         """.validated().withCode(ErrorCodes.CONCEPT_NOT_SATISFIED)
         errors.shouldHaveSize(2)
         errors[0].detailMessage.shouldBe(
            "Human does not satisfy Person: no field provides FirstName (exactly one). first: FirstName? can't be used, as it is optional, and FirstName is required. Available fields: first: FirstName?, dob: DateOfBirth, phones: PhoneNumber[]"
         )
         errors[1].detailMessage.shouldContain("no field provides LastName (exactly one)")
      }

      it("7. two required fields of the member type are ambiguous, naming every candidate") {
         val error = """
            $person
            model Human satisfies Person {
               first: FirstName
               last: LastName
               dob: DateOfBirth
               phones: PhoneNumber[]
               primary: EmailAddress
               secondary: EmailAddress
            }
         """.validated().withCode(ErrorCodes.CONCEPT_MEMBER_AMBIGUOUS).single()
         error.detailMessage.shouldBe(
            "Human does not satisfy Person: EmailAddress (zero or one) is ambiguous, as it could come from any of primary: EmailAddress, secondary: EmailAddress. Resolve with 'satisfies Person::EmailAddress' on the intended field, or introduce a more specific type"
         )
      }

      it("7, S3. a binding resolves the ambiguity, and the other field is excluded") {
         val doc = """
            $person
            model Human satisfies Person {
               first: FirstName
               last: LastName
               dob: DateOfBirth
               phones: PhoneNumber[]
               primary: EmailAddress
               secondary: EmailAddress satisfies Person::EmailAddress
            }
         """.compiled()
         doc.satisfaction("Human", "Person").paths("EmailAddress").shouldContainExactly("secondary")
         val binding = doc.model("Human").field("secondary").memberBindings.single() as ConceptMemberBinding
         binding.concept.qualifiedName.shouldBe("Person")
         binding.memberType.qualifiedName.shouldBe("EmailAddress")
      }

      describe("8. optional fields") {
         val concepts = """
            $scalars
            concept Required { EmailAddress }
            concept Optional { EmailAddress? }
         """.trimIndent()

         it("8. an optional field doesn't satisfy a required member") {
            """
               $concepts
               model Contact satisfies Required { email: EmailAddress? }
            """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_NOT_SATISFIED)
         }

         it("8. an optional field satisfies an optional member") {
            val doc = """
               $concepts
               model Contact satisfies Optional { email: EmailAddress? }
            """.compiled()
            doc.satisfaction("Contact", "Optional").paths("EmailAddress").shouldContainExactly("email")
         }

         it("8. a required field satisfies an optional member") {
            val doc = """
               $concepts
               model Contact satisfies Optional { email: EmailAddress }
            """.compiled()
            doc.satisfaction("Contact", "Optional").paths("EmailAddress").shouldContainExactly("email")
         }

         it("8. an optional member with no field is satisfied, with no path") {
            val doc = """
               $concepts
               model Contact satisfies Optional { }
            """.compiled()
            doc.satisfaction("Contact", "Optional").paths("EmailAddress").shouldBeEmpty()
         }
      }

      describe("9, 10. collections") {
         val concepts = """
            $scalars
            concept Single { PhoneNumber }
            concept MaybeOne { PhoneNumber? }
            concept Many { PhoneNumber[] }
         """.trimIndent()

         it("9. a field reached through a collection doesn't satisfy a single member") {
            """
               $concepts
               model Contact satisfies Single {
                  addresses: { phone: PhoneNumber }[]
               }
            """.validated().withCode(ErrorCodes.CONCEPT_NOT_SATISFIED).single()
               .detailMessage.shouldContain("addresses.phone: PhoneNumber can't be used, as it is inside a collection")
         }

         it("9. a field reached through a collection isn't counted for an optional member, which is then satisfied by nothing") {
            val doc = """
               $concepts
               model Contact satisfies MaybeOne { phones: PhoneNumber[] }
            """.compiled()
            doc.satisfaction("Contact", "MaybeOne").paths("PhoneNumber").shouldBeEmpty()
         }

         it("9. a collection member gathers every field, including those in collections") {
            val doc = """
               $concepts
               model Contact satisfies Many {
                  mobile: PhoneNumber
                  home: PhoneNumber?
                  others: PhoneNumber[]
                  addresses: { phone: PhoneNumber }[]
               }
            """.compiled()
            doc.satisfaction("Contact", "Many").paths("PhoneNumber")
               .shouldContainExactly("mobile", "home", "others", "addresses.phone")
         }

         it("10. a single field satisfies a collection member") {
            val doc = """
               $concepts
               model Contact satisfies Many { mobile: PhoneNumber }
            """.compiled()
            doc.satisfaction("Contact", "Many").paths("PhoneNumber").shouldContainExactly("mobile")
         }

         it("D1. a collection member needs at least one field") {
            """
               $concepts
               model Contact satisfies Many { }
            """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_NOT_SATISFIED)
         }
      }

      describe("11. assignability through inheritance") {
         val concept = """
            $scalars
            concept Named { Name }
         """.trimIndent()

         it("11. fields whose types inherit the member type are all candidates, so are ambiguous") {
            """
               $concept
               model Human satisfies Named {
                  first: FirstName
                  last: LastName
               }
            """.validated().withCode(ErrorCodes.CONCEPT_MEMBER_AMBIGUOUS).single()
               .detailMessage.shouldContain("could come from any of first: FirstName, last: LastName")
         }

         it("11. a binding resolves it") {
            val doc = """
               $concept
               model Human satisfies Named {
                  first: FirstName satisfies Named::Name
                  last: LastName
               }
            """.compiled()
            doc.satisfaction("Human", "Named").paths("Name").shouldContainExactly("first")
         }

         it("a single field whose type inherits the member type satisfies it") {
            val doc = """
               $concept
               model Human satisfies Named { first: FirstName }
            """.compiled()
            doc.satisfaction("Human", "Named").paths("Name").shouldContainExactly("first")
         }
      }

      describe("S9. inherited fields") {
         it("S9. inherited fields take part in satisfaction") {
            val doc = """
               $person
               model Base {
                  first: FirstName
                  last: LastName
               }
               model Human inherits Base satisfies Person {
                  dob: DateOfBirth
                  phones: PhoneNumber[]
               }
            """.compiled()
            doc.satisfaction("Human", "Person").paths("FirstName").shouldContainExactly("first")
            // Satisfying a concept doesn't give the model any fields
            doc.model("Human").allFields.map { it.name }.shouldContainExactlyInAnyOrder("first", "last", "dob", "phones")
         }

         it("S9. an inherited field can make a member ambiguous") {
            """
               $person
               model Base { email: EmailAddress }
               model Human inherits Base satisfies Person {
                  first: FirstName
                  last: LastName
                  dob: DateOfBirth
                  phones: PhoneNumber[]
                  workEmail: EmailAddress
               }
            """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_MEMBER_AMBIGUOUS)
         }
      }

      describe("D2. members that are concepts") {
         val concepts = """
            $scalars
            concept LegalEntity { LegalEntityName }
            concept Employment { EmployeeId, LegalEntity }
            model Employer satisfies LegalEntity { name: LegalEntityName }
            model PlainCompany { name: LegalEntityName }
         """.trimIndent()

         it("D2. is satisfied by a field whose type is a model that satisfies the concept") {
            val doc = """
               $concepts
               model Job satisfies Employment {
                  id: EmployeeId
                  employer: Employer
               }
            """.compiled()
            doc.satisfaction("Job", "Employment").paths("LegalEntity").shouldContainExactly("employer")
         }

         it("D2. isn't satisfied by a model that doesn't satisfy the concept, or by the enclosing model's own fields") {
            """
               $concepts
               model Job satisfies Employment {
                  id: EmployeeId
                  employer: PlainCompany
                  name: LegalEntityName
               }
            """.validated().withCode(ErrorCodes.CONCEPT_NOT_SATISFIED).single()
               .detailMessage.shouldContain("no field provides LegalEntity (exactly one, from a field whose type is a model that satisfies LegalEntity)")
         }

         it("D2. a nested model that declares the concept but doesn't provide it doesn't satisfy it") {
            val errors = """
               $concepts
               model BrokenEmployer satisfies LegalEntity { id: LegalEntityId }
               model Job satisfies Employment {
                  id: EmployeeId
                  employer: BrokenEmployer
               }
            """.validated().withCode(ErrorCodes.CONCEPT_NOT_SATISFIED)
            errors.map { it.detailMessage.substringBefore(":") }
               .shouldContainExactlyInAnyOrder("BrokenEmployer does not satisfy LegalEntity", "Job does not satisfy Employment")
         }

         it("D2. concepts and models that refer to each other are resolved") {
            val doc = """
               $scalars
               concept Person { FirstName, Company? }
               concept Company { LegalEntityName, Person? }
               model Staff satisfies Person {
                  name: FirstName
                  employer: Firm?
               }
               model Firm satisfies Company {
                  name: LegalEntityName
                  director: Staff?
               }
            """.compiled()
            doc.satisfaction("Staff", "Person").paths("Company").shouldContainExactly("employer")
            doc.satisfaction("Firm", "Company").paths("Person").shouldContainExactly("director")
         }

         it("D2. a model that refers to itself fails for its own reasons") {
            val errors = """
               $scalars
               concept Person { FirstName, Company? }
               concept Company { LegalEntityName, Person }
               model Staff satisfies Person {
                  employer: Firm?
               }
               model Firm satisfies Company {
                  name: LegalEntityName
                  director: Staff
               }
            """.validated().withCode(ErrorCodes.CONCEPT_NOT_SATISFIED)
            // Firm's director is a Staff, which doesn't satisfy Person, so Firm doesn't satisfy Company either
            errors.map { it.detailMessage.substringBefore(":") }
               .shouldContainExactlyInAnyOrder("Staff does not satisfy Person", "Firm does not satisfy Company")
         }
      }
   }

   describe("field bindings") {
      it("S4. a binding may name the declared concept, or any concept it inherits from") {
         val doc = """
            $scalars
            concept Contactable { EmailAddress }
            concept Employee inherits Contactable { EmployeeId }
            model Staff satisfies Employee {
               id: EmployeeId
               home: EmailAddress
               work: EmailAddress satisfies Contactable::EmailAddress
            }
         """.compiled()
         doc.satisfaction("Staff", "Employee").paths("EmailAddress").shouldContainExactly("work")
         doc.satisfaction("Staff", "Contactable").paths("EmailAddress").shouldContainExactly("work")
      }

      it("13, S4. a binding to a concept the model doesn't declare is an error") {
         """
            $scalars
            concept Contactable { EmailAddress }
            concept Other { EmailAddress }
            model Staff satisfies Contactable {
               work: EmailAddress satisfies Other::EmailAddress
            }
         """.validated().shouldHaveErrorCode(ErrorCodes.MEMBER_BINDING_UNDECLARED_CONCEPT)
      }

      it("S4. a binding to a type that isn't a member of the concept is an error") {
         """
            $scalars
            concept Contactable { EmailAddress }
            model Staff satisfies Contactable {
               work: EmailAddress
               phone: PhoneNumber satisfies Contactable::PhoneNumber
            }
         """.validated().shouldHaveErrorCode(ErrorCodes.MEMBER_BINDING_INVALID_TARGET)
      }

      it("S5. a bound field must be assignable to the member") {
         val error = """
            $scalars
            concept Contactable { EmailAddress }
            model Staff satisfies Contactable {
               work: EmailAddress
               phone: PhoneNumber satisfies Contactable::EmailAddress
            }
         """.validated().withCode(ErrorCodes.MEMBER_BINDING_TYPE_MISMATCH).single()
         error.detailMessage.shouldBe(
            "phone: PhoneNumber is bound to Contactable::EmailAddress, but can't provide it, as its type is not assignable to EmailAddress"
         )
      }

      it("S5. a bound field must meet the member's cardinality") {
         """
            $scalars
            concept Contactable { EmailAddress }
            model Staff satisfies Contactable {
               work: EmailAddress
               home: EmailAddress? satisfies Contactable::EmailAddress
            }
         """.validated().withCode(ErrorCodes.MEMBER_BINDING_TYPE_MISMATCH).single()
            .detailMessage.shouldContain("as it is optional, and EmailAddress is required")
         """
            $scalars
            concept Contactable { EmailAddress? }
            model Staff satisfies Contactable {
               contacts: { email: EmailAddress satisfies Contactable::EmailAddress }[]
            }
         """.validated().withCode(ErrorCodes.MEMBER_BINDING_TYPE_MISMATCH).single()
            .detailMessage.shouldContain("as it is inside a collection")
      }

      it("S3. a binding inside an inline type is used") {
         val doc = """
            $scalars
            concept Contactable { EmailAddress }
            model Staff satisfies Contactable {
               contact: {
                  home: EmailAddress
                  work: EmailAddress satisfies Contactable::EmailAddress
               }
            }
         """.compiled()
         doc.satisfaction("Staff", "Contactable").paths("EmailAddress").shouldContainExactly("contact.work")
      }

      it("S6. the same member can't be bound by two fields") {
         """
            $scalars
            concept Contactable { EmailAddress }
            model Staff satisfies Contactable {
               home: EmailAddress satisfies Contactable::EmailAddress
               work: EmailAddress satisfies Contactable::EmailAddress
            }
         """.validated().withCode(ErrorCodes.MEMBER_BINDING_DUPLICATE).single()
            .detailMessage.shouldContain("(home, work)")
      }

      it("S7. one binding can list members of several concepts") {
         val doc = """
            $scalars
            concept Contactable { EmailAddress }
            concept Mailable { EmailAddress }
            model Staff satisfies Contactable, Mailable {
               home: EmailAddress
               work: EmailAddress satisfies Contactable::EmailAddress, Mailable::EmailAddress
            }
         """.compiled()
         doc.satisfaction("Staff", "Contactable").paths("EmailAddress").shouldContainExactly("work")
         doc.satisfaction("Staff", "Mailable").paths("EmailAddress").shouldContainExactly("work")
      }

      it("S7. a binding only applies to the concepts it names") {
         """
            $scalars
            concept Contactable { EmailAddress }
            concept Mailable { EmailAddress }
            model Staff satisfies Contactable, Mailable {
               home: EmailAddress
               work: EmailAddress satisfies Contactable::EmailAddress
            }
         """.validated().withCode(ErrorCodes.CONCEPT_MEMBER_AMBIGUOUS).single()
            .detailMessage.shouldContain("Staff does not satisfy Mailable")
      }

      it("S10. bindings are only allowed in models that declare satisfies") {
         """
            $scalars
            concept Contactable { EmailAddress }
            model Staff {
               contact: { work: EmailAddress satisfies Contactable::EmailAddress }
            }
         """.validated().shouldHaveErrorCode(ErrorCodes.MEMBER_BINDING_WITHOUT_SATISFIES)
      }

      it("13, S11. a collection member can't be bound") {
         """
            $person
            model Human satisfies Person {
               first: FirstName
               last: LastName
               dob: DateOfBirth
               phones: PhoneNumber[] satisfies Person::PhoneNumber
            }
         """.validated().shouldHaveErrorCode(ErrorCodes.MEMBER_BINDING_ON_GATHER)
         """
            $person
            model Human satisfies Person {
               first: FirstName
               last: LastName
               dob: DateOfBirth
               phones: PhoneNumber[] satisfies Person::PhoneNumber[]
            }
         """.validated().shouldHaveErrorCode(ErrorCodes.MEMBER_BINDING_ON_GATHER)
      }

      it("S13. a bare name in a binding must be a relationship, and is recorded") {
         val doc = """
            $person
            concept LegalEntity { LegalEntityName }
            relationship worksFor: Person -> LegalEntity?
            model Employer satisfies LegalEntity { name: LegalEntityName }
            model Employee satisfies Person, worksFor {
               first: FirstName
               last: LastName
               dob: DateOfBirth
               phones: PhoneNumber[]
               employer: Employer? satisfies worksFor
            }
         """.compiled()
         val binding = doc.model("Employee").field("employer").memberBindings.single()
         binding.shouldBeInstanceOf<RelationshipBinding>().relationship.qualifiedName.shouldBe("worksFor")
      }

      it("S13. a bare name that isn't a relationship is an error") {
         """
            $scalars
            concept Contactable { EmailAddress }
            model Staff satisfies Contactable {
               work: EmailAddress satisfies Contactable
            }
         """.validated().shouldHaveErrorCode(ErrorCodes.MEMBER_BINDING_INVALID_TARGET)
      }

      it("S13. a binding to a member of something that isn't a concept is an error") {
         """
            $scalars
            concept Contactable { EmailAddress }
            model Other { email: EmailAddress }
            model Staff satisfies Contactable {
               work: EmailAddress satisfies Other::EmailAddress
            }
         """.validated().shouldHaveErrorCode(ErrorCodes.MEMBER_BINDING_INVALID_TARGET)
      }
   }

   describe("12. members inherited from parent concepts (C5 - C7)") {
      fun effectiveMembers(source: String, concept: String): List<EffectiveMember> {
         val doc = source.compiled()
         return doc.satisfaction.effectiveMembers(doc.concept(concept)).members
      }

      it("12, C5. identical members from two parents merge into one") {
         effectiveMembers(
            """
               $scalars
               concept Person { FirstName, EmailAddress? }
               concept Contactable { EmailAddress? }
               concept Employee inherits Person, Contactable { EmployeeId }
            """, "Employee"
         ).map { it.toString() }.shouldContainExactly("FirstName", "EmailAddress?", "EmployeeId")
      }

      it("12, C6. members with different cardinalities from two parents are a conflict") {
         """
            $scalars
            concept Person { EmailAddress? }
            concept Contactable { EmailAddress[] }
            concept Employee inherits Person, Contactable { EmployeeId }
         """.validated().withCode(ErrorCodes.CONCEPT_MEMBER_CARDINALITY_CONFLICT).single()
            .detailMessage.shouldBe(
               "Concept Employee inherits EmailAddress with different cardinalities (Person declares EmailAddress?, Contactable declares EmailAddress[]). Restate EmailAddress in Employee to choose one"
            )
      }

      it("12, C6. restating the member in the child resolves the conflict") {
         val source = """
            $scalars
            concept Person { EmailAddress? }
            concept Contactable { EmailAddress[] }
            concept Employee inherits Person, Contactable { EmailAddress }
         """
         source.validated().errors().shouldBeEmpty()
         effectiveMembers(source, "Employee").single().cardinality.shouldBe(Cardinality.One)
      }

      it("12, C7. a child may narrow an inherited member") {
         val source = """
            $scalars
            concept Person { PhoneNumber[] }
            concept Employee inherits Person { PhoneNumber? }
         """
         source.validated().errors().shouldBeEmpty()
         effectiveMembers(source, "Employee").single().cardinality.shouldBe(Cardinality.ZeroOrOne)
      }

      it("12, C7. a child may not widen an inherited member") {
         """
            $scalars
            concept Person { PhoneNumber? }
            concept Employee inherits Person { PhoneNumber[] }
         """.validated().withCode(ErrorCodes.CONCEPT_MEMBER_WIDENED).single()
            .detailMessage.shouldBe(
               "Concept Employee declares PhoneNumber[], which widens PhoneNumber? inherited from Person. An inherited member can be narrowed (T[] to T? to T), but not widened"
            )
      }

      it("12. a model satisfying the child must provide the inherited members, with the child's cardinality") {
         """
            $scalars
            concept Person { FirstName, PhoneNumber[] }
            concept Employee inherits Person { PhoneNumber }
            model Staff satisfies Employee {
               first: FirstName
               phones: PhoneNumber[]
            }
         """.validated().withCode(ErrorCodes.CONCEPT_NOT_SATISFIED).single()
            .detailMessage.shouldContain("no field provides PhoneNumber (exactly one)")
      }
   }

   describe("15. satisfaction is not inheritance") {
      val doc = """
         $person
         model Human satisfies Person {
            first: FirstName
            last: LastName
            dob: DateOfBirth
            phones: PhoneNumber[]
         }
         model Contact satisfies Person {
            first: FirstName
            last: LastName
            dob: DateOfBirth
            phones: PhoneNumber[]
         }
      """.compiled()
      val human = doc.model("Human")
      val person = doc.concept("Person")

      it("15. Human satisfies Person, but doesn't inherit from it and isn't assignable to it") {
         doc.satisfaction.satisfies(human, person).shouldBe(true)
         human.isAssignableTo(person).shouldBe(false)
         human.inheritsFrom(person).shouldBe(false)
         human.allInheritedTypes.filterIsInstance<Concept>().shouldBeEmpty()
      }

      it("15. no fields are inherited from the concept") {
         human.allFields.map { it.name }.shouldContainExactly("first", "last", "dob", "phones")
      }

      it("15. the closest common type of two models that satisfy Person is not Person") {
         val commonType = TypeResolver.findLowestCommonType(listOf(human, doc.model("Contact")))
         commonType.shouldNotBeInstanceOf<Concept>()
         commonType.shouldNotBe(person)
      }
   }

   describe("the compiled document") {
      it("remembers the answers it has worked out") {
         val doc = """
            $person
            model Human satisfies Person {
               first: FirstName
               last: LastName
               dob: DateOfBirth
               phones: PhoneNumber[]
            }
         """.compiled()
         val first = doc.satisfaction.satisfactionOf(doc.model("Human"), doc.concept("Person")).getOrNull()
         first.shouldNotBeNull()
         doc.satisfaction.satisfactionOf(doc.model("Human"), doc.concept("Person")).getOrNull()
            .shouldBeSameInstanceAs(first)
      }

      it("doesn't keep the compiler in memory") {
         val doc = """
            $scalars
            concept Contactable { EmailAddress }
            model Staff satisfies Contactable { email: EmailAddress }
         """.compiled()
         doc.satisfaction.satisfiers(doc.concept("Contactable")).map { it.qualifiedName }.shouldContainExactly("Staff")

         // The document keeps its Satisfaction for as long as the document lives (eg: in the language server).
         // A function stored on it could hold on to the compiler, with its parse trees and tokens,
         // so it should only hold plain values.
         val heldValues = Satisfaction::class.java.declaredFields.map { field ->
            field.isAccessible = true
            field.get(doc.satisfaction)
         }
         heldValues.filterIsInstance<Function<*>>().shouldBeEmpty()
         heldValues.filterIsInstance<TokenProcessor>().shouldBeEmpty()
      }

      it("a model's referenced types include the concepts it satisfies") {
         val doc = """
            $scalars
            concept Contactable { EmailAddress }
            model Staff satisfies Contactable { email: EmailAddress }
         """.compiled()
         doc.model("Staff").referencedTypes.map { it.qualifiedName }.shouldContainExactlyInAnyOrder("Contactable", "EmailAddress")
      }

      it("computes definition hashes for concepts that refer to each other, and models that satisfy them") {
         val doc = """
            $scalars
            concept Person { FirstName, Company? }
            concept Company { LegalEntityName, Person? }
            model Staff satisfies Person {
               name: FirstName
               employer: Firm?
            }
            model Firm satisfies Company {
               name: LegalEntityName
               director: Staff?
            }
         """.compiled()
         listOf("Person", "Company", "Staff", "Firm").forEach { name ->
            doc.type(name).definitionHash.shouldNotBeNull()
         }
         doc.type("Person").definitionHash.shouldNotBe(doc.type("Company").definitionHash)
      }
   }

   describe("field paths") {
      it("describe whether they cross a collection and whether the last field is optional") {
         val doc = """
            $scalars
            model Base { email: EmailAddress? }
            model Contact inherits Base {
               phones: PhoneNumber[]
               addresses: { phone: PhoneNumber }[]
               home: { phone: PhoneNumber? }
            }
         """.compiled()
         val paths = doc.model("Contact")
            .fieldPaths { _, type -> type.qualifiedName == "PhoneNumber" || type.qualifiedName == "EmailAddress" }
         paths.map { Triple(it.dottedPath, it.crossesCollection, it.terminalOptional) }.shouldContainExactly(
            Triple("email", false, true),
            Triple("phones", true, false),
            Triple("addresses.phone", true, false),
            Triple("home.phone", false, true),
         )
      }
   }
})
