package lang.taxi

import com.winterbe.expekt.should
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import lang.taxi.types.IntersectionType
import lang.taxi.types.PrimitiveType
import lang.taxi.types.UnionType
import org.spekframework.spek2.Spek
import org.spekframework.spek2.style.specification.describe

class AssignmentSpec : DescribeSpec({
   describe("Type assignment rules") {
      val schema = """
      type EyeColour inherits String
      type Name inherits String
      type alias Identifier as Name

      type FirstName inherits Name
      type alias GivenName as FirstName

      type alias NameList as FirstName[]

      model Person {
         name : FirstName
      }
      type alias Human as Person

   """.compiled()

      it("should calculate isAssignable correctly") {
         schema.type("FirstName").isAssignableTo(schema.type("Name")).should.be.`true`
         schema.type("GivenName").isAssignableTo(schema.type("Name")).should.be.`true`
         schema.type("Name").isAssignableTo(schema.type("FirstName")).should.be.`false`
         schema.type("Name").isAssignableTo(schema.type("GivenName")).should.be.`false`
      }

      it("should consider variance rules when calculating isAssignable") {
         schema.type("FirstName[]").isAssignableTo(schema.type("Name[]")).should.be.`true`
         schema.type("GivenName[]").isAssignableTo(schema.type("Name[]")).should.be.`true`
         schema.type("Name[]").isAssignableTo(schema.type("FirstName[]")).should.be.`false`
         schema.type("Name[]").isAssignableTo(schema.type("GivenName[]")).should.be.`false`
         schema.type("FirstName").isAssignableTo(schema.type("FirstName[]")).should.be.`false`
      }

      it("should consider variance rules across type aliases when calculating isAssignable") {
         schema.type("NameList").isAssignableTo(schema.type("FirstName[]")).should.be.`true`
         schema.type("FirstName[]").isAssignableTo(schema.type("NameList")).should.be.`true`
         schema.type("GivenName[]").isAssignableTo(schema.type("NameList")).should.be.`true`
         schema.type("NameList").isAssignableTo(schema.type("GivenName[]")).should.be.`true`
      }

      it("if types are declared as primitives they are assignable") {
         PrimitiveType.STRING.isAssignableTo(schema.type("FirstName")).should.be.`true`
         PrimitiveType.INTEGER.isAssignableTo(schema.type("FirstName")).should.be.`false`
      }

      it("Any is not assignable to stricter type") {
         schema.type("FirstName").isAssignableTo(schema.type("Any")).should.be.`true`
         schema.type("Any").isAssignableTo(schema.type("FirstName")).should.be.`false`


         schema.type("Any").isAssignableTo(schema.type("Person")).should.be.`false`
         schema.type("Person").isAssignableTo(schema.type("Any")).should.be.`true`
      }

      it("is valid to assign a string to an enum") {
         val schema = """
            enum Country {
               NZ, UK
            }
            type CountryCode inherits String
         """.compiled()
         // Raw strings are ok...
         PrimitiveType.STRING.isAssignableTo(schema.type("Country")).shouldBeTrue()
         // ... but semantic strings are not:
         schema.type("CountryCode").isAssignableTo(schema.type("Country")).shouldBeFalse()
         // ... and other primitives are not
         PrimitiveType.INTEGER.isAssignableTo(schema.type("Country")).shouldBeFalse()
      }

      it("is not assignable when types have same base") {
         val schema = """
            type Age inherits Int
            type Id inherits Int
         """.compiled()
         schema.type("Age").isAssignableTo(schema.type("Id")).shouldBeFalse()
         schema.type("Id").isAssignableTo(schema.type("Age")).shouldBeFalse()
      }

      it("is assignable if value type is raw primitive") {
         val schema = """
            type Name inherits String
            type Age inherits Int
         """.compiled()
         PrimitiveType.STRING.isAssignableTo(schema.type("Name")).shouldBeTrue()
         PrimitiveType.INTEGER.isAssignableTo(schema.type("Age")).shouldBeTrue()
      }


      it("should resolve formatted types to their unformatted underlying type") {
         val schema = """
         type EventDate inherits Instant
         model Source {

             @Format("MM/dd/yy'T'HH:mm:ss.SSSX")
            eventDate : EventDate
         }
         model ThingWithInlineInstant {
            @Format("yyyy-MM-dd'T'HH:mm:ss.SSSX")
            eventDate : Instant
         }
      """.compiled()
         schema.type("EventDate").resolveAliases().qualifiedName.should.equal("EventDate")
         schema.objectType("Source").field("eventDate").type.resolveAliases().qualifiedName.should.equal("EventDate")
         schema.objectType("ThingWithInlineInstant")
            .field("eventDate").type.resolveAliases().qualifiedName.should.equal("lang.taxi.Instant")
      }

      it("is possible to assign nothing to everything") {
         val schema = """
            model Person {
               id : PersonId inherits String
            }
         """.compiled()
         val nothing = schema.type("lang.taxi.Nothing")
         nothing.isAssignableTo(schema.type("Person")).shouldBeTrue()
         nothing.isAssignableTo(schema.type("lang.taxi.Array<Person>")).shouldBeTrue()
         nothing.isAssignableTo(PrimitiveType.VOID).shouldBeTrue()
      }

      describe("Sum types") {
         val schema = """
         model FeedAEvent {
            id : FeedAEventId inherits Int
            message : MessageText inherits String
         }
         model FeedBEvent {
            key : FeedBEventId inherits String
            text : MessageText
         }

         model FeedAEnrichedEvent inherits FeedAEvent {
            timestamp : Timestamp inherits Instant
         }
      """.compiled()
         it("individual types of a union types not assignable") {
            val unionTypeName = UnionType.unionTypeNameFromStrings(listOf("FeedAEvent", "FeedBEvent"))
            val unionType = schema.type(unionTypeName)
            val feedAEventType = schema.type("FeedAEvent")
            val feedAEnrichedEventType = schema.type("FeedAEnrichedEvent")
            val feedBEventType = schema.type("FeedBEvent")


            // The parts of a union type CANNOT be assigned to a union type
            feedAEventType.isAssignableTo(unionType).shouldBeFalse()
            feedAEnrichedEventType.isAssignableTo(unionType).shouldBeFalse()
            feedBEventType.isAssignableTo(unionType).shouldBeFalse()

            // But the inverse is true, as A&B is an "A" and a "B"
            unionType.isAssignableTo(feedAEventType).shouldBeTrue()
            unionType.isAssignableTo(feedBEventType).shouldBeTrue()
            // But A&B does not satisfy a subtype of A
            unionType.isAssignableTo(feedAEnrichedEventType).shouldBeFalse()


            unionType.isAssignableTo(unionType).shouldBeTrue()
         }
         it("individual types of an intersection type are assignable") {
            val intersectionTypeName = IntersectionType.intersectionTypeNameFromStrings(listOf("FeedAEvent", "FeedBEvent"))
            val unionTypeName = UnionType.unionTypeNameFromStrings(listOf("FeedAEvent", "FeedBEvent"))
            val intersectionType = schema.type(intersectionTypeName)
            val feedAEventType = schema.type("FeedAEvent")
            val feedAEnrichedEventType = schema.type("FeedAEnrichedEvent")
            val feedBEventType = schema.type("FeedBEvent")


            // The parts of an intersection type can be assigned to an intersection type
            feedAEventType.isAssignableTo(intersectionType).shouldBeTrue()
            feedAEnrichedEventType.isAssignableTo(intersectionType).shouldBeTrue()
            feedBEventType.isAssignableTo(intersectionType).shouldBeTrue()

            // But not vice-verse
            intersectionType.isAssignableTo(feedAEventType).shouldBeFalse()
            intersectionType.isAssignableTo(feedAEnrichedEventType).shouldBeFalse()
            intersectionType.isAssignableTo(feedBEventType).shouldBeFalse()

            intersectionType.isAssignableTo(intersectionType).shouldBeTrue()
            schema.type(unionTypeName).isAssignableTo(intersectionType).shouldBeTrue()
            intersectionType.isAssignableTo(schema.type(unionTypeName)).shouldBeFalse()
         }
      }
   }
})
