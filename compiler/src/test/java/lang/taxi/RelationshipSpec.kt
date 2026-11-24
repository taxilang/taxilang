package lang.taxi

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import lang.taxi.types.ArrayType

/**
 * Compiling `relationship` declarations.
 * Test names start with the rule (eg: R1) or test number from the ontology primitives spec, where one applies.
 */
class RelationshipSpec : DescribeSpec({
   val schema = """
      type FirstName inherits String
      type LegalEntityName inherits String
      concept Person { FirstName }
      concept LegalEntity { LegalEntityName }
      model Employer { name : LegalEntityName }
   """.trimIndent()

   describe("27. compiling relationships") {
      val doc = """
         $schema
         [[ The legal entity a person is employed by. ]]
         relationship worksFor: Person -> LegalEntity?
         relationship employs: LegalEntity -> Person[]
         relationship registeredWith: LegalEntity -> LegalEntity {}
      """.compiled()

      it("27. compiles an optional target") {
         val worksFor = doc.relationship("worksFor")
         worksFor.source.shouldBe(doc.concept("Person"))
         worksFor.target.shouldBe(doc.concept("LegalEntity"))
         worksFor.targetNullable.shouldBe(true)
         worksFor.typeDoc.shouldBe("The legal entity a person is employed by.")
      }

      it("27. compiles a collection target") {
         val employs = doc.relationship("employs")
         val target = employs.target.shouldBeInstanceOf<ArrayType>()
         target.memberType.shouldBe(doc.concept("Person"))
         employs.targetNullable.shouldBe(false)
      }

      it("27. compiles a required target, with an empty body") {
         val registeredWith = doc.relationship("registeredWith")
         registeredWith.target.shouldBe(doc.concept("LegalEntity"))
         registeredWith.targetNullable.shouldBe(false)
      }

      it("a relationship is not a type") {
         doc.containsType("worksFor").shouldBe(false)
      }
   }

   describe("R1, 27. the source must be a single concept") {
      it("R1, 27. rejects an array of concepts as the source") {
         """
            $schema
            relationship employs: Person[] -> LegalEntity
         """.validated().shouldHaveErrorCode(ErrorCodes.RELATIONSHIP_INVALID_SOURCE)
      }

      it("R1. rejects a model as the source") {
         """
            $schema
            relationship employs: Employer -> Person[]
         """.validated().shouldHaveErrorCode(ErrorCodes.RELATIONSHIP_INVALID_SOURCE)
      }

      it("R1. rejects a scalar type as the source") {
         """
            $schema
            relationship named: FirstName -> Person
         """.validated().shouldHaveErrorCode(ErrorCodes.RELATIONSHIP_INVALID_SOURCE)
      }
   }

   describe("R2, 27. the target must be a concept") {
      it("R2, 27. rejects a model as the target") {
         """
            $schema
            relationship worksFor: Person -> Employer?
         """.validated().shouldHaveErrorCode(ErrorCodes.RELATIONSHIP_INVALID_TARGET)
      }

      it("R2. rejects a scalar type as the target") {
         """
            $schema
            relationship named: Person -> FirstName
         """.validated().shouldHaveErrorCode(ErrorCodes.RELATIONSHIP_INVALID_TARGET)
      }

      it("R2. rejects a union as the target") {
         """
            $schema
            relationship knows: Person -> Person | LegalEntity
         """.validated().shouldHaveErrorCode(ErrorCodes.RELATIONSHIP_INVALID_TARGET)
      }

      it("R2. reports problems with the source and the target together") {
         val errorCodes = """
            $schema
            relationship broken: Employer -> FirstName
         """.validated().map { it.errorCode }
         errorCodes.shouldBe(listOf(ErrorCodes.RELATIONSHIP_INVALID_SOURCE.errorCode, ErrorCodes.RELATIONSHIP_INVALID_TARGET.errorCode))
      }
   }

   describe("27. relationship bodies must be empty") {
      it("27. accepts an empty body") {
         """
            $schema
            relationship worksFor: Person -> LegalEntity? {}
         """.validated().errors().shouldBeEmpty()
      }

      it("27. rejects a body with content, but still defines the relationship") {
         val (errors, doc) = Compiler(
            """
            $schema
            relationship worksFor: Person -> LegalEntity? {
               inverse employs
            }
            """.trimIndent()
         ).compileWithMessages()
         errors.shouldHaveErrorCode(ErrorCodes.RELATIONSHIP_BODY_UNSUPPORTED)
         doc.relationship("worksFor").target.shouldBe(doc.concept("LegalEntity"))
      }
   }

   // R3 uses the existing duplicate declaration check, which reports errors without an error code.
   describe("R3. relationship names must not collide") {
      it("R3. rejects a relationship with the same name as a type") {
         """
            $schema
            relationship FirstName: Person -> LegalEntity
         """.validated().shouldContainMessageStartingWith("Symbol FirstName is already declared")
      }

      it("R3. rejects a relationship with the same name as a function") {
         """
            $schema
            declare function worksFor(FirstName): LegalEntityName
            relationship worksFor: Person -> LegalEntity
         """.validated().shouldContainMessageStartingWith("Symbol worksFor is already declared")
      }

      it("R3. rejects two relationships with the same name") {
         """
            $schema
            relationship worksFor: Person -> LegalEntity
            relationship worksFor: Person -> LegalEntity?
         """.validated().shouldContainMessageStartingWith("Symbol worksFor is already declared")
      }
   }
})
