package lang.taxi

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldNotBeInstanceOf
import lang.taxi.expressions.TypeResolver
import lang.taxi.messages.Severity
import lang.taxi.types.ArrayType
import lang.taxi.types.Concept
import lang.taxi.types.PrimitiveType
import lang.taxi.types.TypeKind
import org.antlr.v4.runtime.CharStreams

/**
 * Compiling `concept` declarations, and the rules about where concepts may be used.
 * Test names start with the rule (eg: C1) or test number from the ontology primitives spec, where one applies.
 */
class ConceptSpec : DescribeSpec({
   val scalars = """
      type FirstName inherits String
      type LastName inherits String
      type EmailAddress inherits String
      type PhoneNumber inherits String
      type EmployeeId inherits String
      type Isin inherits String
      type LegalEntityName inherits String
      enum Country { UK, US }
   """.trimIndent()

   describe("compiling concepts") {
      val doc = """
         $scalars
         [[ A natural person. ]]
         concept Person {
            FirstName,
            [[ Where they live ]]
            Country?,
            PhoneNumber[]
         }
         concept Employee inherits Person {
            EmployeeId
         }
         concept Team { Person[] }
      """.compiled()

      it("compiles members as types, with their cardinality and docs") {
         val person = doc.concept("Person")
         person.typeDoc.shouldBe("A natural person.")
         person.members.map { it.type.toQualifiedName().parameterizedName }
            .shouldContainExactly("FirstName", "Country", "lang.taxi.Array<PhoneNumber>")
         person.members.map { it.nullable }.shouldContainExactly(false, true, false)
         person.members[1].typeDoc.shouldBe("Where they live")
         person.members[2].type.shouldBeInstanceOf<ArrayType>()
      }

      it("permits other concepts as members") {
         val team = doc.concept("Team")
         val member = team.members.single().type.shouldBeInstanceOf<ArrayType>()
         member.memberType.shouldBe(doc.concept("Person"))
      }

      it("is a type, with the Concept type kind") {
         val person = doc.type("Person").shouldBeInstanceOf<Concept>()
         person.typeKind.shouldBe(TypeKind.Concept)
         person.isScalar.shouldBe(false)
         person.basePrimitive.shouldBe(null)
      }

      it("inheritsFrom holds the parent concepts") {
         doc.concept("Employee").inheritsFrom.shouldContainExactly(doc.concept("Person"))
      }

      it("a concept without parents inherits from nothing, not even Any") {
         val person = doc.concept("Person")
         person.inheritsFrom.shouldBeEmpty()
         person.allInheritedTypes.shouldBeEmpty()
      }
   }

   describe("C1. members must be scalar types, enums or concepts") {
      it("C1. accepts scalar, enum, primitive and concept members") {
         """
            $scalars
            concept Person { FirstName, Country, String }
            concept Team { Person }
         """.validated().errors().shouldBeEmpty()
      }

      it("C1. rejects a model as a member") {
         """
            $scalars
            model Address { street : String }
            concept Person { FirstName, Address }
         """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_MEMBER_INVALID_TYPE)
      }

      it("C1. rejects a union as a member") {
         """
            $scalars
            concept Person { FirstName | LastName }
         """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_MEMBER_INVALID_TYPE)
      }

      it("C1. rejects an intersection as a member") {
         """
            $scalars
            concept Person { FirstName & LastName }
         """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_MEMBER_INVALID_TYPE)
      }
   }

   describe("C2. a member type may only appear once") {
      it("C2. accepts distinct member types") {
         """
            $scalars
            concept Person { FirstName, LastName }
         """.validated().errors().shouldBeEmpty()
      }

      it("C2. rejects the same member type declared twice, even with a different cardinality") {
         val errors = """
            $scalars
            concept Person { FirstName, LastName, FirstName? }
         """.validated()
         errors.shouldHaveErrorCode(ErrorCodes.CONCEPT_DUPLICATE_MEMBER)
         errors.shouldHaveSize(1)
      }
   }

   describe("C4, 12. a concept may only inherit from concepts") {
      it("C4, 12. accepts inheriting from multiple concepts") {
         val doc = """
            $scalars
            concept Person { FirstName }
            concept Contactable { EmailAddress }
            concept Employee inherits Person, Contactable { EmployeeId }
         """.compiled()
         doc.concept("Employee").inheritsFrom.map { it.qualifiedName }.shouldContainExactly("Person", "Contactable")
      }

      it("C4, 12. rejects inheriting from a scalar type") {
         """
            $scalars
            concept Person inherits FirstName { LastName }
         """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_INHERITS_NON_CONCEPT)
      }

      it("C4, 12. rejects inheriting from a model") {
         """
            $scalars
            model Human { name : FirstName }
            concept Person inherits Human { LastName }
         """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_INHERITS_NON_CONCEPT)
      }
   }

   // C8 reuses the existing inheritance cycle check, which reports errors without an error code.
   describe("C8, 12. concept inheritance must not be cyclic") {
      it("C8, 12. accepts a chain of concepts") {
         """
            $scalars
            concept Party { LegalEntityName }
            concept Person inherits Party { FirstName }
            concept Employee inherits Person { EmployeeId }
         """.validated().errors().shouldBeEmpty()
      }

      it("C8, 12. rejects a concept inheriting from itself") {
         """
            $scalars
            concept Person inherits Person { FirstName }
         """.validated().shouldContainMessage("Person cannot inherit from itself")
      }

      it("C8, 12. rejects a loop in concept inheritance") {
         """
            $scalars
            concept Person inherits Employee { FirstName }
            concept Employee inherits Person { EmployeeId }
         """.validated().shouldContainMessageStartingWith("Person contains a loop in it's inheritance")
      }
   }

   describe("C9, 14. concepts can't be used where a value would be created") {
      val schema = """
         $scalars
         concept Person { FirstName, LastName }
         model Human { name : FirstName }
      """.trimIndent()

      it("C9. accepts models in all of the places concepts are rejected") {
         """
            $schema
            model Team { lead : Human, members : Human[] }
            model Manager inherits Human {}
            service People {
               operation findHuman(Human): Human
            }
            declare function describe(Human): String
            query FindName(human: Human) { find { FirstName } }
         """.validated().errors().shouldBeEmpty()
      }

      it("14. rejects a concept as a model field type") {
         """
            $schema
            model Team { lead : Person }
         """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_NOT_CONSTRUCTIBLE)
      }

      it("14. rejects an array of a concept as a model field type") {
         """
            $schema
            model Team { members : Person[] }
         """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_NOT_CONSTRUCTIBLE)
      }

      it("14. rejects a concept as an operation parameter") {
         """
            $schema
            service People {
               operation findName(Person): FirstName
            }
         """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_NOT_CONSTRUCTIBLE)
      }

      it("14. rejects a concept as an operation return type") {
         """
            $schema
            service People {
               operation findPerson(FirstName): Person
            }
         """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_NOT_CONSTRUCTIBLE)
      }

      it("14. rejects a concept as the inherits target of a model") {
         """
            $schema
            model Employee inherits Person { name : FirstName }
         """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_NOT_CONSTRUCTIBLE)
      }

      it("14. rejects a concept as the inherits target of a type") {
         """
            $schema
            type PersonName inherits Person
         """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_NOT_CONSTRUCTIBLE)
      }

      it("C9. rejects a concept as a function parameter or return type") {
         """
            $schema
            declare function describe(Person): String
         """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_NOT_CONSTRUCTIBLE)
         """
            $schema
            declare function lookup(FirstName): Person
         """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_NOT_CONSTRUCTIBLE)
      }

      it("C9. rejects a concept as a query parameter") {
         """
            $schema
            query FindName(person: Person) { find { FirstName } }
         """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_NOT_CONSTRUCTIBLE)
      }

      it("C9. rejects a concept as a type argument") {
         """
            $schema
            model Team { members : Array<Person> }
         """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_NOT_CONSTRUCTIBLE)
      }

      describe("through a type alias") {
         val aliased = """
            $schema
            type alias P as Person
         """.trimIndent()

         it("permits declaring an alias to a concept") {
            aliased.validated().errors().shouldBeEmpty()
         }

         it("rejects an alias to a concept as a model field type") {
            """
               $aliased
               model Team { lead : P }
            """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_NOT_CONSTRUCTIBLE)
         }

         it("rejects an array of an alias to a concept as a model field type") {
            """
               $aliased
               model Team { members : P[] }
            """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_NOT_CONSTRUCTIBLE)
         }

         it("rejects an alias to an array of a concept as a model field type") {
            """
               $schema
               type alias People as Person[]
               model Team { members : People }
            """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_NOT_CONSTRUCTIBLE)
         }

         it("rejects an alias to a concept as an operation parameter") {
            """
               $aliased
               service People {
                  operation findName(P): FirstName
               }
            """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_NOT_CONSTRUCTIBLE)
         }

         it("rejects an alias to a concept as the inherits target of a model") {
            """
               $aliased
               model Employee inherits P { name : FirstName }
            """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_NOT_CONSTRUCTIBLE)
         }
      }
   }

   describe("C10. concepts can't be extended") {
      it("C10. rejects a type extension of a concept") {
         """
            $scalars
            concept Person { FirstName }
            type extension Person {}
         """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_NOT_EXTENSIBLE)
      }
   }

   describe("C11. concepts don't take type arguments") {
      it("C11. rejects type arguments on a concept") {
         """
            $scalars
            concept Person { FirstName }
            concept Team { Person<FirstName> }
         """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_GENERICS_UNSUPPORTED)
      }
   }

   describe("C12. restrictions must name a relationship from the concept or an ancestor") {
      val schema = """
         $scalars
         concept Security { Isin }
         concept Issuer { LegalEntityName }
         concept BondIssuer inherits Issuer { Country }
         relationship hasIssuer: Security -> Issuer?
      """.trimIndent()

      it("C12, 17a. accepts restricting a relationship declared on a parent concept") {
         val doc = """
            $schema
            concept Bond inherits Security {
               FirstName,
               hasIssuer -> BondIssuer
            }
         """.compiled()
         val bond = doc.concept("Bond")
         bond.members.map { it.type.qualifiedName }.shouldContainExactly("FirstName")
         val restriction = bond.restrictions.single()
         restriction.relationshipName.fullyQualifiedName.shouldBe("hasIssuer")
         restriction.targetType.shouldBe(doc.concept("BondIssuer"))
         restriction.nullable.shouldBe(false)
      }

      it("C12. accepts restricting a relationship declared on the concept itself") {
         val doc = """
            $schema
            concept Bond inherits Security { Isin, bondIssuer -> BondIssuer }
            relationship bondIssuer: Bond -> Issuer?
         """.compiled()
         doc.concept("Bond").restrictions.single().relationshipName.fullyQualifiedName.shouldBe("bondIssuer")
         doc.relationship("bondIssuer").source.shouldBe(doc.concept("Bond"))
      }

      it("C12. accepts restricting relationships declared on any ancestor") {
         """
            $schema
            concept Bond inherits Security { Isin }
            relationship bondIssuer: Bond -> Issuer?
            concept CallableBond inherits Bond { bondIssuer -> BondIssuer, hasIssuer -> BondIssuer? }
         """.validated().errors().shouldBeEmpty()
      }

      it("C12. restricting a relationship declared on an unrelated concept makes the concept take part in it") {
         val doc = """
            $schema
            concept Person { FirstName, hasIssuer -> BondIssuer }
         """.compiled()
         doc.satisfaction.takesPart(doc.concept("Person"), doc.relationship("hasIssuer")).shouldBe(true)
      }

      it("C12. rejects restricting something that isn't a relationship") {
         """
            $schema
            concept Bond inherits Security { Isin -> BondIssuer }
         """.validated().shouldHaveErrorCode(ErrorCodes.CONCEPT_RESTRICTION_NOT_A_RELATIONSHIP)
      }
   }

   describe("concepts are kept apart from models (plan 2.1.1)") {
      val doc = """
         $scalars
         concept Person { FirstName, LastName }
         concept Employee inherits Person { EmployeeId }
         model Human {
            firstName : FirstName
            lastName : LastName
         }
         model Staff {
            firstName : FirstName
            lastName : LastName
            employeeId : EmployeeId
         }
      """.compiled()
      val person = doc.concept("Person")
      val employee = doc.concept("Employee")
      val human = doc.model("Human")
      val staff = doc.model("Staff")

      it("a model is not assignable to a concept, even if it has the concept's members") {
         human.isAssignableTo(person).shouldBe(false)
         human.isAssignableTo(person, permitStructurallyCompatible = false).shouldBe(false)
         staff.isAssignableTo(employee).shouldBe(false)
         person.isAssignableTo(human).shouldBe(false)
      }

      it("a model never inherits from a concept") {
         human.inheritsFrom(person).shouldBe(false)
         human.allInheritedTypes.filterIsInstance<Concept>().shouldBeEmpty()
      }

      it("a concept is assignable to the concepts it inherits from, through ordinary inheritance") {
         employee.isAssignableTo(person).shouldBe(true)
         employee.inheritsFrom(person).shouldBe(true)
         person.isAssignableTo(employee).shouldBe(false)
      }

      it("the closest common type of two models is never a concept") {
         val commonType = TypeResolver.findLowestCommonType(listOf(human, staff))
         commonType.shouldNotBeInstanceOf<Concept>()
         commonType.shouldBe(PrimitiveType.ANY)
      }

      it("the closest common type of two concept members is their scalar supertype, not the concept") {
         val commonType = TypeResolver.findLowestCommonType(listOf(doc.type("FirstName"), doc.type("LastName")))
         commonType.shouldBe(PrimitiveType.STRING)
      }
   }

   describe("declaring in one source, and using in another") {
      val ontologySource = """
         namespace com.acme.ontology

         type FirstName inherits String
         type LegalEntityName inherits String
         type EmployeeId inherits String

         concept Person { FirstName }
         concept LegalEntity { LegalEntityName }
         relationship worksFor: Person -> LegalEntity?
         write intent Hire(Person): EmployeeId
      """.trimIndent()
      val usingSource = """
         import com.acme.ontology.Person
         import com.acme.ontology.LegalEntity
         import com.acme.ontology.worksFor
         import com.acme.ontology.FirstName

         namespace com.acme.hr

         concept Employee inherits Person { worksFor -> LegalEntity }
         relationship manages: Employee -> Person[]
         intent FindManager(Employee): FirstName
      """.trimIndent()

      it("resolves concepts, intents and relationships from another source in the same compilation") {
         val doc = listOf(ontologySource, usingSource).compiled()
         doc.concept("com.acme.hr.Employee").inheritsFrom.shouldContainExactly(doc.concept("com.acme.ontology.Person"))
         doc.concept("com.acme.hr.Employee").restrictions.single().relationshipName.fullyQualifiedName
            .shouldBe("com.acme.ontology.worksFor")
         doc.relationship("com.acme.hr.manages").source.shouldBe(doc.concept("com.acme.hr.Employee"))
         doc.intent("com.acme.ontology.Hire").parameters.single().type.shouldBe(doc.concept("com.acme.ontology.Person"))
      }

      it("resolves concepts, intents and relationships from a previously compiled document") {
         val ontology = ontologySource.compiled()
         val (errors, doc) = Compiler(CharStreams.fromString(usingSource), importSources = listOf(ontology))
            .compileWithMessages()
         errors.filter { it.severity == Severity.ERROR }.shouldBeEmpty()
         doc.concept("com.acme.hr.Employee").inheritsFrom.single().qualifiedName.shouldBe("com.acme.ontology.Person")
         doc.relationship("com.acme.hr.manages").target!!.toQualifiedName().parameterizedName
            .shouldBe("lang.taxi.Array<com.acme.ontology.Person>")
         // The imported intents and relationships are carried into the new document, as functions and services are
         doc.containsIntent("com.acme.ontology.Hire").shouldBe(true)
         doc.containsRelationship("com.acme.ontology.worksFor").shouldBe(true)
         doc.intent("com.acme.hr.FindManager").parameters.single().type.qualifiedName.shouldBe("com.acme.hr.Employee")
      }

      it("reports redeclaring an imported relationship") {
         val ontology = ontologySource.compiled()
         val (errors, _) = Compiler(
            CharStreams.fromString(
               """
               namespace com.acme.ontology
               relationship worksFor: Person -> LegalEntity
               """.trimIndent()
            ),
            importSources = listOf(ontology)
         ).compileWithMessages()
         errors.shouldContainMessageStartingWith("Symbol com.acme.ontology.worksFor is already declared")
      }

      it("merges documents holding intents and relationships") {
         val ontology = ontologySource.compiled()
         val hr = Compiler(CharStreams.fromString(usingSource), importSources = listOf(ontology)).compile()
         val merged = ontology.merge(hr)
         merged.relationships.map { it.qualifiedName }.shouldContain("com.acme.hr.manages")
         merged.relationships.map { it.qualifiedName }.shouldContain("com.acme.ontology.worksFor")
         merged.intents.map { it.qualifiedName }.shouldContain("com.acme.ontology.Hire")
      }

      it("groups intents and relationships by namespace") {
         val ontology = ontologySource.compiled()
         val namespaced = ontology.toNamespacedDocs().single { it.namespace == "com.acme.ontology" }
         namespaced.intents.map { it.qualifiedName }.shouldContainExactly("com.acme.ontology.Hire")
         namespaced.relationships.map { it.qualifiedName }.shouldContainExactly("com.acme.ontology.worksFor")
         namespaced.relationships.map { it.qualifiedName }.shouldNotContain("com.acme.hr.manages")
      }
   }
})

fun List<CompilationError>.shouldHaveErrorCode(errorCode: ErrorCodes) {
   val errorCodes = this.map { it.errorCode }
   if (!errorCodes.contains(errorCode.errorCode)) {
      throw AssertionError(
         "Expected an error with code ${errorCode.errorCode}, but got:\n" +
            this.joinToString("\n") { "${it.errorCode}: ${it.detailMessage}" }.ifEmpty { "no errors" }
      )
   }
}
