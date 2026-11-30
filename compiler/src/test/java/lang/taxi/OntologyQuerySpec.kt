package lang.taxi

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import lang.taxi.expressions.ProjectingExpression
import lang.taxi.expressions.RelationshipTraversal
import lang.taxi.expressions.TypeExpression
import lang.taxi.expressions.traversalCardinality
import lang.taxi.ontology.Cardinality
import lang.taxi.query.TaxiQlQuery
import lang.taxi.types.ArrayType
import lang.taxi.types.Concept
import lang.taxi.types.MemberTypeReferenceExpression
import lang.taxi.types.ObjectType

/**
 * Queries over concepts, intents and relationships: `find { Concept }`, `call Intent` and relationship traversal.
 * Test names start with the test number from the ontology primitives spec (§9), where one applies.
 */
class OntologyQuerySpec : DescribeSpec({
   // The ontology and systems from example A in the spec
   val people = """
      type PersonId inherits String
      type FirstName inherits String
      type LastName inherits String
      type EmailAddress inherits String
      type LegalEntityId inherits String
      type LegalEntityName inherits String
      type Title inherits String

      concept Person      { PersonId, FirstName, LastName }
      concept LegalEntity { LegalEntityId, LegalEntityName }

      relationship worksFor: Person -> LegalEntity?
      relationship employs: LegalEntity -> Person[]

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

      // Nothing to do with people
      model Film { title: Title }
   """.trimIndent()

   // The ontology and systems from example C in the spec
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
      concept Bond inherits Security {
         CouponRate, MaturityDate,
         hasIssuer -> BondIssuer
      }

      model RefDataIssuer satisfies BondIssuer { id: LegalEntityId, name: LegalEntityName, rating: CreditRating }
      model RefDataBond   satisfies Bond, hasIssuer {
         isin:     Isin
         name:     SecurityName
         coupon:   CouponRate
         maturity: MaturityDate
         issuer:   RefDataIssuer
      }
      model PricedBond satisfies Bond {
         isin: Isin, name: SecurityName, coupon: CouponRate, maturity: MaturityDate, price: Price
      }
      model LegacyIssuance satisfies hasIssuer {
         isin: Isin, name: SecurityName, issuerId: LegalEntityId, issuerName: LegalEntityName
      }
   """.trimIndent()

   val purchasing = """
      type ProductSku inherits String
      type OrderId inherits String
      type Price inherits Decimal

      model Confirmation { orderId: OrderId }
   """.trimIndent()

   fun String.errorsOf(): List<CompilationError> = this.validated().errors()

   fun List<CompilationError>.withCode(errorCode: ErrorCodes): List<CompilationError> {
      shouldHaveErrorCode(errorCode)
      return filter { it.errorCode == errorCode.errorCode }
   }

   fun String.query(): TaxiQlQuery {
      val (messages, queries) = Compiler(this, config = TestCompilerOptions.config).queriesWithErrorMessages()
      messages.errors().map { "${it.errorCode}: ${it.detailMessage}" }.shouldBeEmpty()
      return queries.single()
   }

   fun TaxiQlQuery.fieldValue(fieldName: String): MemberTypeReferenceExpression {
      return projectedObjectType!!.field(fieldName).accessor.shouldBeInstanceOf<MemberTypeReferenceExpression>()
   }

   fun TaxiQlQuery.traversal(fieldName: String): RelationshipTraversal {
      return fieldValue(fieldName).sourceExpression.shouldBeInstanceOf<RelationshipTraversal>()
   }

   describe("find { Concept }") {
      it("compiles a concept as the target, and as a collection") {
         val single = "$people\nfind { Person }".query()
         single.returnType.shouldBeInstanceOf<Concept>().qualifiedName.shouldBe("Person")
         single.projectedObjectType.shouldBeNull()

         val many = "$people\nfind { Person[] }".query()
         many.returnType.shouldBeInstanceOf<ArrayType>().memberType.qualifiedName.shouldBe("Person")
      }

      it("compiles criteria that refer to members of the concept") {
         val query = "$people\nfind { Person( FirstName == 'Jane' ) }".query()
         val target = query.discoveryType!!.expression.shouldBeInstanceOf<TypeExpression>()
         target.type.qualifiedName.shouldBe("Person")
         target.constraints.shouldHaveSize(1)
      }

      it("reports criteria that refer to a type that isn't a member of the concept") {
         "$people\nfind { Person( EmailAddress == 'jane@acme.com' ) }".errorsOf()
            .withCode(ErrorCodes.CONCEPT_MEMBER_NOT_FOUND)
            .single().detailMessage.shouldContain("EmailAddress is not a member of Person")
         "$people\nfind { Person[]( EmailAddress == 'jane@acme.com' ) }".errorsOf()
            .shouldHaveErrorCode(ErrorCodes.CONCEPT_MEMBER_NOT_FOUND)
      }

      it("compiles a projection from a concept") {
         val query = "$people\nfind { Person } as { name: FirstName }".query()
         query.projectedObjectType!!.field("name").type.qualifiedName.shouldBe("FirstName")
      }

      it("14. a concept can't be a given fact") {
         """
            $people
            given { Person = 'p-1' }
            find { Film }
         """.trimIndent().errorsOf().shouldHaveErrorCode(ErrorCodes.CONCEPT_NOT_CONSTRUCTIBLE)
      }
   }

   describe("call Intent") {
      val onePurchaser = """
         $purchasing
         write intent Purchase(ProductSku): OrderId
         service PurchasingApi {
            write operation buy(ProductSku): Confirmation satisfies Purchase
         }
      """.trimIndent()

      it("25. calls the one operation that satisfies the intent") {
         val query = """
            $onePurchaser
            given { ProductSku = 'ABC-123' }
            call Purchase
         """.trimIndent().query()
         val mutation = query.mutation.shouldNotBeNull()
         mutation.service.qualifiedName.shouldBe("PurchasingApi")
         mutation.operation.name.shouldBe("buy")
         mutation.intent.shouldNotBeNull().qualifiedName.shouldBe("Purchase")
         query.returnType.qualifiedName.shouldBe("Confirmation")
      }

      it("25. calls an intent declared in an imported schema") {
         val (_, query) = onePurchaser.compiledWithQuery(
            """
            given { ProductSku = 'ABC-123' }
            call Purchase
            """.trimIndent()
         )
         query.mutation!!.operation.name.shouldBe("buy")
         query.mutation!!.intent!!.qualifiedName.shouldBe("Purchase")
      }

      it("25. ignores operations in imported services that the import filter leaves out") {
         // The source replaces the imported PurchasingApi, so only its operation should satisfy Purchase
         val (messages, queries) = Compiler(
            source = """
               service PurchasingApi {
                  write operation buyNow(ProductSku): Confirmation satisfies Purchase
               }
               given { ProductSku = 'ABC-123' }
               call Purchase
            """.trimIndent(),
            importSources = listOf(onePurchaser.compiled()),
            importSymbolFilter = ImportSymbolFilters.excludeNamed(setOf("PurchasingApi"))
         ).queriesWithErrorMessages()
         messages.errors().map { "${it.errorCode}: ${it.detailMessage}" }.shouldBeEmpty()
         queries.single().mutation!!.operation.name.shouldBe("buyNow")
      }

      it("25. projects the result of the operation") {
         val query = """
            $onePurchaser
            given { ProductSku = 'ABC-123' }
            call Purchase as {
               id: OrderId
            }
         """.trimIndent().query()
         val (projectedType, _) = query.mutation!!.projectedType.shouldNotBeNull()
         projectedType.shouldBeInstanceOf<ObjectType>().field("id").type.qualifiedName.shouldBe("OrderId")
      }

      it("25. calling Service::operation doesn't record an intent") {
         val query = """
            $onePurchaser
            given { ProductSku = 'ABC-123' }
            call PurchasingApi::buy
         """.trimIndent().query()
         query.mutation!!.intent.shouldBeNull()
      }

      it("25. QUERY_INTENT_NO_PROVIDER when no operation satisfies the intent") {
         """
            $purchasing
            write intent Purchase(ProductSku): OrderId
            given { ProductSku = 'ABC-123' }
            call Purchase
         """.trimIndent().errorsOf().shouldHaveErrorCode(ErrorCodes.QUERY_INTENT_NO_PROVIDER)
      }

      it("25. QUERY_INTENT_AMBIGUOUS when more than one operation satisfies the intent, listing them") {
         val error = """
            $onePurchaser
            service BackupPurchasingApi {
               write operation buyAgain(ProductSku): Confirmation satisfies Purchase
            }
            given { ProductSku = 'ABC-123' }
            call Purchase
         """.trimIndent().errorsOf().withCode(ErrorCodes.QUERY_INTENT_AMBIGUOUS).single()
         error.detailMessage.shouldContain("PurchasingApi::buy")
         error.detailMessage.shouldContain("BackupPurchasingApi::buyAgain")
      }

      it("25. QUERY_CALL_TARGET_NOT_INTENT when the name isn't an intent") {
         """
            $onePurchaser
            given { ProductSku = 'ABC-123' }
            call ProductSku
         """.trimIndent().errorsOf().shouldHaveErrorCode(ErrorCodes.QUERY_CALL_TARGET_NOT_INTENT)
         """
            $onePurchaser
            given { ProductSku = 'ABC-123' }
            call NotDeclaredAnywhere
         """.trimIndent().errorsOf().shouldHaveErrorCode(ErrorCodes.QUERY_CALL_TARGET_NOT_INTENT)
      }

      it("25. a service without an operation keeps its own error") {
         """
            $onePurchaser
            given { ProductSku = 'ABC-123' }
            call PurchasingApi
         """.trimIndent().errorsOf()
            .shouldContainMessage("Mutations require a reference to services and operations in the form of ServiceName::operationName. No operation name was provided")
      }

      it("25. a read intent can't be called, as its provider isn't a write operation") {
         """
            $purchasing
            read intent Quote(ProductSku): Price
            service PricingApi {
               read operation quote(ProductSku): Price satisfies Quote
            }
            given { ProductSku = 'ABC-123' }
            call Quote
         """.trimIndent().errorsOf()
            .shouldContainMessage("Call statements are only valid with write operations.  Operation PricingApi::quote is not a write operation")
      }

      it("26. find { Price } is unchanged by intents that return a Price") {
         val withoutIntents = """
            $purchasing
            service PricingApi {
               read operation quote(ProductSku): Price
            }
            find { Price }
         """.trimIndent().query()
         val withIntents = """
            $purchasing
            read intent Quote(ProductSku): Price
            service PricingApi {
               read operation quote(ProductSku): Price satisfies Quote
            }
            find { Price }
         """.trimIndent().query()
         withIntents.mutation.shouldBeNull()
         val target = withIntents.discoveryType!!.expression.shouldBeInstanceOf<TypeExpression>()
         val targetWithoutIntents = withoutIntents.discoveryType!!.expression.shouldBeInstanceOf<TypeExpression>()
         target.type.shouldBe(targetWithoutIntents.type)
         target.constraints.shouldBe(targetWithoutIntents.constraints)
      }
   }

   describe("relationship traversal") {
      it("33. from a model that realises the relationship in a field, the traversal records where the target is") {
         val query = """
            $people
            find { HrEmployee } as {
               employer: LegalEntityName? = worksFor::LegalEntityName
            }
         """.trimIndent().query()
         val traversal = query.traversal("employer")
         traversal.relationship.qualifiedName.shouldBe("worksFor")
         traversal.scope.type.qualifiedName.shouldBe("HrEmployee")
         val realisation = traversal.realisation.shouldNotBeNull()
         realisation.targetPath!!.dottedPath.shouldBe("employer")
         realisation.flatTarget.shouldBeEmpty()
      }

      it("33. from a model that realises the relationship flat, the traversal records which fields hold the target") {
         val query = """
            $people
            find { PayrollRow } as {
               employer: LegalEntityName? = worksFor::LegalEntityName
            }
         """.trimIndent().query()
         val realisation = query.traversal("employer").realisation.shouldNotBeNull()
         realisation.targetPath.shouldBeNull()
         val legalEntity = realisation.flatTarget.single()
         legalEntity.concept.qualifiedName.shouldBe("LegalEntity")
         legalEntity.bindings.entries
            .associate { (member, paths) -> member.type.qualifiedName to paths.map { it.dottedPath } }
            .shouldBe(mapOf("LegalEntityId" to listOf("entityId"), "LegalEntityName" to listOf("entityName")))
      }

      it("33. from a model that doesn't realise the relationship, there's no realisation to read in place") {
         val query = """
            $people
            find { CrmContact } as {
               employer: LegalEntityName? = worksFor::LegalEntityName
            }
         """.trimIndent().query()
         query.traversal("employer").realisation.shouldBeNull()
      }

      it("33d. the static type comes from the declared scope: a bare target from a Bond, optional from a Security") {
         val fromBond = """
            $securities
            find { Bond } as {
               issuer: LegalEntityName = hasIssuer::LegalEntityName
            }
         """.trimIndent().query()
         fromBond.fieldValue("issuer").returnType.qualifiedName.shouldBe("LegalEntityName")
         fromBond.fieldValue("issuer").traversalCardinality().shouldBe(Cardinality.One)
         fromBond.traversal("issuer").signature.target!!.qualifiedName.shouldBe("BondIssuer")

         val fromSecurity = """
            $securities
            find { Security } as {
               issuer: LegalEntityName? = hasIssuer::LegalEntityName
            }
         """.trimIndent().query()
         fromSecurity.fieldValue("issuer").returnType.qualifiedName.shouldBe("LegalEntityName")
         fromSecurity.fieldValue("issuer").traversalCardinality().shouldBe(Cardinality.ZeroOrOne)
         fromSecurity.traversal("issuer").signature.target!!.qualifiedName.shouldBe("Issuer")
      }

      it("33d. TRAVERSAL_CARDINALITY_MISMATCH when a field is bare, and the traversal may not give a value") {
         """
            $securities
            find { Security } as {
               issuer: LegalEntityName = hasIssuer::LegalEntityName
            }
         """.trimIndent().errorsOf().shouldHaveErrorCode(ErrorCodes.TRAVERSAL_CARDINALITY_MISMATCH)
      }

      it("33d. a realiser whose target doesn't satisfy the scope's target is filtered out") {
         val schema = securities.compiled()
         fun realisersFrom(scope: String): List<String> {
            val (_, query) = securities.compiledWithQuery(
               """
               find { $scope } as {
                  issuer: LegalEntityName? = hasIssuer::LegalEntityName
               }
               """.trimIndent()
            )
            return schema.satisfaction.realisers(query.traversal("issuer").signature).map { it.model.qualifiedName }
         }
         realisersFrom("Security").shouldContainExactlyInAnyOrder("RefDataBond", "LegacyIssuance")
         realisersFrom("Bond").shouldContainExactly("RefDataBond")
      }

      it("33d. members of a narrowed target are only available where the restriction applies") {
         """
            $securities
            find { PricedBond } as {
               rating: CreditRating = hasIssuer::CreditRating
            }
         """.trimIndent().query().fieldValue("rating").returnType.qualifiedName.shouldBe("CreditRating")

         """
            $securities
            find { Security } as {
               rating: CreditRating? = hasIssuer::CreditRating
            }
         """.trimIndent().errorsOf().shouldHaveErrorCode(ErrorCodes.CONCEPT_MEMBER_NOT_FOUND)
      }

      it("34. after a [] relationship, every member must gather") {
         """
            $people
            find { LegalEntity } as {
               staff: FirstName = employs::FirstName
            }
         """.trimIndent().errorsOf().shouldHaveErrorCode(ErrorCodes.TRAVERSAL_SCALAR_AFTER_COLLECTION)

         val query = """
            $people
            find { LegalEntity } as {
               staff: FirstName[] = employs::FirstName[]
            }
         """.trimIndent().query()
         query.fieldValue("staff").returnType.shouldBeInstanceOf<ArrayType>().memberType.qualifiedName.shouldBe("FirstName")
         query.fieldValue("staff").traversalCardinality().shouldBe(Cardinality.Many)
         query.traversal("staff").returnType.shouldBeInstanceOf<ArrayType>().memberType.qualifiedName.shouldBe("Person")
      }

      // The spec's example is worksFor(this), but `this` on its own isn't an argument the grammar accepts
      it("35. a relationship can't be called") {
         """
            $people
            find { HrEmployee } as {
               employer: LegalEntityName? = worksFor(this.id)::LegalEntityName
            }
         """.trimIndent().errorsOf().shouldHaveErrorCode(ErrorCodes.RELATIONSHIP_NOT_CALLABLE)
         """
            $people
            find { HrEmployee } as {
               employer: LegalEntityName? = worksFor()
            }
         """.trimIndent().errorsOf().shouldHaveErrorCode(ErrorCodes.RELATIONSHIP_NOT_CALLABLE)
      }

      it("36. a relationship isn't in scope when the scope isn't its source") {
         """
            $people
            find { Film } as {
               employer: LegalEntityName? = worksFor::LegalEntityName
            }
         """.trimIndent().errorsOf()
            .withCode(ErrorCodes.UNRESOLVED_TYPE)
            .single().detailMessage.shouldContain("worksFor is not in scope here")
      }

      it("as projects the target end, keeping where the scope holds it") {
         val query = """
            $people
            find { HrEmployee } as {
               employer: LegalEntityName? = worksFor as LegalEntityName
            }
         """.trimIndent().query()
         val projecting = query.projectedObjectType!!.field("employer").accessor.shouldBeInstanceOf<ProjectingExpression>()
         val traversal = projecting.expression.shouldBeInstanceOf<RelationshipTraversal>()
         traversal.realisation!!.targetPath!!.dottedPath.shouldBe("employer")
         projecting.projection.sourceType.qualifiedName.shouldBe("LegalEntity")
         projecting.returnType.qualifiedName.shouldBe("LegalEntityName")
         projecting.traversalCardinality().shouldBe(Cardinality.ZeroOrOne)
      }

      it("as after a [] relationship projects each target end") {
         """
            $people
            find { LegalEntity } as {
               staff: FirstName[] = employs as FirstName[]
            }
         """.trimIndent().query().projectedObjectType!!.field("staff").accessor
            .shouldBeInstanceOf<ProjectingExpression>().traversalCardinality().shouldBe(Cardinality.Many)
         """
            $people
            find { LegalEntity } as {
               staff: FirstName? = employs as FirstName
            }
         """.trimIndent().errorsOf().shouldHaveErrorCode(ErrorCodes.TRAVERSAL_SCALAR_AFTER_COLLECTION)
      }

      it("a relationship can't be followed outside a projection") {
         """
            $people
            find { worksFor::LegalEntityName }
         """.trimIndent().errorsOf()
            .withCode(ErrorCodes.UNRESOLVED_TYPE)
            .single().detailMessage.shouldContain("can only be followed in a field of a projection")
      }

      it("a relationship can't be followed in criteria") {
         """
            $people
            find { HrEmployee } as {
               colleagues: CrmContact[]( FirstName == worksFor::LegalEntityName )
            }
         """.trimIndent().errorsOf()
            .withCode(ErrorCodes.UNRESOLVED_TYPE)
            .single().detailMessage.shouldContain("can't be followed in criteria")
      }
   }

   describe("the queries in the spec's worked examples") {
      it("example A, query 1: the scope already holds the edge") {
         val query = """
            $people
            given { PersonId = 'p-1' }
            find { HrEmployee } as {
               name:     FirstName
               employer: LegalEntityName? = worksFor::LegalEntityName
            }
         """.trimIndent().query()
         query.fieldValue("employer").returnType.qualifiedName.shouldBe("LegalEntityName")
         query.fieldValue("employer").traversalCardinality().shouldBe(Cardinality.ZeroOrOne)
         query.traversal("employer").realisation!!.targetPath!!.dottedPath.shouldBe("employer")
      }

      it("example A, query 2: the scope doesn't hold the edge") {
         val query = """
            $people
            given { PersonId = 'p-1' }
            find { CrmContact } as {
               name:     FirstName
               employer: LegalEntityName? = worksFor::LegalEntityName
            } using { HrApi }
         """.trimIndent().query()
         query.fieldValue("employer").traversalCardinality().shouldBe(Cardinality.ZeroOrOne)
         query.traversal("employer").realisation.shouldBeNull()
      }

      it("example A, query 3: the same edge, asked of the concept") {
         val query = """
            $people
            given { PersonId = 'p-1' }
            find { Person } as {
               name:     FirstName
               employer: LegalEntityName? = worksFor::LegalEntityName
            } using { HrApi }
         """.trimIndent().query()
         query.fieldValue("employer").traversalCardinality().shouldBe(Cardinality.ZeroOrOne)
         val traversal = query.traversal("employer")
         traversal.scope.type.qualifiedName.shouldBe("Person")
         traversal.realisation.shouldBeNull()
      }

      it("example C: narrowing through the declared scope") {
         val query = """
            $securities
            given { Isin = 'XS123' }
            find { PricedBond } as {
               price:  Price
               issuer: LegalEntityName = hasIssuer::LegalEntityName
               rating: CreditRating    = hasIssuer::CreditRating
            }
         """.trimIndent().query()
         query.fieldValue("issuer").returnType.qualifiedName.shouldBe("LegalEntityName")
         query.fieldValue("issuer").traversalCardinality().shouldBe(Cardinality.One)
         query.fieldValue("rating").returnType.qualifiedName.shouldBe("CreditRating")
         query.fieldValue("rating").traversalCardinality().shouldBe(Cardinality.One)
         query.traversal("issuer").realisation.shouldBeNull()
      }
   }
})
