package lang.taxi

import io.kotest.assertions.fail
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import lang.taxi.accessors.LiteralAccessor
import lang.taxi.accessors.NullValue
import lang.taxi.expressions.ExtensionFunctionExpression
import lang.taxi.expressions.LiteralExpression
import lang.taxi.expressions.ProjectingExpression
import lang.taxi.expressions.TypeExpression
import lang.taxi.messages.Severity
import lang.taxi.policies.PolicyOperationScope
import lang.taxi.policies.PolicyRuleKind
import lang.taxi.policies.PolicyTarget
import lang.taxi.services.Operation
import lang.taxi.services.QueryOperation
import lang.taxi.services.Stream
import lang.taxi.services.Table
import lang.taxi.services.OperationScope
import lang.taxi.types.ObjectType
import lang.taxi.types.WhenExpression
import kotlin.test.fail

class PolicySpec : DescribeSpec({
   describe("access policies") {
      it("can define docs on a policy") {
         val policy = """
         model Film {}

         [[ Hello, world! ]]
         policy AllAccessFilms against Film {
            read external { Film }
         }
         """.compiled()
            .policy("AllAccessFilms")
            .typeDoc.shouldBe("Hello, world!")
      }
      it("is possible to declare a simple pass-through policy") {
         val policy = """
         model Film {}

         policy AllAccessFilms against Film {
            read external { Film }
         }
         """.compiled()
            .policy("AllAccessFilms")
         policy.target.shouldBeInstanceOf<PolicyTarget.TypeTarget>()
            .type.qualifiedName.shouldBe("Film")
         val rule = policy.rules.single()
         rule.policyScope.shouldBe(PolicyOperationScope.EXTERNAL)
         rule.operationScope.shouldBe(OperationScope.READ_ONLY)
         rule.expression.shouldBeInstanceOf<TypeExpression>()
            .type.qualifiedName.shouldBe("Film")
      }
      it("is possible to declare policy using input args") {
         val policy = """
         model Account {
            user : UserId inherits String
         }
         model UserAccessToken {
            id : UserId
         }

         policy AccountsPolicy against Account (user:UserAccessToken) -> {
            read external {
               when {
                  // Only return the account if the account
                  // belongs to the user
                  user.id == this.user -> Account
                  else -> null
               }
             }
         }
         """.compiled()
            .policy("AccountsPolicy")
         policy.shouldNotBeNull()
         policy.inputs.shouldHaveSize(2)
         val userInput = policy.inputs.first { it.name == "user" }
            .shouldNotBeNull()
         userInput.type.qualifiedName.shouldBe("UserAccessToken")

         // should still have a "this" input
         val thisInput = policy.inputs.first { it.name == "this" }
            .shouldNotBeNull()
         thisInput.type.qualifiedName.shouldBe("Account")
      }
      it("is possible to hide a specific field") {
         val policy = """
          model Film {
            title : Title inherits String
            yearReleased : YearReleased inherits Int
         }
         policy FilmsPolicy against Film {
            read { Film as {
               yearReleased: YearReleased = null
               ...
             }
          }
         }
         """.compiled()
            .policy("FilmsPolicy")
         policy.inputs.shouldHaveSize(1)
         policy.shouldNotBeNull()
         val projection = policy.rules.single()
            .expression
            .shouldBeInstanceOf<ProjectingExpression>()
         val responseType = projection.projection.projectedType
            .asA<ObjectType>()
         responseType.field("yearReleased")
            .accessor.shouldBeInstanceOf<LiteralExpression>()
            .value.shouldBe(NullValue)

      }

      it("uses expressions in policies") {
         val policy = """
         declare extension function <T> containsAnyOf(source:T[], values:T[]): Boolean

         model Account {
            user : UserId inherits String
         }
         type SecurityGroup inherits String
         model UserAccessToken {
            id : UserId
            groups : SecurityGroup[]
         }

         policy AccountsPolicy against Account (user:UserAccessToken) -> {
            read external {
               when {
                  // Only return the account if the user is in the admin group
                  user.groups.containsAnyOf(["ADMIN","COMPLIANCE"]) -> Account
                  else -> null
               }
             }
         }
         """.compiled()
            .policy("AccountsPolicy")
         policy.shouldNotBeNull()

         policy.rules.single()
            .expression.shouldBeInstanceOf<WhenExpression>()
            .cases[0]
            .matchExpression
            .shouldBeInstanceOf<ExtensionFunctionExpression>()
      }

      it("infers the correct return type from when statements inside policies") {
         val policy = """
            model Film {
               title : Title inherits String
            }
            policy TestPolicy against Title {
               read {
                  when {
                     1 == 2 -> "foo"
                     else -> null
                  }
               }
            }
         """.compiled()
         .policy("TestPolicy")
         policy.rules.single().expression.shouldBeInstanceOf<WhenExpression>()
            .returnType.qualifiedName.shouldBe("Title")
      }
      it("can use parameter expressions referencing other parameter expressions") {
           """
            declare extension function uppercase(input:String):String
            model Film {
               title : Title inherits String
            }
            policy TestPolicy against Title (title:Title, uppercaseTitle:String = title.uppercase()) -> {
               read {
                  when {
                     1 == 2 -> "foo"
                     else -> null
                  }
               }
            }
           """.compiled()
      }
   }

   describe("rule kinds on type policies") {
      it("compiles read rules, and rules with no keyword, as transforms") {
         val policy = """
         model Film {}
         policy FilmsPolicy against Film {
            read { Film }
            { Film }
         }
         """.compiled()
            .policy("FilmsPolicy")
         policy.rules.shouldHaveSize(2)
         policy.rules.forEach { rule ->
            rule.kind.shouldBe(PolicyRuleKind.TRANSFORM)
            rule.operationScope.shouldBe(OperationScope.READ_ONLY)
         }
      }

      it("compiles write rules as guards, with this referring to the instance being written") {
         val policy = """
         type DeskId inherits String
         model Trade {
            desk : DeskId
         }
         model UserInfo {
            desk : DeskId
         }
         policy TradePolicy against Trade (user: UserInfo) -> {
            read { Trade }
            write { user.desk == this.desk }
         }
         """.compiled()
            .policy("TradePolicy")
         val writeRule = policy.rules.single { it.operationScope == OperationScope.MUTATION }
         writeRule.kind.shouldBe(PolicyRuleKind.GUARD)
         writeRule.expression.returnType.qualifiedName.shouldBe("lang.taxi.Boolean")
         policy.rules.single { it.operationScope == OperationScope.READ_ONLY }
            .kind.shouldBe(PolicyRuleKind.TRANSFORM)
      }

      it("permits a write rule that throws an error") {
         """
         model Trade {}
         policy TradePolicy against Trade {
            write { throw("Trades are read only") }
         }
         """.compiled()
            .policy("TradePolicy")
            .rules.single().kind.shouldBe(PolicyRuleKind.GUARD)
      }

      it("exposes the target type through the deprecated targetType accessor") {
         val policy = """
         model Film {}
         policy FilmsPolicy against Film {
            read { Film }
         }
         """.compiled()
            .policy("FilmsPolicy")
         @Suppress("DEPRECATION")
         policy.targetType.shouldNotBeNull().qualifiedName.shouldBe("Film")
      }

      it("is an error if a write rule does not return a Boolean") {
         """
         model Film {}
         policy FilmsPolicy against Film {
            write { Film }
         }
         """.validated()
            .shouldContainMessage("Write rules decide whether a write is permitted, so they must return Boolean (true to permit, false to deny). This rule returns Film")
      }

      it("warns when internal or external is used on a write rule") {
         """
         model Film {}
         policy FilmsPolicy against Film {
            write external { true }
         }
         """.validated()
            .shouldContainMessageStartingWith("The 'external' keyword on policy rules is deprecated")
      }

      it("is an error to use a single expression as the body of a type policy") {
         """
         model Film {}
         policy FilmsPolicy against Film {
            Film
         }
         """.validated()
            .shouldContainMessage("Film is a type, so its rules must be declared in read { } or write { } blocks. A single expression without a block is only allowed on a policy against a service member (eg: MyService::myOperation) or an intent")
      }
   }

   describe("policies against services") {
      val schema = """
         type UserGroup inherits String
         model UserInfo {
            groups : UserGroup[]
         }
         model Customer {
            id : CustomerId inherits String
         }
         service CustomerService {
            operation findCustomer(CustomerId):Customer
            write operation saveCustomer(Customer):Customer
         }
      """.trimIndent()

      it("compiles a policy against a service, with every rule as a guard") {
         val policy = """
         $schema
         policy CustomerServiceAccess against CustomerService (user: UserInfo) -> {
            read { true }
            write { user.groups.contains('ADMIN') }
            { user.groups.contains('STAFF') }
         }
         """.compiled()
            .policy("CustomerServiceAccess")
         policy.target.shouldBeInstanceOf<PolicyTarget.ServiceTarget>()
            .service.qualifiedName.shouldBe("CustomerService")
         @Suppress("DEPRECATION")
         policy.targetType.shouldBeNull()
         policy.rules.shouldHaveSize(3)
         policy.rules.forEach { it.kind.shouldBe(PolicyRuleKind.GUARD) }
         policy.rules.map { it.operationScope }.shouldBe(listOf(OperationScope.READ_ONLY, OperationScope.MUTATION, null))
      }

      it("only has the declared inputs in scope, with no this") {
         val policy = """
         $schema
         policy CustomerServiceAccess against CustomerService (user: UserInfo) -> {
            read { user.groups.contains('ADMIN') }
         }
         """.compiled()
            .policy("CustomerServiceAccess")
         policy.inputs.map { it.name }.shouldBe(listOf("user"))
      }

      it("has no inputs when none are declared") {
         """
         $schema
         policy CustomerServiceAccess against CustomerService {
            write { false }
         }
         """.compiled()
            .policy("CustomerServiceAccess")
            .inputs.shouldBeEmpty()
      }

      it("is an error to reference this in a service policy") {
         """
         $schema
         policy CustomerServiceAccess against CustomerService {
            read { this.id == 'foo' }
         }
         """.validated()
            .shouldNotBeEmpty()
      }

      it("compiles a policy declared before the service it targets") {
         """
         policy CustomerServiceAccess against CustomerService {
            write { false }
         }
         $schema
         """.compiled()
            .policy("CustomerServiceAccess")
            .target.shouldBeInstanceOf<PolicyTarget.ServiceTarget>()
      }

      it("resolves a service in another namespace") {
         val policy = listOf(
            """
            namespace com.customers
            $schema
            """.trimIndent(),
            """
            import com.customers.CustomerService
            namespace com.policies

            policy CustomerServiceAccess against CustomerService {
               write { false }
            }
            """.trimIndent()
         ).compiled()
            .policy("com.policies.CustomerServiceAccess")
         policy.target.shouldBeInstanceOf<PolicyTarget.ServiceTarget>()
            .service.qualifiedName.shouldBe("com.customers.CustomerService")
      }

      it("is an error if a rule does not return a Boolean") {
         """
         $schema
         policy CustomerServiceAccess against CustomerService {
            read { 'hello' }
         }
         """.validated()
            .shouldContainMessage("CustomerService is a service, so policy rules must return Boolean (true to permit, false to deny). Type mismatch. Type of lang.taxi.String is not assignable to type lang.taxi.Boolean")
      }

      it("is an error if a rule returns a non-Boolean value from an input") {
         """
         $schema
         policy CustomerServiceAccess against CustomerService (user: UserInfo) -> {
            read { user.groups }
         }
         """.validated()
            .shouldContainMessage("CustomerService is a service, so policy rules must return Boolean (true to permit, false to deny). Type mismatch. Type of lang.taxi.Array<UserGroup> is not assignable to type lang.taxi.Boolean")
      }

      it("permits a when expression that returns Boolean or throws") {
         """
         $schema
         policy CustomerServiceAccess against CustomerService (user: UserInfo) -> {
            write {
               when {
                  user.groups.contains('ADMIN') -> true
                  else -> throw('Only admins can write customers')
               }
            }
         }
         """.compiled()
            .policy("CustomerServiceAccess")
            .rules.single().kind.shouldBe(PolicyRuleKind.GUARD)
      }

      it("warns when internal or external is used") {
         """
         $schema
         policy CustomerServiceAccess against CustomerService {
            read internal { true }
         }
         """.validated()
            .shouldContainMessageStartingWith("The 'internal' keyword on policy rules is deprecated")
      }

      it("is an error to use a single expression as the body") {
         """
         $schema
         policy CustomerServiceAccess against CustomerService {
            true
         }
         """.validated()
            .shouldContainMessage("CustomerService is a service, so its rules must be declared in read { } or write { } blocks. A single expression without a block is only allowed on a policy against a service member (eg: MyService::myOperation) or an intent")
      }

      it("is an error if the target is not a type, intent or service") {
         """
         policy Foo against Unknown {
            read { true }
         }
         """.validated()
            .shouldContainMessage("Unknown is not a type, intent or service")
      }
   }

   describe("policies against service members") {
      val schema = """
         type UserGroup inherits String
         model UserInfo {
            groups : UserGroup[]
         }
         type TransferAmount inherits Decimal
         type AccountId inherits String
         type PaymentQuery inherits String
         model Payment {
            amount : TransferAmount
         }
         service PaymentService {
            operation getBalance(AccountId):TransferAmount
            write operation transfer(AccountId, TransferAmount):Payment
            table payments : Payment[]
            stream paymentEvents : Stream<Payment>
            vyneQl query paymentQuery(body:PaymentQuery):Payment[] with capabilities {
               filter(==,in,like),
               sum,
               count
            }
         }
      """.trimIndent()

      it("compiles a single expression body as a guard that applies to the member") {
         val policy = """
         $schema
         policy TransferLimit against PaymentService::transfer (user: UserInfo, amount: TransferAmount) -> {
            amount <= 10000 || user.groups.contains('SENIOR_TELLER')
         }
         """.compiled()
            .policy("TransferLimit")
         val target = policy.target.shouldBeInstanceOf<PolicyTarget.MemberTarget>()
         target.service.qualifiedName.shouldBe("PaymentService")
         target.member.shouldBeInstanceOf<Operation>().name.shouldBe("transfer")

         val rule = policy.rules.single()
         rule.kind.shouldBe(PolicyRuleKind.GUARD)
         rule.operationScope.shouldBeNull()
         rule.policyScope.shouldBeNull()
         policy.inputs.map { it.name to it.type.qualifiedName }.shouldBe(
            listOf("user" to "UserInfo", "amount" to "TransferAmount")
         )
      }

      it("permits a rule whose keyword matches the operation's scope") {
         val doc = """
         $schema
         policy TransferAccess against PaymentService::transfer {
            write { true }
         }
         policy BalanceAccess against PaymentService::getBalance {
            read { true }
         }
         """.compiled()
         doc.policy("TransferAccess").rules.single().operationScope.shouldBe(OperationScope.MUTATION)
         doc.policy("BalanceAccess").rules.single().operationScope.shouldBe(OperationScope.READ_ONLY)
      }

      it("permits either keyword on a table") {
         val policy = """
         $schema
         policy PaymentsTable against PaymentService::payments {
            read { true }
            write { false }
         }
         """.compiled()
            .policy("PaymentsTable")
         policy.target.shouldBeInstanceOf<PolicyTarget.MemberTarget>()
            .member.shouldBeInstanceOf<Table>()
         policy.rules.map { it.operationScope }.shouldBe(listOf(OperationScope.READ_ONLY, OperationScope.MUTATION))
      }

      it("can target a stream and a query operation") {
         val doc = """
         $schema
         policy EventsPolicy against PaymentService::paymentEvents {
            true
         }
         policy QueryPolicy against PaymentService::paymentQuery {
            false
         }
         """.compiled()
         doc.policy("EventsPolicy").target.shouldBeInstanceOf<PolicyTarget.MemberTarget>()
            .member.shouldBeInstanceOf<Stream>()
         doc.policy("QueryPolicy").target.shouldBeInstanceOf<PolicyTarget.MemberTarget>()
            .member.shouldBeInstanceOf<QueryOperation>()
      }

      it("is an error if a keyword contradicts the operation's scope") {
         """
         $schema
         policy TransferAccess against PaymentService::transfer {
            read { true }
         }
         """.validated()
            .shouldContainMessage("PaymentService::transfer is a service member that writes, so it can't have a read rule")
      }

      it("is an error to use a write rule on a query operation") {
         """
         $schema
         policy QueryPolicy against PaymentService::paymentQuery {
            write { true }
         }
         """.validated()
            .shouldContainMessage("PaymentService::paymentQuery is a service member that reads, so it can't have a write rule")
      }

      it("treats an operation with no scope keyword as a read") {
         """
         $schema
         policy BalanceAccess against PaymentService::getBalance {
            write { true }
         }
         """.validated()
            .shouldContainMessage("PaymentService::getBalance is a service member that reads, so it can't have a write rule")
      }

      it("is an error if a rule does not return a Boolean") {
         """
         $schema
         policy TransferLimit against PaymentService::transfer (amount: TransferAmount) -> {
            amount
         }
         """.validated()
            .shouldContainMessage("PaymentService::transfer is a service member, so policy rules must return Boolean (true to permit, false to deny). Type mismatch. Type of TransferAmount is not assignable to type lang.taxi.Boolean")
      }

      it("warns when internal or external is used") {
         """
         $schema
         policy TransferAccess against PaymentService::transfer {
            write external { true }
         }
         """.validated()
            .shouldContainMessageStartingWith("The 'external' keyword on policy rules is deprecated")
      }

      it("is an error if the service does not exist") {
         """
         policy Foo against UnknownService::transfer {
            true
         }
         """.validated()
            .shouldContainMessage("UnknownService is not a service. Only members of a service can be targeted using Name::member")
      }

      it("is an error to target a member of a type") {
         """
         $schema
         policy Foo against Payment::amount {
            true
         }
         """.validated()
            .shouldContainMessage("Payment is not a service. Only members of a service can be targeted using Name::member")
      }

      it("is an error if the member does not exist") {
         """
         $schema
         policy Foo against PaymentService::refund {
            true
         }
         """.validated()
            .shouldContainMessage("Service PaymentService does not have a member called refund")
      }
   }

   describe("policies against intents") {
      val schema = """
         type UserGroup inherits String
         model UserInfo {
            groups : UserGroup[]
         }
         type TransferAmount inherits Decimal
         type AccountId inherits String
         model Payment {
            amount : TransferAmount
         }
         write intent MoveMoney(AccountId, TransferAmount)
         read intent CheckBalance(AccountId): TransferAmount
         intent LookupAccount(AccountId): TransferAmount
         service PaymentService {
            write operation transfer(AccountId, TransferAmount):Payment satisfies MoveMoney
            read operation getBalance(AccountId):TransferAmount satisfies CheckBalance
         }
      """.trimIndent()

      it("compiles a single expression body as a guard, and holds the intent as the target") {
         val policy = """
         $schema
         policy TransferLimit against MoveMoney (user: UserInfo, amount: TransferAmount) -> {
            amount <= 10000 || user.groups.contains('SENIOR_TELLER')
         }
         """.compiled()
            .policy("TransferLimit")
         policy.target.shouldBeInstanceOf<PolicyTarget.IntentTarget>()
            .intent.qualifiedName.shouldBe("MoveMoney")
         @Suppress("DEPRECATION")
         policy.targetType.shouldBeNull()

         val rule = policy.rules.single()
         rule.kind.shouldBe(PolicyRuleKind.GUARD)
         rule.operationScope.shouldBeNull()
         rule.policyScope.shouldBeNull()
         policy.inputs.map { it.name to it.type.qualifiedName }.shouldBe(
            listOf("user" to "UserInfo", "amount" to "TransferAmount")
         )
      }

      it("permits a rule whose keyword matches the intent's scope") {
         val doc = """
         $schema
         policy MoveMoneyAccess against MoveMoney {
            write { true }
         }
         policy CheckBalanceAccess against CheckBalance {
            read { true }
         }
         """.compiled()
         doc.policy("MoveMoneyAccess").rules.single().operationScope.shouldBe(OperationScope.MUTATION)
         doc.policy("CheckBalanceAccess").rules.single().operationScope.shouldBe(OperationScope.READ_ONLY)
      }

      it("permits either keyword, and rules without a keyword, on an intent declared without read or write") {
         val policy = """
         $schema
         policy LookupAccess against LookupAccount {
            read { true }
            write { false }
            { true }
         }
         """.compiled()
            .policy("LookupAccess")
         policy.rules.map { it.operationScope }.shouldBe(listOf(OperationScope.READ_ONLY, OperationScope.MUTATION, null))
         policy.rules.forEach { it.kind.shouldBe(PolicyRuleKind.GUARD) }
      }

      it("has no inputs when none are declared") {
         """
         $schema
         policy MoveMoneyAccess against MoveMoney {
            false
         }
         """.compiled()
            .policy("MoveMoneyAccess")
            .inputs.shouldBeEmpty()
      }

      it("is an error to reference this in an intent policy") {
         """
         $schema
         policy MoveMoneyAccess against MoveMoney {
            this.amount > 0
         }
         """.validated()
            .shouldNotBeEmpty()
      }

      it("is an error if a keyword contradicts the intent's scope") {
         """
         $schema
         policy MoveMoneyAccess against MoveMoney {
            read { true }
         }
         """.validated()
            .shouldContainMessage("MoveMoney is an intent that writes, so it can't have a read rule")
      }

      it("is an error to use a write rule on a read intent") {
         """
         $schema
         policy CheckBalanceAccess against CheckBalance {
            write { true }
         }
         """.validated()
            .shouldContainMessage("CheckBalance is an intent that reads, so it can't have a write rule")
      }

      it("is an error if a rule does not return a Boolean") {
         """
         $schema
         policy TransferLimit against MoveMoney (amount: TransferAmount) -> {
            amount
         }
         """.validated()
            .shouldContainMessage("MoveMoney is an intent, so policy rules must return Boolean (true to permit, false to deny). Type mismatch. Type of TransferAmount is not assignable to type lang.taxi.Boolean")
      }

      it("is an error to use an intent as an array") {
         """
         $schema
         policy MoveMoneyAccess against MoveMoney[] {
            false
         }
         """.validated()
            .shouldContainMessage("MoveMoney is an intent, so it can't be used with type arguments or as an array")
      }

      it("warns when internal or external is used") {
         """
         $schema
         policy MoveMoneyAccess against MoveMoney {
            write external { true }
         }
         """.validated()
            .shouldContainMessageStartingWith("The 'external' keyword on policy rules is deprecated")
      }

      it("compiles a policy declared before the intent it targets") {
         """
         policy MoveMoneyAccess against MoveMoney {
            false
         }
         $schema
         """.compiled()
            .policy("MoveMoneyAccess")
            .target.shouldBeInstanceOf<PolicyTarget.IntentTarget>()
      }

      it("resolves an intent imported from another namespace") {
         val policy = listOf(
            """
            namespace com.payments
            $schema
            """.trimIndent(),
            """
            import com.payments.MoveMoney
            namespace com.policies

            policy MoveMoneyAccess against MoveMoney {
               false
            }
            """.trimIndent()
         ).compiled()
            .policy("com.policies.MoveMoneyAccess")
         policy.target.shouldBeInstanceOf<PolicyTarget.IntentTarget>()
            .intent.qualifiedName.shouldBe("com.payments.MoveMoney")
      }

      it("never finds both an intent and a type or service, as they can't share a name") {
         listOf(
            "type MoveMoney inherits String",
            "service MoveMoney { operation foo(AccountId):AccountId }"
         ).forEach { other ->
            """
            type AccountId inherits String
            $other
            write intent MoveMoney(AccountId)
            """.validated()
               .shouldContainMessageStartingWith("Symbol MoveMoney is already declared")
         }
      }

      it("is an error if the target is not a type, intent or service") {
         """
         $schema
         policy Foo against MoveCash {
            false
         }
         """.validated()
            .shouldContainMessage("MoveCash is not a type, intent or service")
      }
   }

   describe("policies against concepts") {
      val schema = """
         type PersonName inherits String
         concept Person { PersonName }
         model Employee satisfies Person {
            name : PersonName
         }
      """.trimIndent()

      it("is an error to declare a policy against a concept") {
         """
         $schema
         policy PersonPolicy against Person {
            read { Person }
         }
         """.validated()
            .shouldContainMessage("Policies can't be declared against Person yet, as Person is a concept. Declare the policy against a model that satisfies Person, or against the semantic types of its members")
      }

      it("is an error to declare a policy against an array of a concept") {
         """
         $schema
         policy PeoplePolicy against Person[] {
            write { false }
         }
         """.validated()
            .shouldContainMessage("Policies can't be declared against Person[] yet, as Person is a concept. Declare the policy against a model that satisfies Person, or against the semantic types of its members")
      }

      it("permits a policy against a model that satisfies a concept") {
         """
         $schema
         policy EmployeePolicy against Employee {
            write { false }
         }
         """.compiled()
            .policy("EmployeePolicy")
            .target.shouldBeInstanceOf<PolicyTarget.TypeTarget>()
            .type.qualifiedName.shouldBe("Employee")
      }
   }

   describe("policies against primitive types") {
      it("is an error to declare a policy against a primitive type") {
         """
         policy NamesPolicy against String {
            write { false }
         }
         """.validated()
            .shouldContainMessage("Policies can't be declared against String, as String is a primitive type. Declare a semantic type (eg: type CustomerName inherits String), use it in your models, and declare the policy against that type instead")
      }

      it("is an error to declare a policy against an array of a primitive type") {
         """
         policy NamesPolicy against Int[] {
            read { null }
         }
         """.validated()
            .shouldContainMessage("Policies can't be declared against Int[], as Int is a primitive type. Declare a semantic type (eg: type CustomerName inherits Int), use it in your models, and declare the policy against that type instead")
      }

      it("permits a policy against a semantic type that inherits a primitive") {
         """
         type Title inherits String
         policy TitlePolicy against Title {
            write { false }
         }
         """.compiled()
            .policy("TitlePolicy")
            .target.shouldBeInstanceOf<PolicyTarget.TypeTarget>()
            .type.qualifiedName.shouldBe("Title")
      }

      it("permits a policy against an array of a model") {
         """
         model Film {}
         policy FilmsPolicy against Film[] {
            write { false }
         }
         """.compiled()
            .policy("FilmsPolicy")
            .target.shouldBeInstanceOf<PolicyTarget.TypeTarget>()
            .type.qualifiedName.shouldBe("lang.taxi.Array")
      }
   }

   describe("whether a policy applies to reads and writes") {
      val schema = """
         model Film {}
         service FilmsService {
            operation getFilms():Film[]
            write operation saveFilm(Film):Film
         }
      """.trimIndent()

      fun appliesTo(policy: String): Pair<Boolean, Boolean> {
         val compiled = "$schema\n$policy".compiled().policies.single()
         return compiled.appliesToReads to compiled.appliesToWrites
      }

      it("on a type policy, a rule with no keyword applies to reads only") {
         appliesTo("policy P against Film { { Film } }").shouldBe(true to false)
         appliesTo("policy P against Film { read { Film } }").shouldBe(true to false)
      }

      it("on a type policy, a write rule applies to writes only") {
         appliesTo("policy P against Film { write { false } }").shouldBe(false to true)
         appliesTo("policy P against Film { read { Film } write { false } }").shouldBe(true to true)
      }

      it("on a service policy, a rule with no keyword applies to reads and writes") {
         appliesTo("policy P against FilmsService { { false } }").shouldBe(true to true)
         appliesTo("policy P against FilmsService { read { false } }").shouldBe(true to false)
         appliesTo("policy P against FilmsService { write { false } }").shouldBe(false to true)
      }

      it("on a member policy, a single expression applies to reads and writes") {
         appliesTo("policy P against FilmsService::saveFilm { false }").shouldBe(true to true)
         appliesTo("policy P against FilmsService::saveFilm { write { false } }").shouldBe(false to true)
      }
   }

   describe("deprecated internal and external keywords") {
      fun compileWithMessages(src: String): Pair<List<CompilationError>, TaxiDocument> =
         Compiler(src, config = TestCompilerOptions.config).compileWithMessages()

      fun List<CompilationError>.keywordWarnings(keyword: String) =
         this.warnings().filter { it.detailMessage.startsWith("The '$keyword' keyword on policy rules is deprecated") }

      fun List<CompilationError>.neverAppliedWarnings() =
         this.warnings().filter { it.detailMessage.startsWith("This rule is never applied") }

      fun TaxiDocument.ruleValues(policyName: String): List<Pair<OperationScope?, Any?>> =
         this.policy(policyName).rules.map { rule ->
            rule.operationScope to rule.expression.shouldBeInstanceOf<LiteralExpression>().value
         }

      it("warns when the external keyword is used, and still compiles") {
         val (messages, doc) = compileWithMessages(
            """
            type Title inherits String
            policy TestPolicy against Title {
               read external { "a" }
            }
            """
         )
         messages.errors().shouldBeEmpty()
         val warning = messages.keywordWarnings("external").single()
         warning.severity.shouldBe(Severity.WARNING)
         warning.line.shouldBe(4)
         doc.policy("TestPolicy").rules.shouldHaveSize(1)
      }

      it("warns when the internal keyword is used, and still compiles") {
         val (messages, doc) = compileWithMessages(
            """
            type Title inherits String
            policy TestPolicy against Title {
               write internal { true }
            }
            """
         )
         messages.errors().shouldBeEmpty()
         messages.keywordWarnings("internal").shouldHaveSize(1)
         doc.policy("TestPolicy").rules.shouldHaveSize(1)
      }

      it("does not throw from compile() when only keyword warnings are present") {
         val doc = """
            type Title inherits String
            policy TestPolicy against Title {
               read internal { "a" }
               read external { "b" }
            }
            """.compiled()
         doc.policy("TestPolicy").rules.shouldHaveSize(1)
      }

      it("keeps only the external rule when it is declared after an internal rule in the same scope") {
         val (messages, doc) = compileWithMessages(
            """
            type Title inherits String
            policy TestPolicy against Title {
               read internal { "internal" }
               read external { "external" }
               write { true }
            }
            """
         )
         messages.errors().shouldBeEmpty()
         doc.ruleValues("TestPolicy").shouldBe(
            listOf(
               OperationScope.READ_ONLY to "external",
               OperationScope.MUTATION to true
            )
         )
         val dropped = messages.neverAppliedWarnings().single()
         dropped.line.shouldBe(4)
      }

      it("keeps only the external rule when it is declared before an internal rule in the same scope") {
         val (messages, doc) = compileWithMessages(
            """
            type Title inherits String
            policy TestPolicy against Title {
               read external { "external" }
               read internal { "internal" }
               read { "noKeyword" }
            }
            """
         )
         messages.errors().shouldBeEmpty()
         doc.ruleValues("TestPolicy").shouldBe(listOf(OperationScope.READ_ONLY to "external"))
         messages.neverAppliedWarnings().map { it.line }.shouldBe(listOf(5, 6))
      }

      it("keeps only the first external rule when a scope has several") {
         val (messages, doc) = compileWithMessages(
            """
            type Title inherits String
            policy TestPolicy against Title {
               read external { "first" }
               read external { "second" }
            }
            """
         )
         doc.ruleValues("TestPolicy").shouldBe(listOf(OperationScope.READ_ONLY to "first"))
         messages.neverAppliedWarnings().map { it.line }.shouldBe(listOf(5))
      }

      it("keeps every write rule, as all write rules are checked") {
         val (messages, doc) = compileWithMessages(
            """
            type Title inherits String
            policy TestPolicy against Title {
               read internal { "readInternal" }
               write internal { true }
               write external { false }
               read { "readNoKeyword" }
            }
            """
         )
         doc.ruleValues("TestPolicy").shouldBe(
            listOf(
               OperationScope.READ_ONLY to "readInternal",
               OperationScope.MUTATION to true,
               OperationScope.MUTATION to false,
               OperationScope.READ_ONLY to "readNoKeyword"
            )
         )
         messages.neverAppliedWarnings().shouldBeEmpty()
         doc.policy("TestPolicy").rules.filter { it.operationScope == OperationScope.MUTATION }
            .forEach { it.policyScope.shouldBeNull() }
      }

      it("keeps write rules when a read rule is marked external") {
         val (messages, doc) = compileWithMessages(
            """
            type Title inherits String
            policy TestPolicy against Title {
               read { "hidden" }
               read external { "external" }
               write { true }
            }
            """
         )
         doc.ruleValues("TestPolicy").shouldBe(
            listOf(OperationScope.READ_ONLY to "external", OperationScope.MUTATION to true)
         )
         messages.neverAppliedWarnings().map { it.line }.shouldBe(listOf(4))
      }

      it("leaves rules unchanged when only internal is used") {
         val (messages, doc) = compileWithMessages(
            """
            type Title inherits String
            policy TestPolicy against Title {
               read internal { "first" }
               read internal { "second" }
            }
            """
         )
         doc.ruleValues("TestPolicy").shouldBe(
            listOf(OperationScope.READ_ONLY to "first", OperationScope.READ_ONLY to "second")
         )
         messages.neverAppliedWarnings().shouldBeEmpty()
         messages.keywordWarnings("internal").shouldHaveSize(2)
      }

      it("leaves a single external rule unchanged") {
         val (messages, doc) = compileWithMessages(
            """
            type Title inherits String
            policy TestPolicy against Title {
               read external { "first" }
               write { true }
            }
            """
         )
         doc.ruleValues("TestPolicy").shouldBe(
            listOf(OperationScope.READ_ONLY to "first", OperationScope.MUTATION to true)
         )
         messages.neverAppliedWarnings().shouldBeEmpty()
      }

      it("leaves rules unchanged and produces no warnings when no keywords are used") {
         val (messages, doc) = compileWithMessages(
            """
            type Title inherits String
            policy TestPolicy against Title {
               read { "first" }
               read { "second" }
               write { true }
            }
            """
         )
         messages.warnings().shouldBeEmpty()
         doc.ruleValues("TestPolicy").shouldBe(
            listOf(
               OperationScope.READ_ONLY to "first",
               OperationScope.READ_ONLY to "second",
               OperationScope.MUTATION to true
            )
         )
      }
   }
})
