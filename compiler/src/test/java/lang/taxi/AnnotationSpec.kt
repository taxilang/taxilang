package lang.taxi

import com.winterbe.expekt.should
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import lang.taxi.linter.LinterRules
import lang.taxi.messages.Severity
import lang.taxi.types.EnumMember
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail

class AnnotationSpec : DescribeSpec({
   describe("annotations") {
      it("should compile annotation with no fields") {
         """
            annotation Foo
         """.compiled()
            .annotation("Foo")
            .fields.should.be.empty
      }
      it("should compile annotation in namespace") {
         """
            namespace acme {
               annotation Foo
            }
         """.compiled()
            .annotation("acme.Foo")
            .should.not.be.`null`
      }
      it("should compile annotation with empty body") {
         """
            annotation Foo {}
         """.compiled()
            .annotation("Foo")
            .fields.should.be.empty
      }

      it("should be possible to define annotations with string fields") {
         """
            type Name inherits String
             annotation OwnedBy {
               name : Name
             }
         """.compiled()
            .annotation("OwnedBy")
            .field("name")
            .type.qualifiedName.should.equal("Name")
      }
      it("should be possible to define annotations with enum fields") {
         """
            enum Quality {
               HIGH, MEDIUM, BAD
             }
             annotation DataQuality {
               quality : Quality
             }
         """.compiled()
            .annotation("DataQuality")
            .field("quality")
            .type.qualifiedName.should.equal("Quality")
      }

      it("is an error to define annotations with types that cannot be resolved") {
         val errors = """
            annotation Owner {
               person: Person
            }
         """.validated()
         errors.should.have.size(1)
         errors.first().detailMessage.should.equal("Person is not defined")
      }


      it("should be possible to use an annotation that has not been compiled, to support backwards compatability") {
         """
            @DataQuality(quality = "MEDIUM")
             model Foo {}
         """.compiled()
            .objectType("Foo")
            .annotation("DataQuality")
            .should.not.be.`null`
      }

      it("is possible to declare parameters of annotations using reserved words") {
         val annotation = """
            @Table( table = "foo" )
            model Foo{}
         """.compiled()
            .model("Foo")
            .annotation("Table")
         annotation.parameter("table")!!.shouldBe("foo")
      }
      it("lists undeclared annotations") {
         """
             @AnonModelAnnotation
             model Foo {
               @AnonFieldAnnotation
               field : String
             }
             @AnonServiceAnnotation
             service Service {
               @AnonOperationAnnotation
               operation foo()
             }
         """.compiled()
            .undeclaredAnnotationNames
            .map { it.fullyQualifiedName }
            .should.contain.elements(
               "AnonModelAnnotation",
               "AnonFieldAnnotation",
               "AnonServiceAnnotation",
               "AnonOperationAnnotation"
            )
      }

      it("should resolve compiled annotations within the same namespace") {}
      it("should be possible to declare enums within annotation usage") {
         val annotation = """
            enum Quality {
               HIGH, MEDIUM, BAD
             }
             annotation DataQuality {
               quality : Quality
             }
             @DataQuality(quality = Quality.MEDIUM)
             model Foo {}
         """.compiled()
            .objectType("Foo")
            .annotation("DataQuality")
         val enumMember = annotation.parameters["quality"] as EnumMember
         enumMember.enum.qualifiedName.should.equal("Quality")
         enumMember.value.name.should.equal("MEDIUM")
      }

      it("should not attempt to resolve a model or type with the same name as an annotation class") {
         val schema = """
            type Id inherits String
            model Foo {
               @Id // This should not attempt to resolve against the Id type defined above
               recordId : Id
            }
         """.compiled()
         val field = schema.model("Foo").field("recordId")
         field.annotations[0].type.should.be.`null`
         field.annotations[0].qualifiedName.should.equal("Id")
         field.type.qualifiedName.should.equal("Id")
      }

      describe("default values on annotation attributes") {
         it("should assign default values if not specified") {
            val doc = """
               annotation Hello {
                  value : String  = "hello"
               }

               model Person {
                  @Hello
                  a : String

                  @Hello("world")
                  b: String
               }
            """.compiled()
            doc.model("Person")
               .field("a")
               .annotation("Hello")
               .parameter("value").shouldBe("hello")

            doc.model("Person")
               .field("b")
               .annotation("Hello")
               .parameter("value")
               .shouldBe("world")

         }
      }
      describe("when a type exists in the same namespace with the same name as an imported annotation type, an annotation is correctly resovled against the annotation type") {
         val schemaA = """
            namespace annotations

            annotation Id
         """.trimIndent()
         val schemaB = """
            import annotations.Id

            namespace acme
            type Id inherits String

            model Foo {
               @Id
               recordId : Id
            }

         """.trimIndent()

         it("should resolve types correctly when the annotations are compiled before the field") {
            val doc = Compiler.forStrings(listOf(schemaA, schemaB))
               .compile()
            val field = doc.model("acme.Foo")
               .field("recordId")
            field.type.qualifiedName.should.equal("acme.Id")
            field.annotations[0].qualifiedName.should.equal("annotations.Id")
         }
         it("should resolve types correctly when the field is compiled before the annotation") {
            val doc = Compiler.forStrings(listOf(schemaB, schemaA))
               .compile()
            val field = doc.model("acme.Foo")
               .field("recordId")
            field.type.qualifiedName.should.equal("acme.Id")
            field.annotations[0].qualifiedName.should.equal("annotations.Id")
         }


      }
      it("unresolved annotations do not inherit namespace") {
         val annotations = """
            namespace acme {
               model Foo {
                  @Id
                  recordId : String
               }
            }
         """.compiled()
            .model("acme.Foo")
            .field("recordId")
            .annotations
         annotations[0].qualifiedName.should.equal("Id")

      }

      describe("compilation errors in using annotations") {
         val schema = """
            enum Quality {
               HIGH, MEDIUM, BAD
             }
             annotation DataQuality {
               quality : Quality
             }
         """.trimIndent()
         it("should raise an error if an annotation usage does not include all args") {
            val errors = """
            $schema

             @DataQuality
             model Foo {}
         """.validated()
            errors.should.have.size(1)
            errors.first().detailMessage.should.equal("Annotation DataQuality requires member 'quality' which was not supplied")
         }
         it("should raise an error if an annotation usage includes an arg that isn't delcared") {
            val errors = """
            $schema

             @DataQuality(quality = Quality.MEDIUM, foo = "bar")
             model Foo {}
         """.validated()
            errors.should.have.size(1)
            errors.first().detailMessage.should.equal("Unexpected property - 'foo' is not a member of DataQuality")
         }
         it("should raise an error if an annotation references an invalid member of an enum") {
            val errors = """
            $schema

             @DataQuality(quality = Quality.Foo)
             model Foo {}
         """.validated()
            errors.should.have.size(1)
            errors.first().detailMessage.should.equal("Quality does not have a member Foo")
         }

         it("should raise an error if an annotation usage includes incorrect types") {
            val errors = """
            enum Quality {
               HIGH, MEDIUM, BAD
             }
             annotation DataQuality {
               quality : Quality
             }
             @DataQuality(quality = "bar")
             model Foo {}
         """.validated()
            errors.should.have.size(1)
            errors.first().detailMessage.should.equal("Invalid Value. bar is not assignable to a parameter of Type Quality")
         }
      }


      it("should resolve compiled annotations using imports") {
         val srcA = """
            namespace foo {
               enum Quality {
               HIGH, MEDIUM, BAD
             }
             annotation DataQuality {
               quality : Quality
             }
            }
         """.trimIndent()
         val srcB = """
import foo.Quality
import foo.DataQuality
namespace bar

@DataQuality(quality = Quality.HIGH)
model Thing {}
         """.trimIndent()
         val objectType = Compiler.forStrings(srcA, srcB)
            .compile()
            .objectType("bar.Thing")
         val annotation = objectType.annotation("foo.DataQuality")
         annotation.type!!.qualifiedName.should.equal("foo.DataQuality")
         val enumParam = annotation.parameters["quality"] as EnumMember
         enumParam.enum.qualifiedName.should.equal("foo.Quality")
         enumParam.value.name.should.equal("HIGH")
      }
      it("should resolve compiled annotations that are used before they're declared") {
         val annotation = """
@DataQuality(quality = Quality.HIGH)
model Foo {}
annotation DataQuality {
// Just for fun, use an enum before it's declared too.
   quality : Quality
}
enum Quality {
 HIGH, MEDIUM, BAD
}
         """.compiled()
            .objectType("Foo")
            .annotation("DataQuality")
         annotation.type?.qualifiedName?.should?.equal("DataQuality")
         val qualityParam = annotation.parameter("quality") as EnumMember
         qualityParam.value.name.should.equal("HIGH")

      }
   }
})

class AnnotationTypeTest {
   @Test
   fun `annotations can be applied omitting optional properties `() {
      val annotation = """
         annotation Foo {
            firstName : String?
            lastName: String?
         }

         @Foo( firstName = 'Jimmy' )
         model Thing {}
      """.compiled()
         .model("Thing")
         .annotation("Foo")
      annotation.parameter("firstName").should.equal("Jimmy")
      annotation.parameter("lastName").should.be.`null`
   }

   @Test
   fun `annotations values can be specified in any order `() {
      val schema = """
         annotation Foo {
            firstName : String?
            lastName: String?
         }

         @Foo( firstName = 'Jimmy', lastName = "Spratt" )
         model ThingOne {}

         @Foo( lastName = "Spratt", firstName = 'Jimmy' )
         model ThingTwo {}
      """.compiled()
      val annotation1 = schema.model("ThingOne")
         .annotation("Foo")
      annotation1.parameter("firstName").should.equal("Jimmy")
      annotation1.parameter("lastName").should.equal("Spratt")

      val annotation2 = schema.model("ThingOne")
         .annotation("Foo")
      annotation2.parameter("firstName").should.equal("Jimmy")
      annotation2.parameter("lastName").should.equal("Spratt")
   }

   @Test
   fun `annotation can have an array parameter`() {
      val schema = """
         type HttpErrorCode inherits Int
         annotation Foo {
            errorCodes : HttpErrorCode[]
         }

         @Foo(errorCodes = [502, 504, 506] )
         model ThingOne {}
      """.compiled()

      val annotationWithAListValue = schema.model("ThingOne")
         .annotation("Foo")

      annotationWithAListValue.parameter("errorCodes").should.equal(listOf(502, 504, 506))
   }

   @Test
   fun `annotation can have an annotation parameter`() {
      val schema = """
         type HttpErrorCode inherits Int

          annotation Bar {
            param: Foo
         }


         annotation Foo {
            errorCodes : HttpErrorCode[]
         }
         @Bar(param = @Foo( errorCodes = [502, 504, 506]) )
         model ThingOne {}
      """.compiled()

      val annotationWithAListValue = schema.model("ThingOne")
         .annotation("Bar")

      annotationWithAListValue.parameter("param").should.equal(mapOf("errorCodes" to listOf(502, 504, 506)))
   }

   @Test
   fun `compilation error is generated when array param values are not correct`() {
      val compilationMessages = """
         type HttpErrorCode inherits Int
         annotation Foo {
            errorCodes : HttpErrorCode[]
         }

         @Foo(errorCodes = [502, "504", 506] )
         model ThingOne {}
      """.validated()

      compilationMessages.should.have.size(1)
      compilationMessages[0].severity.should.equal(Severity.ERROR)
      compilationMessages[0].detailMessage.should.equal("Type mismatch. Type of HttpErrorCode is not assignable to type lang.taxi.String")
   }

   @Test
   fun `compiler detects invalid enum assignment`() {
      val annotation = """
            enum Quality {
               HIGH, MEDIUM, BAD
             }

             enum HttpMethod {
               POST, GET
             }
             annotation DataQuality {
               quality : Quality
             }

             @DataQuality(quality = HttpMethod.GET)
             model Foo {}
         """.validated()
      annotation.size.should.equal(1)
      annotation.first().severity.should.equal(Severity.ERROR)
      annotation.first().detailMessage.should.equal("Type mismatch. Type of Quality is not assignable to type HttpMethod")
   }

   @Test
   fun `annotations can inherit other annotations`() {
      val annotation = """
         annotation RuleA {
            message : String
         }

         annotation RuleB inherits RuleA {
            errorCode : Int
         }
      """.compiled()
         .annotation("RuleB")
      annotation.allFields.shouldHaveSize(2)
      annotation.inheritsFrom.shouldHaveSize(1)
      annotation.inheritsFrom.map { it.qualifiedName }
         .single().shouldBe("RuleA")
   }

   @Test
   fun `annotations cannot inherit types that are not annotations`() {
      """
         type RuleA
          annotation RuleB inherits RuleA {
            errorCode : Int
         }
      """.validated()
         .shouldContainMessage("RuleB cannot inherits from RuleA as RuleA is not an annotation")
   }

   @Test
   fun `types cannot inherit annotations`() {
      """
         type RuleA inherits RuleB
          annotation RuleB {
            errorCode : Int
         }
      """.validated()
         .shouldContainMessage("A type cannot inherit from an annotation")
   }


   @Test
   fun `an annotation may pass an object`() {
      val annotation = """
         model Error {
            message : String
         }
         annotation Rule {
            error : Error
         }

         @Rule(error = { message: "Name must not be null" })
         type Name inherits String
      """.compiled()
         .type("Name")
         .annotations[0]

      val parameterValue = annotation.parameters["error"]
         .shouldBeInstanceOf<Map<*,*>>()
      parameterValue.shouldBe(mapOf("message" to "Name must not be null"))
   }

   @Test
   fun `an annotation may not pass an object that violates the type contract`() {
      """
         model Error {
            message : String
         }
         annotation Rule {
            error : Error
         }

         @Rule(error = { thisIsntTheField: "Name must not be null" })
         type Name inherits String
      """.validated()
         .shouldContainMessage("Type Error has no field thisIsntTheField")
   }

   @Test
   fun `an annotation may pass an inherited object`() {
      val annotation = """
         model Error {
            message : String
         }
         annotation Rule {
            error : Error
         }
         annotation NotEmpty inherits Rule {}

         @NotEmpty(error = { message: "Name must not be null" })
         type Name inherits String

      """.compiled()
         .type("Name")
         .annotations[0]

      val parameterValue = annotation.parameters["error"]
         .shouldBeInstanceOf<Map<*,*>>()
      parameterValue.shouldBe(mapOf("message" to "Name must not be null"))
   }

   @Test
   fun `it is invalid not to populate an inherited property`() {
      """
         annotation Rule {
            error : String
         }
         annotation NotEmpty inherits Rule {}

         @NotEmpty()
         type Name inherits String
      """.validated()
         .shouldContainMessage("Annotation NotEmpty requires member 'error' which was not supplied")
   }

   @Test
   fun `inherited properties may use defaults`() {
      """
         annotation Rule {
            error : String = "Foo"
         }
         annotation NotEmpty inherits Rule {}

         @NotEmpty()
         type Name inherits String
      """.compiled()
         .type("Name")
         .annotations[0]
         .parameters["error"]
         .shouldBe("Foo")
   }

   @Test
   fun `can look up annotations by name`() {
      val schema = """
         annotation Rule {
            error : String = "Foo"
         }
         annotation NotEmpty inherits Rule {}
      """.compiled()
      schema.annotationTypes.shouldHaveSize(3) // Includes @Format
   }

   @Test
   fun `when the nested annotation type is invalid compiler detects`() {
      val errors = """
         type HttpErrorCode inherits Int
          annotation Bar {
            param: Foo
         }


         annotation Baz {}
         annotation Foo {
            errorCodes : HttpErrorCode[]
         }
         @Bar( param = @Baz() ) // Baz is not assignable to param
         model ThingOne

      """.validated()

      errors.size.should.equal(1)
      errors.first().detailMessage.should.equal("Type mismatch. Type of Foo is not assignable to type Baz")
      errors.first().severity.should.equal(Severity.ERROR)
   }

}
