package lang.taxi

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import lang.taxi.expressions.FunctionExpression
import lang.taxi.functions.FunctionAccessor
import lang.taxi.types.ArgumentSelector
import lang.taxi.types.MemberTypeReferenceExpression

/**
 * ORB-1209
 *
 * Regression tests for untyped projection fields whose initializer is a function call,
 * where one of the arguments dereferences a named projection scope.
 *
 * The bug required the conjunction of:
 *  - an UNTYPED field (no `: SomeType` declaration)
 *  - a function-call initializer
 *  - a scope-variable dereference in one of the arguments
 *
 * Remove any one of those three and compilation always succeeded.
 *
 * Cause: the grammar can't distinguish a single-argument function call from a
 * constrained type reference, so `name : upperCase(customer.firstName)` parses as
 * `fieldTypeDeclaration -> typeExpression -> nullableTypeReference(upperCase) +
 * parameterConstraint( (customer.firstName) )`.
 * TokenProcessor.fieldTypeSpecOrError recovers by recompiling the constraint's
 * expressionGroup as the function's argument, but did so with a scope-less
 * ExpressionCompiler - so `customer` was looked up as a type name, and failed.
 *
 * Fix: the scoped arguments are now threaded from the FieldCompiler into
 * fieldTypeSpecOrError, and function arguments are compiled by the calling
 * ExpressionCompiler rather than a fresh, scope-less one.
 */
class Orb1209Spec : DescribeSpec({

   val schema = """
      model Customer {
         firstName : FirstName inherits String
         age : Age inherits Int
      }
      service CustomerService {
         operation findAll():Customer[]
      }
   """.trimIndent()

   describe("ORB-1209 - scope variables in untyped projection fields") {

      // Regression: previously failed with "customer.firstName is not defined"
      it("row 1: untyped field, function call, scope-var field deref") {
         val (_, query) = schema.compiledWithQuery(
            """
            find { Customer[] } as (customer:Customer) -> {
               name: upperCase(customer.firstName)
            }[]
            """.trimIndent()
         )
         query.shouldNotBeNull()

         val nameField = query.projectedObjectType!!.field("name")
         // The field has no declared type, so it's inferred from upperCase's return type
         nameField.type.qualifiedName.shouldBe("lang.taxi.String")

         val functionAccessor = nameField.accessor.shouldBeInstanceOf<FunctionAccessor>()
         functionAccessor.function.qualifiedName.shouldBe("taxi.stdlib.upperCase")

         // The argument resolved against the `customer` projection scope,
         // rather than being looked up as a type called `customer.firstName`
         functionAccessor.inputs.shouldHaveSize(1)
         val argument = functionAccessor.inputs.single().shouldBeInstanceOf<ArgumentSelector>()
         argument.scope.name.shouldBe("customer")
         argument.scope.type.qualifiedName.shouldBe("Customer")
         argument.selectors.map { it.fieldName }.shouldContainExactly("firstName")
         argument.returnType.qualifiedName.shouldBe("FirstName")
      }

      // Regression: previously failed with "customer is not defined"
      it("row 2: untyped field, function call, scoped-type deref") {
         val (_, query) = schema.compiledWithQuery(
            """
            find { Customer[] } as (customer:Customer) -> {
               name: upperCase(customer::FirstName)
            }[]
            """.trimIndent()
         )
         query.shouldNotBeNull()

         val nameField = query.projectedObjectType!!.field("name")
         nameField.type.qualifiedName.shouldBe("lang.taxi.String")

         val functionAccessor = nameField.accessor.shouldBeInstanceOf<FunctionAccessor>()
         functionAccessor.function.qualifiedName.shouldBe("taxi.stdlib.upperCase")

         // `customer::FirstName` resolves to a member reference whose source is the
         // `customer` projection scope
         val argument = functionAccessor.inputs.single().shouldBeInstanceOf<MemberTypeReferenceExpression>()
         argument.targetType.qualifiedName.shouldBe("FirstName")
         argument.argumentSelector.shouldNotBeNull().scope.name.shouldBe("customer")
      }

      // Always compiled - the field declares a type, so it doesn't hit the
      // constrained-type-reference misparse.
      it("row 3: TYPED field, function call, scope-var field deref compiles") {
         val (_, query) = schema.compiledWithQuery(
            """
            find { Customer[] } as (customer:Customer) -> {
               name : FirstName = upperCase(customer.firstName)
            }[]
            """.trimIndent()
         )
         query.shouldNotBeNull()
      }

      // Always compiled - no function call, so FieldCompiler resolves the scope path itself.
      it("row 4: untyped field, plain scope-var deref (no function) compiles") {
         val (_, query) = schema.compiledWithQuery(
            """
            find { Customer[] } as (customer:Customer) -> {
               name : customer.firstName
            }[]
            """.trimIndent()
         )
         query.shouldNotBeNull()
      }

      // Always compiled - the argument resolves by type, so it never needed the scope.
      it("row 5: untyped field, function call, by-type argument resolution compiles") {
         val (_, query) = schema.compiledWithQuery(
            """
            find { Customer[] } as (customer:Customer) -> {
               name : upperCase(FirstName)
            }[]
            """.trimIndent()
         )
         query.shouldNotBeNull()
      }
   }

   // ------------------------------------------------------------------
   // Variants that pin down which parse path is taken, so that a future change to
   // the grammar or to the recovery path doesn't silently regress only one of them.
   // ------------------------------------------------------------------
   describe("ORB-1209 - parse-path variants") {

      // Always compiled: wrapping in parens makes `fieldTypeDeclaration` impossible
      // (a typeExpression cannot start with '('), so the field falls to the
      // `expressionGroup` alternative of fieldDeclaration, which FieldCompiler
      // already compiled with a scope-carrying ExpressionCompiler.
      it("variant A: parenthesised function call with scope-var arg compiles") {
         val (_, query) = schema.compiledWithQuery(
            """
            find { Customer[] } as (customer:Customer) -> {
               name : (upperCase(customer.firstName))
            }[]
            """.trimIndent()
         )
         query.shouldNotBeNull()
      }

      // Always compiled: two arguments cannot be a parameterConstraint
      // (parameterConstraint holds a single expressionGroup + optional named
      // collection options), so this parses as a real functionCall.
      it("variant B: two-arg function call with scope-var arg compiles") {
         val (_, query) = schema.compiledWithQuery(
            """
            find { Customer[] } as (customer:Customer) -> {
               name : concat(customer.firstName, 'x')
            }[]
            """.trimIndent()
         )
         query.shouldNotBeNull()
      }

      // Regression: previously failed with "customer.firstName is not defined".
      // Still a single-arg constraint misparse, so the whole nested expression -
      // including the inner, genuine function call - is compiled by the recovery path.
      it("variant C: nested function call with scope-var arg compiles") {
         val (_, query) = schema.compiledWithQuery(
            """
            find { Customer[] } as (customer:Customer) -> {
               name : upperCase(trim(customer.firstName))
            }[]
            """.trimIndent()
         )
         query.shouldNotBeNull()

         val nameField = query.projectedObjectType!!.field("name")
         nameField.type.qualifiedName.shouldBe("lang.taxi.String")

         val outerFunction = nameField.accessor.shouldBeInstanceOf<FunctionAccessor>()
         outerFunction.function.qualifiedName.shouldBe("taxi.stdlib.upperCase")

         // The scope has to survive down into the nested function call's argument
         val innerFunction = outerFunction.inputs.single().shouldBeInstanceOf<FunctionExpression>()
         innerFunction.function.function.qualifiedName.shouldBe("taxi.stdlib.trim")
         val argument = innerFunction.inputs.single().shouldBeInstanceOf<ArgumentSelector>()
         argument.scope.name.shouldBe("customer")
         argument.selectors.map { it.fieldName }.shouldContainExactly("firstName")
      }
   }
})
