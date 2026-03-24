package lang.taxi.generators.java

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import lang.taxi.Compiler
import lang.taxi.generators.TaxiProjectEnvironment
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.types.ArrayType
import lang.taxi.types.ObjectType
import lang.taxi.types.QualifiedName
import org.junit.jupiter.api.Test
import java.nio.file.Path

class JavaGeneratorTest {

   @Test
   fun `generates record from simple type`() {
      val taxi = """
type Person {
    firstName : String
    lastName : String
    age : Int
    living : Boolean
}
      """.trimIndent()

      val output = compileAndGenerate(taxi)
      output shouldContain "public record Person("
      output shouldContain "@DataType("
      output shouldContain """value = "Person""""
      output shouldContain "imported = true"
      output shouldContain "String firstName"
      output shouldContain "String lastName"
   }

   @Test
   fun `generates record with namespace`() {
      val taxi = """
namespace com.foo {
    type Person {
        firstName : String
        lastName : String
    }
}
      """.trimIndent()

      val output = compileAndGenerate(taxi)
      output shouldContain "package com.foo;"
      output shouldContain "public record Person("
      output shouldContain """value = "com.foo.Person""""
      output shouldContain "String firstName"
      output shouldContain "String lastName"
   }

   @Test
   fun `generates interface for empty marker type`() {
      val taxi = """
type Instrument
      """.trimIndent()

      val output = compileAndGenerate(taxi)
      output shouldContain "public interface Instrument"
      output shouldContain "@DataType("
      output shouldContain """value = "Instrument""""
      output shouldNotContain "record Instrument"
   }

   @Test
   fun `scalar types that inherit from primitive are not generated as separate files`() {
      val taxi = """
type Name inherits String
      """.trimIndent()

      val output = compileAndGenerate(taxi)
      // Scalars have no distinct Java representation — no file is generated
      output shouldNotContain "interface Name"
      output shouldNotContain "record Name"
      output shouldNotContain "class Name"
   }

   @Test
   fun `scalar field types use underlying java type with DataType annotation on parameter`() {
      val taxi = """
type CurrencySymbol inherits String
type MoneyAmount inherits Decimal
type Money {
    currency : CurrencySymbol
    amount : MoneyAmount
}
      """.trimIndent()

      val output = compileAndGenerate(taxi)
      output shouldContain "public record Money("
      // Parameters use underlying Java types, not the scalar type names
      output shouldContain "String currency"
      output shouldContain "BigDecimal amount"
      // Each scalar parameter carries a @DataType annotation
      output shouldContain """value = "CurrencySymbol""""
      output shouldContain """value = "MoneyAmount""""
      // No separate files for the scalars
      output shouldNotContain "interface CurrencySymbol"
      output shouldNotContain "interface MoneyAmount"
   }

   @Test
   fun `type alias produces no separate file and is annotated inline`() {
      val taxi = """
type FirstName inherits String
type alias GivenName as FirstName
type Person {
    givenName : GivenName
}
      """.trimIndent()

      val output = compileAndGenerate(taxi)
      // TypeAlias has no Java equivalent — no separate file
      output shouldNotContain "interface GivenName"
      output shouldNotContain "record GivenName"
      // The field uses the underlying type (String), annotated with @DataType for the alias
      output shouldContain "String givenName"
      output shouldContain """value = "GivenName""""
   }

   @Test
   fun `generates simple enum`() {
      val taxi = """
enum Gender {
    MALE,
    FEMALE
}
      """.trimIndent()

      val output = compileAndGenerate(taxi)
      output shouldContain "public enum Gender"
      output shouldContain "MALE"
      output shouldContain "FEMALE"
      output shouldContain "@DataType("
      output shouldContain """value = "Gender""""
   }

   @Test
   fun `generates enum with string values`() {
      val taxi = """
enum Country {
    NEW_ZEALAND('NZ'),
    AUSTRALIA('AUS')
}
      """.trimIndent()

      val output = compileAndGenerate(taxi)
      output shouldContain "public enum Country"
      output shouldContain """NEW_ZEALAND("NZ")"""
      output shouldContain """AUSTRALIA("AUS")"""
      output shouldContain "String value"
      output shouldContain "getValue()"
   }

   @Test
   fun `generates enum with integer values`() {
      val taxi = """
enum CountryCode {
    NEW_ZEALAND(64),
    AUSTRALIA(61)
}
      """.trimIndent()

      val output = compileAndGenerate(taxi)
      output shouldContain "public enum CountryCode"
      output shouldContain "NEW_ZEALAND(64)"
      output shouldContain "AUSTRALIA(61)"
      output shouldContain "int value"
      output shouldContain "getValue()"
   }

   @Test
   fun `inherited enum produces no file since Java does not support enum inheritance`() {
      val taxi = """
enum Direction { Buy, Sell }
enum BankDirection inherits Direction
      """.trimIndent()

      val output = compileAndGenerate(taxi)
      output shouldContain "public enum Direction"
      output shouldContain "Buy"
      output shouldContain "Sell"
      // Inherited enum produces no Java file
      output shouldNotContain "BankDirection"
   }

   @Test
   fun `generates arrays as List`() {
      val taxi = """
namespace com.foo {
    type Person {
        firstName : String
        friends : Person[]
    }
}
      """.trimIndent()

      val output = compileAndGenerate(taxi)
      output shouldContain "public record Person("
      output shouldContain "String firstName"
      output shouldContain "List<"
   }

   @Test
   fun `record implements interface when inheriting from empty non-primitive type`() {
      val taxi = """
type Instrument
type Money inherits Instrument {
    currency : CurrencySymbol inherits String
    amount : MoneyAmount inherits Decimal
}
      """.trimIndent()

      val output = compileAndGenerate(taxi)
      output shouldContain "public interface Instrument"
      output shouldContain "public record Money("
      output shouldContain "implements Instrument"
      // Fields use underlying types with @DataType annotations
      output shouldContain "String currency"
      output shouldContain "BigDecimal amount"
      output shouldContain """value = "CurrencySymbol""""
      output shouldContain """value = "MoneyAmount""""
   }

   @Test
   fun `generates object field properties`() {
      val output =compileAndGenerate("""
         model Address {
            street : Street inherits String
         }
         model Person {
            name : Name inherits String
            address : Address
         }
      """.trimIndent())
      output.shouldContain("""@DataType(
    value = "Person",
    imported = true
)
public record Person(@DataType(value = "Name", imported = true) String name, Address address) {
}""")
      output.shouldContain("""@DataType(
    value = "Address",
    imported = true
)
public record Address(@DataType(value = "Street", imported = true) String street) {
}""")

   }

   @Test
   fun `record inheriting another record includes all fields`() {
      val taxi = """
model Money {
    currency : CurrencySymbol inherits String
    amount : MoneyAmount inherits Decimal
}
type Notional inherits Money
      """.trimIndent()

      val output = compileAndGenerate(taxi)
      output shouldContain "public record Money("
      // Notional inherits Money's fields (allFields includes inherited fields)
      output shouldContain "public record Notional("
      // Java records can't extend records, so no "extends Money"
      output shouldNotContain "extends Money"
   }

   @Test
   fun `filters types by namespace`() {
      val taxi = """
namespace com.foo {
    type Person {
        name : String
    }
}
namespace com.bar {
    type Company {
        name : String
    }
}
      """.trimIndent()

      val taxiDoc = Compiler.forStrings(taxi).compile()
      val output = JavaGenerator(typesOrNamespaces = listOf("com.foo"))
         .generate(taxiDoc, emptyList(), MockEnvironment)
         .joinToString("\n") { it.content }

      output shouldContain "record Person"
      output shouldNotContain "record Company"
   }

   @Test
   fun `filters specific type by fully qualified name`() {
      val taxi = """
namespace com.foo {
    type Person {
        name : String
    }
    type Company {
        name : String
    }
}
      """.trimIndent()

      val taxiDoc = Compiler.forStrings(taxi).compile()
      val output = JavaGenerator(typesOrNamespaces = listOf("com.foo.Person"))
         .generate(taxiDoc, emptyList(), MockEnvironment)
         .joinToString("\n") { it.content }

      output shouldContain "record Person"
      output shouldNotContain "record Company"
   }

   @Test
   fun `generates all types when filter list is empty`() {
      val taxi = """
namespace com.foo {
    type Person {
        name : String
    }
}
namespace com.bar {
    type Company {
        name : String
    }
}
      """.trimIndent()

      val taxiDoc = Compiler.forStrings(taxi).compile()
      val output = JavaGenerator(typesOrNamespaces = emptyList())
         .generate(taxiDoc, emptyList(), MockEnvironment)
         .joinToString("\n") { it.content }

      output shouldContain "record Person"
      output shouldContain "record Company"
   }

   @Test
   fun `filters types with multiple namespaces`() {
      val taxi = """
namespace com.foo {
    type Person {
        name : String
    }
}
namespace com.bar {
    type Company {
        name : String
    }
}
namespace com.baz {
    type Product {
        name : String
    }
}
      """.trimIndent()

      val taxiDoc = Compiler.forStrings(taxi).compile()
      val output = JavaGenerator(typesOrNamespaces = listOf("com.foo", "com.bar"))
         .generate(taxiDoc, emptyList(), MockEnvironment)
         .joinToString("\n") { it.content }

      output shouldContain "record Person"
      output shouldContain "record Company"
      output shouldNotContain "record Product"
   }

   @Test
   fun `anonymous type record has no DataType annotation on the class`() {
      // Anonymous types have no stable Taxi identity, so @DataType would reference a
      // generated internal name that callers cannot depend on.
      val taxiDoc = Compiler.forStrings(
         """
         namespace com.example
         model Flight { number: FlightNumber inherits String }
         query FindFlight { find { Flight[] } as { id: FlightNumber }[] }
         """.trimIndent()
      ).compile()

      val anonymousType = taxiDoc.types.filterIsInstance<ObjectType>().first { it.anonymous }

      val output = JavaGenerator(
         typesOrNamespaces = listOf(anonymousType.qualifiedName),
         nameOverrides = mapOf(anonymousType.qualifiedName to QualifiedName("com.example", "FindFlightResult")),
         includeAnonymousTypes = true
      ).generate(taxiDoc, emptyList(), MockEnvironment)
         .joinToString("\n") { it.content }

      output shouldContain "public record FindFlightResult("
      // Class-level @DataType must be absent — the anonymous type has no referenceable Taxi name
      output shouldNotContain """@DataType(value = "com.example.FindFlightResult""""
      // Field-level @DataType for the named scalar field type is still present
      output shouldContain """@DataType(value = "com.example.FlightNumber""""
   }

   @Test
   fun `correctly generates nested anonymous types`() {
      // Anonymous types have no stable Taxi identity, so @DataType would reference a
      // generated internal name that callers cannot depend on.
      val taxiDoc = Compiler.forStrings(
         """
         namespace com.example
         model Flight {
            number: FlightNumber inherits String
            seats : SeatCount inherits Int
         }
         query FindFlight { find { Flight[] } as {
              identifiers : {
                 id: FlightNumber
              }
              seating: {
                capacity: {
                  available : SeatCount
                }
              }

            }[]
         }
         """.trimIndent()
      ).compile()

      val arrayType = taxiDoc.queries.single()
         .returnType as ArrayType

      val anonymousType = arrayType.memberType
      val sources = JavaGenerator(
         typesOrNamespaces = listOf(anonymousType.qualifiedName),
         nameOverrides = mapOf(anonymousType.qualifiedName to QualifiedName("com.example", "FindFlightResult")),
         includeAnonymousTypes = true
      ).generate(taxiDoc, emptyList(), MockEnvironment)

      val output = sources.joinToString("\n") { it.content }

      // Outer record uses the overridden name, not the internal anonymous name
      output shouldContain "public record FindFlightResult("
      output shouldNotContain "AnonymousType"

      // Nested anonymous types get generated as separate records named {Parent}${fieldName}
      output shouldContain $$"public record FindFlightResult$Identifiers("
      output shouldContain $$"public record FindFlightResult$Seating("

      // Outer record references the nested types by their Java names
      output shouldContain $$"FindFlightResult$Identifiers identifiers"

      output.shouldContain(
         $$"""public record FindFlightResult$Seating$Capacity(
    @DataType(value = "com.example.SeatCount", imported = true) Integer available) {
}"""
      )

      // Nested records contain their scalar fields with @DataType
      output shouldContain """@DataType(value = "com.example.FlightNumber", imported = true) String id"""
      output shouldContain """@DataType(value = "com.example.SeatCount", imported = true) Integer available"""

      // No @DataType on the anonymous classes themselves
      output shouldNotContain """@DataType(value = "com.example.FindFlightResult""""
      output shouldNotContain $$"""@DataType(value = "com.example.FindFlightResult$"""

   }


   @Test
   fun `named types still receive DataType annotation`() {
      // Regression: the anonymous-type suppression must not affect named types.
      val output = compileAndGenerate(
         """
         namespace com.example {
            type FlightNumber inherits String
            type Flight {
               number : FlightNumber
            }
         }
         """.trimIndent()
      )

      // Class-level @DataType may be single- or multi-line formatted; check the value member
      output shouldContain """value = "com.example.Flight""""
   }

   @Test
   fun `field whose type is anonymous does not receive inline DataType annotation`() {
      // When a field's type is itself anonymous (e.g., a nested inline projection),
      // no @DataType should be emitted for that parameter.
      val taxiDoc = Compiler.forStrings(
         """
         namespace com.example
         model Flight { number: FlightNumber inherits String }
         query FindFlight {
            find { Flight[] } as {
               identifiers: { id: FlightNumber }
            }[]
         }
         """.trimIndent()
      ).compile()

      val outerAnon = taxiDoc.types.filterIsInstance<ObjectType>()
         .filter { it.anonymous }
         .maxByOrNull { it.allFields.size }!!

      val output = JavaGenerator(
         typesOrNamespaces = listOf(outerAnon.qualifiedName),
         nameOverrides = mapOf(outerAnon.qualifiedName to QualifiedName("com.example", "FindFlightResult")),
         includeAnonymousTypes = true
      ).generate(taxiDoc, emptyList(), MockEnvironment)
         .joinToString("\n") { it.content }

      output shouldContain "public record FindFlightResult("
      // The nested anonymous field type has no stable name — no @DataType on that parameter
      output shouldNotContain """@DataType(value = "com.example.FindFlightResult""""
   }

   @Test
   fun `generated path uses java extension`() {
      val taxi = """
namespace com.example {
    type Foo {
        bar : String
    }
}
      """.trimIndent()

      val taxiDoc = Compiler.forStrings(taxi).compile()
      val sources = JavaGenerator().generate(taxiDoc, emptyList(), MockEnvironment)
      val fooSource = sources.first { it.content.contains("record Foo") }
      assert(fooSource.path.toString().endsWith(".java")) {
         "Expected .java extension but got: ${fooSource.path}"
      }
   }
}

fun compileAndGenerate(taxi: String): String {
   val taxiDoc = Compiler.forStrings(taxi).compile()
   val output = JavaGenerator().generate(taxiDoc, emptyList(), MockEnvironment)
   return output.joinToString("\n") { it.content }
}

object MockEnvironment : TaxiProjectEnvironment {
   override val projectRoot: Path
      get() = TODO("Not yet implemented")
   override val outputPath: Path
      get() = TODO("Not yet implemented")
   override val project: TaxiPackageProject
      get() = TODO("Not yet implemented")
}
