package lang.taxi

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.antlr.v4.runtime.CharStreams
import org.antlr.v4.runtime.ParserRuleContext
import org.antlr.v4.runtime.tree.Trees

/**
 * Grammar tests for concept, intent and relationship declarations, and the
 * `satisfies` clauses that refer to them.
 *
 * Most tests here check the parse tree rather than the compiled schema.
 * Compiling the declarations themselves is tested in ConceptSpec, IntentSpec and RelationshipSpec,
 * and `satisfies` on models in ConceptSatisfactionSpec.  `satisfies` on operations isn't compiled yet.
 * Test names start with their number in the test matrix of the ontology primitives spec.
 */
class OntologyGrammarSpec : DescribeSpec({

   describe("1. concept, intent and relationship parse at top level") {
      val declarations = """
         concept Person { FirstName, LastName }
         write intent Hire(Person): EmployeeId
         relationship worksFor: Person -> LegalEntity?
      """.trimIndent()

      it("1. parses outside a namespace") {
         val parsed = parse(declarations)
         parsed.rules<TaxiParser.ConceptDeclarationContext>(TaxiParser.RULE_conceptDeclaration).single()
            .identifier().text.shouldBe("Person")
         parsed.rules<TaxiParser.IntentDeclarationContext>(TaxiParser.RULE_intentDeclaration).single()
            .operationSignature().identifier().text.shouldBe("Hire")
         parsed.rules<TaxiParser.RelationshipDeclarationContext>(TaxiParser.RULE_relationshipDeclaration).single()
            .identifier().text.shouldBe("worksFor")
      }

      it("1. parses after a namespace declaration") {
         val parsed = parse("namespace com.acme.hr\n\n$declarations")
         parsed.rules<ParserRuleContext>(TaxiParser.RULE_conceptDeclaration).shouldHaveSize(1)
         parsed.rules<ParserRuleContext>(TaxiParser.RULE_intentDeclaration).shouldHaveSize(1)
         parsed.rules<ParserRuleContext>(TaxiParser.RULE_relationshipDeclaration).shouldHaveSize(1)
      }

      it("1. parses inside namespace blocks") {
         val parsed = parse(
            """
            namespace com.acme.hr {
               $declarations
            }
            namespace com.acme.finance {
               concept Security { Isin }
            }
            """.trimIndent()
         )
         parsed.rules<ParserRuleContext>(TaxiParser.RULE_conceptDeclaration).shouldHaveSize(2)
         parsed.rules<ParserRuleContext>(TaxiParser.RULE_intentDeclaration).shouldHaveSize(1)
         parsed.rules<ParserRuleContext>(TaxiParser.RULE_relationshipDeclaration).shouldHaveSize(1)
      }

      it("1. parses with docs and annotations on the declarations") {
         val parsed = parse(
            """
            [[ A natural person. ]]
            @Deprecated
            concept Person { FirstName }

            [[ Hire someone. ]]
            @Audited
            intent Hire(Person)

            [[ Who a person works for. ]]
            @Deprecated
            relationship worksFor: Person -> LegalEntity?
            """.trimIndent()
         )
         parsed.rules<TaxiParser.ConceptDeclarationContext>(TaxiParser.RULE_conceptDeclaration).single()
            .typeDoc().shouldNotBeNull()
         parsed.rules<TaxiParser.IntentDeclarationContext>(TaxiParser.RULE_intentDeclaration).single()
            .annotation().shouldHaveSize(1)
         parsed.rules<TaxiParser.RelationshipDeclarationContext>(TaxiParser.RULE_relationshipDeclaration).single()
            .typeDoc().shouldNotBeNull()
      }

      it("1. parses concept inheritance") {
         val concept = parse(
            """
            concept Employee inherits Person, Contactable {
               EmployeeId
            }
            """.trimIndent()
         ).rules<TaxiParser.ConceptDeclarationContext>(TaxiParser.RULE_conceptDeclaration).single()
         concept.listOfInheritedTypes().typeReference().map { it.text }.shouldBe(listOf("Person", "Contactable"))
      }
   }

   describe("2. concept bodies") {
      it("2. accepts T, T? and T[] members, with and without commas") {
         val members = parse(
            """
            concept Person {
               FirstName,
               LastName
               DateOfBirth,
               EmailAddress?,
               PhoneNumber[],
            }
            """.trimIndent()
         ).rules<TaxiParser.ConceptMemberContext>(TaxiParser.RULE_conceptMember)
         members.map { it.nullableTypeReference().text }
            .shouldBe(listOf("FirstName", "LastName", "DateOfBirth", "EmailAddress?", "PhoneNumber[]"))
         members.forEach { it.identifier().shouldBeNull() }
      }

      it("2. accepts an empty body and members on one line") {
         val parsed = parse(
            """
            concept Marker {}
            concept Security { Isin, SecurityName, }
            """.trimIndent()
         )
         parsed.rules<ParserRuleContext>(TaxiParser.RULE_conceptDeclaration).shouldHaveSize(2)
         parsed.rules<ParserRuleContext>(TaxiParser.RULE_conceptMember).shouldHaveSize(2)
      }

      it("2. accepts docs and annotations on members") {
         val members = parse(
            """
            concept Person {
               [[ The given name ]]
               FirstName,
               @Deprecated
               LastName
               [[ Optional ]]
               @Sensitive(level = "high")
               EmailAddress?
            }
            """.trimIndent()
         ).rules<TaxiParser.ConceptMemberContext>(TaxiParser.RULE_conceptMember)
         members.shouldHaveSize(3)
         members[0].typeDoc().shouldNotBeNull()
         members[1].annotation().shouldHaveSize(1)
         members[2].typeDoc().shouldNotBeNull()
         members[2].annotation().shouldHaveSize(1)
      }

      it("2. accepts a relationship restriction next to ordinary members") {
         val members = parse(
            """
            concept Bond inherits Security {
               Isin, CouponRate,
               hasIssuer -> BondIssuer
               [[ docs on a restriction ]]
               @Deprecated
               hasGuarantor -> Guarantor[],
               MaturityDate
            }
            """.trimIndent()
         ).rules<TaxiParser.ConceptMemberContext>(TaxiParser.RULE_conceptMember)
         members.map { it.identifier()?.text }
            .shouldBe(listOf(null, null, "hasIssuer", "hasGuarantor", null))
         members.map { it.nullableTypeReference().text }
            .shouldBe(listOf("Isin", "CouponRate", "BondIssuer", "Guarantor[]", "MaturityDate"))
         members[3].typeDoc().shouldNotBeNull()
         members[3].annotation().shouldHaveSize(1)
      }

      it("2. a restriction in a concept does not interfere with lambdas elsewhere") {
         val parsed = parse(
            """
            concept Bond { Isin, hasIssuer -> BondIssuer }
            declare function <T,A> sumOf(T[], (T) -> A):A
            model Output {
               total : Int by sumOf(this.transactions, (Transaction) -> Cost)
            }
            """.trimIndent()
         )
         parsed.rules<ParserRuleContext>(TaxiParser.RULE_conceptMember).shouldHaveSize(2)
         parsed.rules<ParserRuleContext>(TaxiParser.RULE_lambdaSignature).shouldHaveSize(1)
      }
   }

   describe("3. satisfies clauses") {
      it("3. parses satisfies on a model after inherits") {
         val type = parse(
            """
            model Human inherits Mammal satisfies Person, worksFor {
               name : FirstName
            }
            model Robot satisfies Person
            """.trimIndent()
         ).rules<TaxiParser.TypeDeclarationContext>(TaxiParser.RULE_typeDeclaration)
         type[0].listOfInheritedTypes().text.shouldBe("Mammal")
         type[0].satisfiesClause().listOfInheritedTypes().typeReference().map { it.text }
            .shouldBe(listOf("Person", "worksFor"))
         type[0].typeBody().shouldNotBeNull()
         type[1].satisfiesClause().listOfInheritedTypes().text.shouldBe("Person")
      }

      it("3. parses satisfies on a field, before = and by") {
         val fields = parse(
            """
            model Contact satisfies Person, worksFor {
               primary : EmailAddress satisfies Person::EmailAddress
               secondary : EmailAddress?
               employer : Employer? satisfies worksFor
               both : Thing satisfies Person::Thing, Contactable::Thing
               computed : FullName satisfies Person::FullName = concat(this.first, this.last)
               legacy : FullName satisfies Person::FullName by concat(this.first, this.last)
               satisfies : Boolean
            }
            """.trimIndent()
         ).rules<TaxiParser.FieldDeclarationContext>(TaxiParser.RULE_fieldDeclaration)
         fun binding(name: String) = fields.single { it.identifier().text == name }
            .fieldTypeDeclaration()?.memberBinding()?.serviceOrMemberReferenceList()?.text
         binding("primary").shouldBe("Person::EmailAddress")
         binding("secondary").shouldBeNull()
         binding("employer").shouldBe("worksFor")
         binding("both").shouldBe("Person::Thing,Contactable::Thing")
         binding("computed").shouldBe("Person::FullName")
         binding("legacy").shouldBe("Person::FullName")
         binding("satisfies").shouldBeNull()
         fields.single { it.identifier().text == "computed" }.fieldTypeDeclaration().accessor().shouldNotBeNull()
         fields.single { it.identifier().text == "legacy" }.fieldTypeDeclaration().accessor().shouldNotBeNull()
      }

      it("3. parses satisfies on an operation after the return type and its contract") {
         val operations = parse(
            """
            service PurchasingApi {
               write operation doPurchase(CustomerPurchaseOrder, Quantity): PurchaseResponse satisfies Purchase
               write operation withContract(request: ProductRequest): PurchaseResponse( ProductSku == request::ProductSku ) satisfies Purchase, Order
               operation noReturn(ProductSku) satisfies Cancel
               operation plain(ProductSku): Price
            }
            """.trimIndent()
         ).rules<TaxiParser.ServiceOperationDeclarationContext>(TaxiParser.RULE_serviceOperationDeclaration)
         operations.map { it.satisfiesClause()?.listOfInheritedTypes()?.text }
            .shouldBe(listOf("Purchase", "Purchase,Order", "Cancel", null))
         operations[1].operationSignature().operationReturnType().expressionGroup().shouldNotBeNull()
      }

      it("3. parses relationship declarations with ?, [], a bare target and an empty body") {
         val relationships = parse(
            """
            relationship worksFor: Person -> LegalEntity?
            relationship employs: LegalEntity -> Person[]
            relationship hasIssuer: Security -> Issuer
            relationship banksWith: Person -> Bank[] {}
            relationship ownedBy: com.acme.Asset -> com.acme.Owner {
            }
            """.trimIndent()
         ).rules<TaxiParser.RelationshipDeclarationContext>(TaxiParser.RULE_relationshipDeclaration)
         relationships.map { it.typeReference().text }
            .shouldBe(listOf("Person", "LegalEntity", "Security", "Person", "com.acme.Asset"))
         relationships.map { it.nullableTypeReference().text }
            .shouldBe(listOf("LegalEntity?", "Person[]", "Issuer", "Bank[]", "com.acme.Owner"))
         relationships.map { it.relationshipBody() != null }
            .shouldBe(listOf(false, false, false, true, true))
      }

      it("3. parses an intent with a named parameter and a return contract") {
         val intent = parse(
            """
            write intent Purchase(request: ProductRequest): PurchaseConfirmation( ProductSku == request::ProductSku )
            """.trimIndent()
         ).rules<TaxiParser.IntentDeclarationContext>(TaxiParser.RULE_intentDeclaration).single()
         intent.operationScope().text.shouldBe("write")
         intent.operationSignature().identifier().text.shouldBe("Purchase")
         intent.operationSignature().operationParameterList().operationParameter().single()
            .parameterName().identifier().text.shouldBe("request")
         intent.operationSignature().operationReturnType().typeReference().text.shouldBe("PurchaseConfirmation")
         intent.operationSignature().operationReturnType().expressionGroup().shouldNotBeNull()
      }

      it("3. parses intents with no scope, no parameters and no return type") {
         val intents = parse(
            """
            read intent Lookup(ProductSku, CustomerId): Price
            intent Ping()
            """.trimIndent()
         ).rules<TaxiParser.IntentDeclarationContext>(TaxiParser.RULE_intentDeclaration)
         intents.map { it.operationScope()?.text }.shouldBe(listOf("read", null))
         intents[1].operationSignature().operationReturnType().shouldBeNull()
      }
   }

   describe("4. call statements") {
      it("4. parses call with a bare name") {
         val mutation = parse(
            """
            given { ProductSku = 'ABC-123', CustomerId = 'C-9', Quantity = 2 }
            call Purchase
            """.trimIndent()
         ).rules<TaxiParser.MutationContext>(TaxiParser.RULE_mutation).single()
         mutation.typeReference().text.shouldBe("Purchase")
         mutation.memberReference().shouldBeNull()
      }

      it("4. parses call with a service and operation") {
         val mutation = parse(
            """
            query Buy {
               call PurchasingApi::doPurchase
            }
            """.trimIndent()
         ).rules<TaxiParser.MutationContext>(TaxiParser.RULE_mutation).single()
         mutation.typeReference().text.shouldBe("PurchasingApi")
         mutation.memberReference().typeReference().text.shouldBe("doPurchase")
      }

      it("4. parses call with a bare name and a projection") {
         val mutation = parse(
            """
            given { ProductSku = 'ABC-123' }
            call Purchase as {
               orderId : OrderId
               total : TotalPrice
            }
            """.trimIndent()
         ).rules<TaxiParser.MutationContext>(TaxiParser.RULE_mutation).single()
         mutation.memberReference().shouldBeNull()
         mutation.typeProjection().shouldNotBeNull()
      }

      it("4. parses call with arguments as an operation invocation") {
         val mutation = parse(
            """
            query Buy {
               call PurchasingApi::doPurchase(order)
            }
            """.trimIndent()
         ).rules<TaxiParser.MutationContext>(TaxiParser.RULE_mutation).single()
         mutation.operationInvocation().shouldNotBeNull()
      }

      val schema = """
         model Order {
            orderId : OrderId inherits String
         }
         service PurchasingApi {
            write operation doPurchase(Order):Order
         }
      """.trimIndent()

      // Calling an intent is compiled in a later phase. Until then,
      // `call Purchase` reports the same error as any unknown name.
      it("4. calling an intent by name gives a compilation error, not a crash") {
         """
            $schema
            write intent Purchase(Order): Order
            query Buy {
               given { orderId : OrderId = "123" }
               call Purchase
            }
         """.trimIndent().validated()
            .shouldContainMessage("Purchase is not a defined type. Was expecting to see a recognized type name here")
      }

      it("4. calling a service without an operation gives a compilation error") {
         """
            $schema
            query Buy {
               given { orderId : OrderId = "123" }
               call PurchasingApi
            }
         """.trimIndent().validated()
            .shouldContainMessage("Mutations require a reference to services and operations in the form of ServiceName::operationName. No operation name was provided")
      }
   }

   describe("satisfies clauses on models and operations") {
      it("compiles a schema that uses them, on both models and operations") {
         val doc = """
            type FirstName inherits String
            type EmailAddress inherits String
            type EmployeeId inherits String
            type LegalEntityName inherits String

            concept Person { FirstName, EmailAddress? }
            concept LegalEntity { LegalEntityName }
            write intent Hire(Person): EmployeeId
            relationship worksFor: Person -> LegalEntity?

            model Human satisfies Person {
               name : FirstName
               email : EmailAddress satisfies Person::EmailAddress
            }

            service HrApi {
               write operation hire(FirstName): EmployeeId satisfies Hire
            }
         """.trimIndent().compiled()
         doc.model("Human").fields.map { it.name }.shouldBe(listOf("name", "email"))
         doc.model("Human").declaredSatisfies.map { it.qualifiedName }.shouldBe(listOf("Person"))
         doc.model("Human").field("email").memberBindings.shouldHaveSize(1)
         doc.service("HrApi").operation("hire").satisfiedIntents.map { it.qualifiedName }.shouldBe(listOf("Hire"))
         doc.expressions.shouldBeEmpty()
      }
   }

   describe("worked examples from the spec parse without stray top-level expressions") {
      val examples = mapOf(
         "1.2" to """
            [[ A natural person. ]]
            concept Person {
                FirstName,
                LastName,
                DateOfBirth,
                EmailAddress?,
                PhoneNumber[]
            }

            concept Employee inherits Person {
                EmployeeId,
                LegalEntityName
            }
         """,
         "1.5" to """
            model Human satisfies Person {
                names: {
                    // `given` is a reserved word, so the spec's example needs backticks here
                    `given`: FirstName
                    surname: LastName
                }
                dob: DateOfBirth
                contact: EmailAddress?
                phones: PhoneNumber[]
            }

            model Contact satisfies Person {
                first: FirstName
                last: LastName
                dob: DateOfBirth
                primary: EmailAddress satisfies Person::EmailAddress
                secondary: EmailAddress
            }
         """,
         "2.2" to """
            concept ProductRequest      { ProductSku, CustomerId, Quantity }
            concept PurchaseConfirmation { OrderId, ProductSku, Quantity, TotalPrice }

            [[ Purchase a product on behalf of a customer. ]]
            write intent Purchase(request: ProductRequest): PurchaseConfirmation( ProductSku == request::ProductSku )
         """,
         "2.4" to """
            service PurchasingApi {
                write operation doPurchase(CustomerPurchaseOrder, Quantity): PurchaseResponse satisfies Purchase
            }
         """,
         "3.4" to """
            relationship worksFor: Person -> LegalEntity?

            model Employer satisfies LegalEntity { legalName: LegalEntityName, lei: LegalEntityId }

            // nested: target embedded under a field
            model Employee satisfies Person, worksFor {
                first: FirstName
                last:  LastName
                employer: Employer?
            }

            // flat: both ends at one level (a CSV row, a join result)
            model EmploymentRecord satisfies worksFor {
                first:     FirstName
                last:      LastName
                legalName: LegalEntityName
                lei:       LegalEntityId
            }
         """,
         "3.7 A" to """
            concept Person      { PersonId, FirstName, LastName }
            concept LegalEntity { LegalEntityId, LegalEntityName }

            relationship worksFor: Person -> LegalEntity?

            // HR system: employee record embeds the employer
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

            // Payroll export: one flat CSV row per employment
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

            // CRM: knows people, knows nothing about employers
            model CrmContact satisfies Person { id: PersonId, first: FirstName, last: LastName, email: EmailAddress }
            service CrmApi {
                operation contact(PersonId): CrmContact
            }

            given { PersonId = 'p-1' }
            find { HrEmployee } as {
                name:     FirstName
                employer: LegalEntityName? = worksFor::LegalEntityName
            }

            given { PersonId = 'p-1' }
            find { CrmContact } as {
                name:     FirstName
                employer: LegalEntityName? = worksFor::LegalEntityName
            } using { HrApi }

            given { PersonId = 'p-1' }
            find { Person } as {
                name:     FirstName
                employer: LegalEntityName? = worksFor::LegalEntityName
            } using { HrApi }
         """,
         "3.7 C" to """
            // package fbc (upstream, shared)
            concept Security { Isin, SecurityName }
            concept Issuer   { LegalEntityId, LegalEntityName }
            relationship hasIssuer: Security -> Issuer?

            // package sec (downstream)
            concept BondIssuer inherits Issuer { CreditRating }
            concept Bond inherits Security {
                CouponRate, MaturityDate,
                hasIssuer -> BondIssuer               // every Bond's issuer is a rated BondIssuer, exactly one
            }

            // Reference-data system: bond record embeds the issuer
            model RefDataIssuer satisfies BondIssuer { id: LegalEntityId, name: LegalEntityName, rating: CreditRating }
            model RefDataBond   satisfies Bond, hasIssuer {
                isin:     Isin
                name:     SecurityName
                coupon:   CouponRate
                maturity: MaturityDate
                issuer:   RefDataIssuer                // checked against the effective signature: BondIssuer, exactly one
            }

            // Pricing system: knows bonds, has no issuer data
            model PricedBond satisfies Bond {
                isin: Isin, name: SecurityName, coupon: CouponRate, maturity: MaturityDate, price: Price
            }

            // Legacy system: a Security-level realiser with a plain Issuer
            model LegacyIssuance satisfies hasIssuer {
                isin: Isin, name: SecurityName, issuerId: LegalEntityId, issuerName: LegalEntityName
            }

            given { Isin = 'XS123' }
            find { PricedBond } as {
                price:  Price
                issuer: LegalEntityName = hasIssuer::LegalEntityName     // static type LegalEntityName — no ? — because scope is a Bond
                rating: CreditRating    = hasIssuer::CreditRating        // available because the effective target is BondIssuer
            }
         """,
      )

      examples.forEach { (section, source) ->
         it("parses the example in spec section $section") {
            val parsed = parse(source.trimIndent())
            parsed.topLevelExpressions.shouldBeEmpty()
         }
      }

      it("parses the models in spec section 1.5 with their satisfies clauses and field bindings") {
         val parsed = parse(examples.getValue("1.5").trimIndent())
         val types = parsed.rules<TaxiParser.TypeDeclarationContext>(TaxiParser.RULE_typeDeclaration)
         types.map { it.satisfiesClause().text }.shouldBe(listOf("satisfiesPerson", "satisfiesPerson"))
         parsed.rules<TaxiParser.MemberBindingContext>(TaxiParser.RULE_memberBinding).single()
            .serviceOrMemberReferenceList().text.shouldBe("Person::EmailAddress")
      }
   }
})

private class ParsedSource(
   val root: ParserRuleContext,
   val topLevelExpressions: List<TaxiParser.ExpressionGroupContext>
) {
   @Suppress("UNCHECKED_CAST")
   fun <T : ParserRuleContext> rules(ruleIndex: Int): List<T> =
      Trees.findAllRuleNodes(root, ruleIndex).map { it as T }
}

/**
 * Parses the source without compiling it, failing on any syntax error.
 */
private fun parse(source: String): ParsedSource {
   val sourceName = "ontology-grammar-test.taxi"
   val result = DefaultTaxiTokenStreamParser().parse(CharStreams.fromString(source, sourceName))
   result.errors.shouldBeEmpty()
   val anyContext = result.tokens.tokenStore.tokenTable(sourceName).values().first()
   var root: ParserRuleContext = anyContext
   while (root.parent != null) {
      root = root.parent as ParserRuleContext
   }
   return ParsedSource(root, result.tokens.topLevelExpressions)
}
