package lang.taxi

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import lang.taxi.expressions.ProjectingExpression
import lang.taxi.expressions.RelationshipTraversal
import lang.taxi.expressions.traversalCardinality
import lang.taxi.ontology.Cardinality
import lang.taxi.ontology.EffectiveSignature
import lang.taxi.query.TaxiQlQuery
import lang.taxi.testing.TestHelpers
import lang.taxi.types.MemberTypeReferenceExpression
import lang.taxi.types.ObjectType
import lang.taxi.types.ProjectionKind

/**
 * Relationships without a fixed source (or target), where concepts list the relationships they take part in.
 * eg:
 * ```
 * relationship isIssuedBy -> Issuer[]
 * concept FinancialInstrument { isIssuedBy }
 * concept InsurancePolicy { isIssuedBy -> Insurer[] }
 * ```
 */
class RelationshipParticipationSpec : DescribeSpec({
   val scalars = """
      type Isin inherits String
      type PolicyNumber inherits String
      type LicenseNumber inherits String
      type LegalEntityId inherits String
      type LegalEntityName inherits String
      type InsurerCode inherits String
      type LicensorCode inherits String
   """.trimIndent()

   val issuers = """
      $scalars
      concept Issuer   { LegalEntityId, LegalEntityName }
      concept Insurer inherits Issuer { InsurerCode }
      concept Licensor inherits Issuer { LicensorCode }
   """.trimIndent()

   fun List<CompilationError>.withCode(errorCode: ErrorCodes): List<CompilationError> {
      shouldHaveErrorCode(errorCode)
      return filter { it.errorCode == errorCode.errorCode }
   }

   fun String.errorsOf(): List<CompilationError> = this.validated().errors()

   fun TaxiDocument.participants(relationship: String): List<String> =
      satisfaction.participants(relationship(relationship)).map { it.qualifiedName }

   fun TaxiDocument.signature(relationship: String, vararg concepts: String): EffectiveSignature =
      satisfaction.effectiveSignature(relationship(relationship), concepts.map { concept(it) })

   fun String.query(): TaxiQlQuery {
      val (messages, queries) = Compiler(this, config = TestCompilerOptions.config).queriesWithErrorMessages()
      messages.errors().map { "${it.errorCode}: ${it.detailMessage}" }.shouldBeEmpty()
      return queries.single()
   }

   fun TaxiQlQuery.traversal(fieldName: String): RelationshipTraversal {
      return projectedObjectType!!.field(fieldName).accessor.shouldBeInstanceOf<MemberTypeReferenceExpression>()
         .sourceExpression.shouldBeInstanceOf<RelationshipTraversal>()
   }

   describe("a relationship's source is optional") {
      it("compiles a relationship with no source") {
         val doc = """
            $issuers
            relationship isIssuedBy -> Issuer[]
            concept FinancialInstrument { Isin, isIssuedBy }
         """.compiled()
         val relationship = doc.relationship("isIssuedBy")
         relationship.source.shouldBeNull()
         relationship.declaredTarget.toString().shouldBe("Issuer[]")
      }

      it("still compiles a relationship with a source") {
         val doc = """
            $issuers
            concept FinancialInstrument { Isin }
            relationship isIssuedBy: FinancialInstrument -> Issuer[]
         """.compiled()
         doc.relationship("isIssuedBy").source.shouldBe(doc.concept("FinancialInstrument"))
      }

      it("still rejects a source that isn't a single concept") {
         """
            $issuers
            concept FinancialInstrument { Isin }
            relationship isIssuedBy: FinancialInstrument[] -> Issuer[]
         """.errorsOf().shouldHaveErrorCode(ErrorCodes.RELATIONSHIP_INVALID_SOURCE)
      }
   }

   describe("a declared source is shorthand for the source listing the relationship") {
      fun systems(relationshipDeclaration: String, instrumentBody: String) = """
         $issuers
         concept FinancialInstrument { $instrumentBody }
         $relationshipDeclaration
         concept Bond inherits FinancialInstrument { isIssuedBy -> Insurer }

         model RefIssuer satisfies Insurer { id: LegalEntityId, name: LegalEntityName, code: InsurerCode }
         model RefBond satisfies Bond, isIssuedBy { isin: Isin, issuer: RefIssuer }
         model PricedBond satisfies Bond { isin: Isin }

         find { PricedBond } as {
            issuer: LegalEntityName = isIssuedBy::LegalEntityName
         }
      """.trimIndent()

      val shorthand = systems("relationship isIssuedBy: FinancialInstrument -> Issuer[]", "Isin")
      val longhand = systems("relationship isIssuedBy -> Issuer[]", "Isin, isIssuedBy")

      it("both forms compile without errors") {
         shorthand.errorsOf().shouldBeEmpty()
         longhand.errorsOf().shouldBeEmpty()
      }

      it("both forms have the same participants, signatures, realisers and traversals") {
         val docs = listOf(shorthand, longhand).map { Compiler(it, config = TestCompilerOptions.config).compile() }
         docs.forEach { doc ->
            doc.participants("isIssuedBy").shouldContainExactlyInAnyOrder("FinancialInstrument", "Bond")
            doc.signature("isIssuedBy", "FinancialInstrument").toString().shouldBe("Issuer[]")
            doc.signature("isIssuedBy", "Bond").toString().shouldBe("Insurer")
            doc.satisfaction.realisers(doc.relationship("isIssuedBy")).map { it.model.qualifiedName to it.targetPath?.dottedPath }
               .shouldContainExactly("RefBond" to "issuer")
         }
         val traversals = listOf(shorthand, longhand).map { it.query().traversal("issuer") }
         traversals.map { it.signature.toString() }.shouldContainExactly("Insurer", "Insurer")
         traversals.map { it.signature.cardinality }.shouldContainExactly(Cardinality.One, Cardinality.One)
      }
   }

   describe("a concept body can list a relationship it takes part in") {
      it("a bare name is a relationship, not a member") {
         val doc = """
            $issuers
            relationship isIssuedBy -> Issuer[]
            concept FinancialInstrument { Isin, isIssuedBy }
         """.compiled()
         val instrument = doc.concept("FinancialInstrument")
         instrument.members.map { it.type.qualifiedName }.shouldContainExactly("Isin")
         instrument.participations.map { it.relationship.qualifiedName }.shouldContainExactly("isIssuedBy")
         instrument.restrictions.shouldBeEmpty()
      }

      it("taking part isn't a requirement: a model satisfies the concept without holding the relationship") {
         val doc = """
            $issuers
            relationship isIssuedBy -> Issuer[]
            concept FinancialInstrument { Isin, isIssuedBy }
            model Instrument satisfies FinancialInstrument { isin: Isin }
         """.compiled()
         doc.satisfaction.satisfies(doc.model("Instrument"), doc.concept("FinancialInstrument")).shouldBe(true)
         doc.satisfaction.realises(doc.model("Instrument"), doc.relationship("isIssuedBy")).shouldBe(false)
      }

      it("a name with a target narrows the relationship, and also takes part") {
         val doc = """
            $issuers
            relationship isIssuedBy -> Issuer[]
            concept InsurancePolicy { PolicyNumber, isIssuedBy -> Insurer[] }
         """.compiled()
         doc.participants("isIssuedBy").shouldContainExactly("InsurancePolicy")
         doc.signature("isIssuedBy", "InsurancePolicy").toString().shouldBe("Insurer[]")
      }

      it("resolves a relationship imported from another namespace") {
         val doc = Compiler.forStrings(
            """
               namespace fbc {
                  type LegalEntityName inherits String
                  concept Issuer { LegalEntityName }
                  relationship isIssuedBy -> Issuer[]
               }
            """.trimIndent(),
            """
               import fbc.isIssuedBy
               namespace sec {
                  type Isin inherits String
                  concept Security { Isin, isIssuedBy }
               }
            """.trimIndent()
         ).compile()
         doc.concept("sec.Security").participations.single().relationship.qualifiedName.shouldBe("fbc.isIssuedBy")
      }

      describe("a short name that's both a relationship and a type") {
         val upstream = """
            namespace fbc {
               type LegalEntityName inherits String
               concept Issuer { LegalEntityName }
               relationship isIssuedBy -> Issuer[]
            }
         """.trimIndent()

         fun downstream(body: String) = """
            import fbc.isIssuedBy
            namespace sec {
               type Isin inherits String
               type isIssuedBy inherits String
               concept Security { Isin, $body }
            }
         """.trimIndent()

         it("is reported as ambiguous") {
            Compiler.forStrings(upstream, downstream("isIssuedBy")).validate()
               .withCode(ErrorCodes.CONCEPT_MEMBER_NAME_AMBIGUOUS)
               .single().detailMessage.shouldContain(
                  "In concept sec.Security, isIssuedBy is ambiguous: it could be relationship fbc.isIssuedBy or type sec.isIssuedBy. Use the qualified name of the one you mean"
               )
         }

         it("can be qualified to mean the relationship") {
            val (errors, doc) = Compiler.forStrings(upstream, downstream("fbc.isIssuedBy")).compileWithMessages()
            errors.errors().shouldBeEmpty()
            doc.concept("sec.Security").participations.single().relationship.qualifiedName.shouldBe("fbc.isIssuedBy")
            doc.concept("sec.Security").members.map { it.type.qualifiedName }.shouldContainExactly("sec.Isin")
         }

         it("can be qualified to mean the type") {
            val (errors, doc) = Compiler.forStrings(upstream, downstream("sec.isIssuedBy")).compileWithMessages()
            errors.errors().shouldBeEmpty()
            doc.concept("sec.Security").participations.shouldBeEmpty()
            doc.concept("sec.Security").members.map { it.type.qualifiedName }.shouldContainExactly("sec.Isin", "sec.isIssuedBy")
         }

         describe("at the end of a traversal") {
            val schema = """
               import fbc.isIssuedBy
               namespace sec {
                  type Isin inherits String
                  type isIssuedBy inherits String
                  concept Agent { sec.isIssuedBy }
                  concept Security { Isin }
                  relationship hasAgent: Security -> Agent
               }
            """.trimIndent()

            fun query(field: String) = """
               import fbc.isIssuedBy
               namespace sec

               find { Security } as { $field }
            """.trimIndent()

            it("is the type when the relationship can't be followed there") {
               val (messages, queries) = Compiler.forStrings(upstream, schema, query("agentRef : hasAgent::isIssuedBy"))
                  .queriesWithErrorMessages()
               messages.errors().map { "${it.errorCode}: ${it.detailMessage}" }.shouldBeEmpty()
               val accessor = queries.single().projectedObjectType!!.field("agentRef").accessor
                  .shouldBeInstanceOf<MemberTypeReferenceExpression>()
               accessor.targetType.qualifiedName.shouldBe("sec.isIssuedBy")
               accessor.sourceExpression.shouldBeInstanceOf<RelationshipTraversal>().relationship.qualifiedName.shouldBe("sec.hasAgent")
            }

            it("is still the relationship when qualified") {
               Compiler.forStrings(upstream, schema, query("agentRef : hasAgent::fbc.isIssuedBy::LegalEntityName"))
                  .validate().withCode(ErrorCodes.UNRESOLVED_TYPE)
                  .single().detailMessage.shouldContain("isIssuedBy can't be followed from sec.Agent")
            }
         }
      }

      describe("a relationship's qualified name") {
         val upstream = """
            namespace fbc {
               type LegalEntityName inherits String
               concept Issuer { LegalEntityName }
               concept Insurer inherits Issuer {}
               relationship isIssuedBy -> Issuer[]
            }
         """.trimIndent()

         it("can be narrowed") {
            val (errors, doc) = Compiler.forStrings(
               upstream,
               """
                  namespace sec {
                     type PolicyNumber inherits String
                     concept InsurancePolicy {
                        PolicyNumber
                        fbc.isIssuedBy -> fbc.Insurer[]
                     }
                  }
               """.trimIndent()
            ).compileWithMessages()
            errors.errors().shouldBeEmpty()
            val restriction = doc.concept("sec.InsurancePolicy").restrictions.single()
            restriction.relationship.qualifiedName.shouldBe("fbc.isIssuedBy")
            restriction.targetType.toQualifiedName().parameterizedName.shouldBe("lang.taxi.Array<fbc.Insurer>")
         }

         it("can be listed on its own") {
            val (errors, doc) = Compiler.forStrings(
               upstream,
               """
                  namespace sec {
                     type PolicyNumber inherits String
                     concept InsurancePolicy { PolicyNumber, fbc.isIssuedBy }
                  }
               """.trimIndent()
            ).compileWithMessages()
            errors.errors().shouldBeEmpty()
            doc.concept("sec.InsurancePolicy").participations.single().relationship.qualifiedName.shouldBe("fbc.isIssuedBy")
         }

         it("is reported when a narrowed name isn't a relationship") {
            Compiler.forStrings(
               upstream,
               """
                  namespace sec {
                     concept InsurancePolicy { fbc.LegalEntityName -> fbc.Insurer }
                  }
               """.trimIndent()
            ).validate().withCode(ErrorCodes.CONCEPT_RESTRICTION_NOT_A_RELATIONSHIP)
               .single().detailMessage.shouldContain("cannot narrow fbc.LegalEntityName")
         }

         it("doesn't change how lambdas, function types and projections parse") {
            """
               $issuers
               relationship isIssuedBy -> Issuer[]
               concept InsurancePolicy { PolicyNumber, isIssuedBy -> Insurer[] }
               model Movie { title: LegalEntityName, ids: LegalEntityId[] }
               declare function <T,A> reduce(T[], (T,A) -> A):A
               model Summary {
                  ids: LegalEntityId[]
                  first: LegalEntityId = reduce(this.ids, (id: LegalEntityId, first: LegalEntityId) -> first)
               }
               find { Movie[].filter( (LegalEntityName) -> LegalEntityName == "Jaws" ) } as (movie: Movie) -> {
                  title: LegalEntityName = movie.title
               }[]
            """.errorsOf().shouldBeEmpty()
         }
      }

      it("a declared source can also list the relationship, which changes nothing") {
         val doc = """
            $issuers
            concept Security { Isin, hasIssuer }
            relationship hasIssuer: Security -> Issuer?
         """.compiled()
         doc.participants("hasIssuer").shouldContainExactly("Security")
         doc.concept("Security").participations.single().relationship.source.shouldBe(doc.concept("Security"))
      }

      it("rejects a cardinality on a bare relationship name") {
         """
            $issuers
            relationship isIssuedBy -> Issuer[]
            concept FinancialInstrument { Isin, isIssuedBy? }
         """.errorsOf().withCode(ErrorCodes.CONCEPT_MEMBER_INVALID_TYPE)
            .single().detailMessage.shouldContain("isIssuedBy -> SomeConcept?")
      }

      it("rejects listing a relationship twice") {
         """
            $issuers
            relationship isIssuedBy -> Issuer[]
            concept InsurancePolicy { PolicyNumber, isIssuedBy, isIssuedBy -> Insurer[] }
         """.errorsOf().shouldHaveErrorCode(ErrorCodes.CONCEPT_DUPLICATE_MEMBER)
      }

      it("writes bare relationship names, and relationships with no source or target, back out") {
         val source = """
            $issuers
            concept FinancialInstrument { Isin }
            relationship hasHolder: FinancialInstrument -> Issuer?
            relationship isIssuedBy -> Issuer[]
            relationship isLicensedBy
            concept Bond inherits FinancialInstrument {
               [[ Bonds are issued ]]
               isIssuedBy
               isLicensedBy -> Licensor
               hasHolder -> Insurer
            }
         """.trimIndent()
         val doc = Compiler(source).compile()
         val generated = lang.taxi.generators.SchemaWriter().generateSchemas(listOf(doc))
         val written = generated.joinToString("\n")
         written.shouldContain("relationship isIssuedBy -> Issuer[]")
         written.shouldContain("relationship isLicensedBy\n")
         TestHelpers.expectToCompileTheSame(generated, source)
      }

      it("writes relationships from another namespace with their qualified names, so they read back the same") {
         val sources = listOf(
            """
               namespace fbc {
                  type LegalEntityName inherits String
                  concept Issuer { LegalEntityName }
                  concept Insurer inherits Issuer {}
                  concept Security { LegalEntityName }
                  relationship isIssuedBy
                  relationship hasHolder: Security -> Issuer?
                  relationship isRegulatedBy -> Issuer[]
               }
            """.trimIndent(),
            """
               import fbc.isIssuedBy
               import fbc.isRegulatedBy
               namespace sec {
                  type PolicyNumber inherits String
                  type isRegulatedBy inherits String
                  concept InsurancePolicy {
                     PolicyNumber
                     sec.isRegulatedBy
                     fbc.isRegulatedBy
                     fbc.isIssuedBy -> fbc.Insurer[]
                  }
                  concept Bond inherits fbc.Security {
                     isIssuedBy
                     fbc.hasHolder -> fbc.Insurer
                  }
               }
            """.trimIndent()
         )
         val (errors, doc) = Compiler.forStrings(sources).compileWithMessages()
         errors.errors().shouldBeEmpty()
         val generated = lang.taxi.generators.SchemaWriter().generateSchemas(listOf(doc))
         val written = generated.joinToString("\n")
         written.shouldContain("fbc.isIssuedBy -> fbc.Insurer[]")
         written.shouldContain("fbc.isRegulatedBy\n")
         written.shouldContain("relationship isIssuedBy\n")
         TestHelpers.expectToCompileTheSame(generated, sources)
      }

      it("writes a single concept's member types with their qualified names, as it can't see which relationships they clash with") {
         val (errors, doc) = Compiler.forStrings(
            """
               namespace fbc {
                  type LegalEntityName inherits String
                  concept Issuer { LegalEntityName }
                  relationship isRegulatedBy -> Issuer[]
               }
            """.trimIndent(),
            """
               import fbc.isRegulatedBy
               namespace sec {
                  type PolicyNumber inherits String
                  type isRegulatedBy inherits String
                  concept InsurancePolicy {
                     PolicyNumber
                     sec.isRegulatedBy
                     fbc.isRegulatedBy
                  }
               }
            """.trimIndent()
         ).compileWithMessages()
         errors.errors().shouldBeEmpty()
         val written = lang.taxi.generators.SchemaWriter().generateTaxi(doc.concept("sec.InsurancePolicy"))
         written.shouldContain("sec.PolicyNumber\n")
         written.shouldContain("sec.isRegulatedBy\n")
         written.shouldContain("fbc.isRegulatedBy\n")
      }

      it("writes a collection of a root type that shares a relationship's name as Array<>, so it reads back as the type") {
         val sources = listOf(
            """
               namespace a {
                  relationship rel
               }
            """.trimIndent(),
            """
               import a.rel
               type rel inherits String
               concept C { Array<rel> }
            """.trimIndent()
         )
         val (errors, doc) = Compiler.forStrings(sources).compileWithMessages()
         errors.errors().shouldBeEmpty()
         doc.concept("C").members.single().type.toQualifiedName().parameterizedName.shouldBe("lang.taxi.Array<rel>")
         val generated = lang.taxi.generators.SchemaWriter().generateSchemas(listOf(doc))
         generated.joinToString("\n").shouldContain("Array<rel>")
         TestHelpers.expectToCompileTheSame(generated, sources)
         lang.taxi.generators.SchemaWriter().generateTaxi(doc.concept("C")).shouldContain("Array<rel>")
      }

      it("writes a relationship a concept takes part in with its qualified name when a type shares its short name") {
         val sources = listOf(
            """
               namespace a {
                  relationship rel
                  concept C { a.rel }
               }
            """.trimIndent(),
            """
               namespace b {
                  type rel inherits String
               }
            """.trimIndent()
         )
         val (errors, doc) = Compiler.forStrings(sources).compileWithMessages()
         errors.errors().shouldBeEmpty()
         val generated = lang.taxi.generators.SchemaWriter().generateSchemas(listOf(doc))
         generated.joinToString("\n").shouldContain("a.rel\n")
         TestHelpers.expectToCompileTheSame(generated, sources)
         lang.taxi.generators.SchemaWriter().generateTaxi(doc.concept("a.C")).shouldContain("a.rel\n")
      }
   }

   describe("which concepts take part in a relationship") {
      val doc = """
         $issuers
         concept Security { Isin }
         concept Bond inherits Security { }
         concept InsurancePolicy { PolicyNumber, isIssuedBy -> Insurer[] }
         concept MotorPolicy inherits InsurancePolicy { }
         concept License { LicenseNumber, isIssuedBy }
         concept Unrelated { LegalEntityName }

         relationship hasIssuer: Security -> Issuer?
         relationship isIssuedBy -> Issuer[]
      """.compiled()

      it("the declared source and the concepts that inherit from it") {
         doc.participants("hasIssuer").shouldContainExactlyInAnyOrder("Security", "Bond")
      }

      it("concepts that list the relationship, bare or narrowed, and the concepts that inherit from them") {
         doc.participants("isIssuedBy").shouldContainExactlyInAnyOrder("InsurancePolicy", "MotorPolicy", "License")
      }

      it("a concept's relationships include those it is the declared source of") {
         doc.satisfaction.relationshipsOf(doc.concept("Bond")).map { it.qualifiedName }.shouldContainExactly("hasIssuer")
         doc.satisfaction.relationshipsOf(doc.concept("MotorPolicy")).map { it.qualifiedName }.shouldContainExactly("isIssuedBy")
         doc.satisfaction.relationshipsOf(doc.concept("Unrelated")).shouldBeEmpty()
      }

      it("warns when no concept takes part in a relationship") {
         val messages = """
            $issuers
            relationship isIssuedBy -> Issuer[]
         """.validated()
         messages.errors().shouldBeEmpty()
         messages.warnings().withCode(ErrorCodes.RELATIONSHIP_WITHOUT_PARTICIPANTS)
            .single().detailMessage.shouldContain("No concept takes part in relationship isIssuedBy")
      }

      it("doesn't warn about a relationship with a source") {
         """
            $issuers
            concept Security { Isin }
            relationship hasIssuer: Security -> Issuer?
         """.validated().shouldBeEmpty()
      }

      it("leaves out an imported relationship the import filter excludes") {
         val upstream = """
            $issuers
            concept Security { Isin }
            relationship hasIssuer: Security -> Issuer?
         """.compiled()
         val doc = Compiler(
            "type Price inherits Decimal",
            importSources = listOf(upstream),
            importSymbolFilter = ImportSymbolFilters.excludeNamed(setOf("hasIssuer"))
         ).compile()
         doc.containsType("Security").shouldBe(true)
         doc.containsRelationship("hasIssuer").shouldBe(false)
         doc.satisfaction.relationshipsOf(doc.concept("Security")).shouldBeEmpty()
      }
   }

   describe("restrictions apply wherever a concept takes part") {
      it("accepts narrowing a relationship declared on an unrelated concept") {
         val doc = """
            $issuers
            concept Security { Isin }
            relationship hasIssuer: Security -> Issuer?
            concept InsurancePolicy { PolicyNumber, hasIssuer -> Insurer }
         """.compiled()
         doc.participants("hasIssuer").shouldContainExactlyInAnyOrder("Security", "InsurancePolicy")
         doc.signature("hasIssuer", "InsurancePolicy").toString().shouldBe("Insurer")
      }

      it("still rejects widening the target") {
         """
            $issuers
            relationship isIssuedBy -> Insurer[]
            concept InsurancePolicy { PolicyNumber, isIssuedBy -> Issuer[] }
         """.errorsOf().shouldHaveErrorCode(ErrorCodes.CONCEPT_RESTRICTION_WIDENS_TARGET)
      }

      it("still rejects widening the cardinality") {
         """
            $issuers
            relationship isIssuedBy -> Issuer?
            concept InsurancePolicy { PolicyNumber, isIssuedBy -> Insurer[] }
         """.errorsOf().shouldHaveErrorCode(ErrorCodes.CONCEPT_RESTRICTION_WIDENS_CARDINALITY)
      }

      it("still rejects parents that narrow differently, unless the child restates it") {
         val schema = """
            $issuers
            concept Reinsurer inherits Issuer { InsurerCode }
            relationship isIssuedBy -> Issuer[]
            concept InsurancePolicy { PolicyNumber, isIssuedBy -> Insurer[] }
            concept Treaty { PolicyNumber, isIssuedBy -> Reinsurer[] }
         """.trimIndent()
         "$schema\nconcept ReinsuredPolicy inherits InsurancePolicy, Treaty { }".errorsOf()
            .shouldHaveErrorCode(ErrorCodes.CONCEPT_RESTRICTION_CONFLICT)
      }
   }

   describe("realisation follows participation") {
      val schema = """
         $issuers
         relationship isIssuedBy -> Issuer[]
         concept FinancialInstrument { Isin, isIssuedBy }
         model RefIssuer satisfies Issuer { id: LegalEntityId, name: LegalEntityName }
      """.trimIndent()

      it("a model that satisfies a concept that takes part can realise the relationship") {
         val doc = """
            $schema
            model Instrument satisfies FinancialInstrument, isIssuedBy { isin: Isin, issuers: RefIssuer[] }
         """.compiled()
         doc.satisfaction.realisationOf(doc.model("Instrument"), doc.relationship("isIssuedBy")).getOrNull()
            .shouldNotBeNull().targetPath!!.dottedPath.shouldBe("issuers")
      }

      it("reports a model that satisfies no concept that takes part, naming the concepts that do") {
         """
            $schema
            model Orphan satisfies isIssuedBy { isin: Isin, issuers: RefIssuer[] }
         """.errorsOf().withCode(ErrorCodes.RELATIONSHIP_SOURCE_NOT_SATISFIED)
            .single().detailMessage.shouldContain("any concept that takes part in it (FinancialInstrument)")
      }

      it("reports a model that declares a concept that takes part, but doesn't satisfy it") {
         """
            $schema
            model Instrument satisfies FinancialInstrument, isIssuedBy { issuers: RefIssuer[] }
         """.errorsOf().withCode(ErrorCodes.RELATIONSHIP_SOURCE_NOT_SATISFIED)
            .single().detailMessage.shouldContain("no field provides Isin")
      }

      it("gives the reasons for each concept the model doesn't satisfy against that concept only") {
         val message = """
            type PersonId inherits String
            type RegistrationId inherits String
            type AccountNumber inherits String
            concept Account { AccountNumber }
            relationship holds -> Account
            concept Person { PersonId, holds }
            concept Organisation { RegistrationId, holds }
            model RefAccount satisfies Account { number: AccountNumber }
            model Holder satisfies Person, Organisation, holds { account: RefAccount }
         """.errorsOf().withCode(ErrorCodes.RELATIONSHIP_SOURCE_NOT_SATISFIED).single().detailMessage
         message.shouldContain("Holder does not satisfy Person: no field provides PersonId")
         message.shouldContain("Holder does not satisfy Organisation: no field provides RegistrationId")
         message.shouldNotContain("Holder does not satisfy Person: no field provides RegistrationId")
         message.shouldNotContain("Holder does not satisfy Organisation: no field provides PersonId")
      }
   }

   describe("traversal follows participation") {
      val schema = """
         $issuers
         relationship isIssuedBy -> Issuer[]
         concept FinancialInstrument { Isin, isIssuedBy }
         concept InsurancePolicy { PolicyNumber, isIssuedBy -> Insurer }
         concept Film { LegalEntityName }

         model RefInsurer satisfies Insurer { id: LegalEntityId, name: LegalEntityName, code: InsurerCode }
         model Policy satisfies InsurancePolicy, isIssuedBy { number: PolicyNumber, insurer: RefInsurer }
         model PolicySummary satisfies InsurancePolicy { number: PolicyNumber }
         model FilmRecord satisfies Film { name: LegalEntityName }
      """.trimIndent()

      it("from a concept that takes part, typed by that concept's narrowing") {
         val instrument = "$schema\nfind { FinancialInstrument } as { issuers: LegalEntityName[] = isIssuedBy::LegalEntityName[] }"
            .query().traversal("issuers")
         instrument.signature.toString().shouldBe("Issuer[]")

         val policy = "$schema\nfind { InsurancePolicy } as { insurer: InsurerCode = isIssuedBy::InsurerCode }"
            .query().traversal("insurer")
         policy.signature.toString().shouldBe("Insurer")
      }

      it("from a model that satisfies a concept that takes part") {
         val inPlace = "$schema\nfind { Policy } as { insurer: InsurerCode = isIssuedBy::InsurerCode }".query().traversal("insurer")
         inPlace.realisation.shouldNotBeNull().targetPath!!.dottedPath.shouldBe("insurer")

         val found = "$schema\nfind { PolicySummary } as { insurer: InsurerCode = isIssuedBy::InsurerCode }".query().traversal("insurer")
         found.realisation.shouldBeNull()
      }

      it("not from a concept that doesn't take part") {
         "$schema\nfind { FilmRecord } as { issuer: LegalEntityName[] = isIssuedBy::LegalEntityName[] }".errorsOf()
            .withCode(ErrorCodes.UNRESOLVED_TYPE)
            .single().detailMessage.shouldContain("concept that takes part in it (FinancialInstrument, InsurancePolicy)")
      }
   }

   describe("a relationship's target is optional") {
      val schema = """
         $issuers
         relationship isIssuedBy
         concept FinancialInstrument { Isin, isIssuedBy -> Issuer[] }
         concept License { LicenseNumber, isIssuedBy -> Licensor }
      """.trimIndent()

      it("compiles a relationship with neither a source nor a target") {
         val doc = schema.compiled()
         doc.relationship("isIssuedBy").target.shouldBeNull()
         doc.relationship("isIssuedBy").declaredTarget.shouldBeNull()
         doc.signature("isIssuedBy", "FinancialInstrument").toString().shouldBe("Issuer[]")
         doc.signature("isIssuedBy", "License").toString().shouldBe("Licensor")
         schema.errorsOf().shouldBeEmpty()
      }

      it("a concept can take its target from a concept it inherits from") {
         """
            $schema
            concept Bond inherits FinancialInstrument { isIssuedBy }
         """.errorsOf().shouldBeEmpty()
      }

      it("a concept can take part without narrowing it, and then has no target") {
         val doc = """
            $schema
            concept Rating { LegalEntityName, isIssuedBy }
         """.compiled()
         doc.participants("isIssuedBy").shouldContainExactlyInAnyOrder("FinancialInstrument", "License", "Rating")
         val signature = doc.signature("isIssuedBy", "Rating")
         signature.targets.shouldBeEmpty()
         signature.target.shouldBeNull()
         signature.cardinality.shouldBeNull()
      }

      it("the declared source of a relationship with no target takes part, with no target") {
         val source = """
            $issuers
            concept Rating { LegalEntityName }
            relationship isIssuedBy: Rating
         """
         source.errorsOf().shouldBeEmpty()
         source.compiled().participants("isIssuedBy").shouldContainExactly("Rating")
      }

      describe("a model realising a relationship that has no target") {
         val ratings = """
            $schema
            type RatingScore inherits String
            concept Rating { RatingScore, isIssuedBy }
            model Agency satisfies Issuer { id: LegalEntityId, name: LegalEntityName }
         """.trimIndent()

         it("holds the target end in the field bound to the relationship") {
            val doc = """
               $ratings
               model AgencyRating satisfies Rating, isIssuedBy {
                  score: RatingScore
                  agency: Agency satisfies isIssuedBy
               }
            """.compiled()
            doc.satisfaction.realisationOf(doc.model("AgencyRating"), doc.relationship("isIssuedBy"))
               .getOrNull().shouldNotBeNull().targetPath.shouldNotBeNull().dottedPath.shouldBe("agency")
         }

         it("accepts a bound field of any cardinality") {
            """
               $ratings
               model AgencyRating satisfies Rating, isIssuedBy {
                  score: RatingScore
                  agencies: Agency[] satisfies isIssuedBy
               }
            """.errorsOf().shouldBeEmpty()
         }

         it("reports a model that doesn't say which field holds the target end") {
            """
               $ratings
               model AgencyRating satisfies Rating, isIssuedBy {
                  score: RatingScore
                  agency: Agency
               }
            """.errorsOf().withCode(ErrorCodes.RELATIONSHIP_TARGET_NOT_SATISFIED)
               .single().detailMessage.shouldContain("isIssuedBy has no target as AgencyRating sees it, so nothing says which field holds it. Add 'satisfies isIssuedBy'")
         }

         it("reports a bound field that isn't a model") {
            """
               $ratings
               model AgencyRating satisfies Rating, isIssuedBy {
                  score: RatingScore
                  agencyId: LegalEntityId satisfies isIssuedBy
               }
            """.errorsOf().withCode(ErrorCodes.RELATIONSHIP_BINDING_TARGET_MISMATCH)
               .single().detailMessage.shouldContain("as its type is not a model")
         }
      }

      it("traversal is typed by the scope's narrowing") {
         val traversal = """
            $schema
            find { License } as { licensor: LicensorCode = isIssuedBy::LicensorCode }
         """.trimIndent().query().traversal("licensor")
         traversal.signature.toString().shouldBe("Licensor")
         traversal.returnType.qualifiedName.shouldBe("Licensor")
      }
   }

   describe("following a relationship that has no target") {
      val schema = """
         $issuers
         type PostalCode inherits String
         type CityName inherits String
         concept Address { PostalCode, CityName? }
         concept Bond { Isin, isIssuedBy }

         relationship isIssuedBy
         relationship hasAddress -> Address
         relationship hasRegisteredOffice
         relationship hasHeadOffice: Issuer -> Address

         concept Issuer2 inherits Issuer { hasAddress, hasRegisteredOffice }
         model RefIssuer satisfies Issuer { id: LegalEntityId, name: LegalEntityName }
         model RefBond satisfies Bond { isin: Isin }
      """.trimIndent()

      fun String.errorsOfQuery(projection: String): List<CompilationError> = """
         $this
         find { Bond[] } as {
            $projection
         }
      """.trimIndent().errorsOf()

      it("is allowed when the traversal names the type it wants") {
         val query = """
            $schema
            find { Bond[] } as {
               isin : Isin
               issuerName : isIssuedBy::LegalEntityName
            }
         """.trimIndent().query()
         val traversal = query.traversal("issuerName")
         traversal.relationship.qualifiedName.shouldBe("isIssuedBy")
         traversal.sourceType.shouldNotBeNull().qualifiedName.shouldBe("Bond")
         traversal.targetConstraint.shouldBeNull()
         traversal.requestedType.shouldNotBeNull().qualifiedName.shouldBe("LegalEntityName")
         traversal.previous.shouldBeNull()
         traversal.steps.shouldContainExactly(traversal)
         query.projectedObjectType!!.field("issuerName").type.qualifiedName.shouldBe("LegalEntityName")
      }

      it("gives at most one value, unless the traversal gathers") {
         schema.errorsOfQuery("issuerName : LegalEntityName? = isIssuedBy::LegalEntityName").shouldBeEmpty()
         schema.errorsOfQuery("issuerNames : LegalEntityName[] = isIssuedBy::LegalEntityName[]").shouldBeEmpty()
         schema.errorsOfQuery("issuerName : LegalEntityName = isIssuedBy::LegalEntityName")
            .shouldHaveErrorCode(ErrorCodes.TRAVERSAL_CARDINALITY_MISMATCH)
      }

      it("is followed from a model that satisfies a concept that takes part") {
         """
            $schema
            find { RefBond } as { issuerName : isIssuedBy::LegalEntityName }
         """.trimIndent().query().traversal("issuerName").sourceType!!.qualifiedName.shouldBe("RefBond")
      }

      it("is rejected when the field's type is the relationship") {
         schema.errorsOfQuery("issuer : isIssuedBy").withCode(ErrorCodes.RELATIONSHIP_TRAVERSAL_UNTYPED)
            .single().detailMessage.shouldContain("isIssuedBy has no target from Bond, so nothing says what this field would be. Name the type to fetch through it (eg: isIssuedBy::SomeType)")
      }

      it("is rejected when the field's value is the relationship") {
         schema.errorsOfQuery("issuer : LegalEntityName? = isIssuedBy").withCode(ErrorCodes.RELATIONSHIP_TRAVERSAL_UNTYPED)
            .single().detailMessage.shouldContain("isIssuedBy has no target from Bond")
      }

      it("is rejected when the traversal asks for a concept or a model") {
         schema.errorsOfQuery("issuer : isIssuedBy::Issuer").withCode(ErrorCodes.RELATIONSHIP_TRAVERSAL_UNTYPED)
            .single().detailMessage.shouldContain("so it can only be followed to a semantic type (eg: isIssuedBy::LegalEntityName). Following it to a concept, such as Issuer, isn't supported yet")
         schema.errorsOfQuery("issuer : isIssuedBy::RefIssuer").withCode(ErrorCodes.RELATIONSHIP_TRAVERSAL_UNTYPED)
            .single().detailMessage.shouldContain("Following it to a model, such as RefIssuer, isn't supported yet")
      }

      it("looks through type aliases to decide whether the traversal asks for a model") {
         val aliased = """
            $schema
            type alias IssuerAlias as RefIssuer
            type alias IssuerAliasAlias as IssuerAlias
            type alias IssuerNameAlias as LegalEntityName
         """.trimIndent()
         aliased.errorsOfQuery("issuer : isIssuedBy::IssuerAlias").withCode(ErrorCodes.RELATIONSHIP_TRAVERSAL_UNTYPED)
            .single().detailMessage.shouldContain("Following it to a model, such as IssuerAlias, isn't supported yet")
         aliased.errorsOfQuery("issuer : isIssuedBy::IssuerAliasAlias").withCode(ErrorCodes.RELATIONSHIP_TRAVERSAL_UNTYPED)
            .single().detailMessage.shouldContain("Following it to a model, such as IssuerAliasAlias, isn't supported yet")
         aliased.errorsOfQuery("issuerName : IssuerNameAlias? = isIssuedBy::IssuerNameAlias").shouldBeEmpty()
      }

      it("is still only followed from a concept that takes part") {
         """
            $schema
            find { Address } as { issuerName : isIssuedBy::LegalEntityName }
         """.errorsOf().withCode(ErrorCodes.UNRESOLVED_TYPE)
            .single().detailMessage.shouldContain("isIssuedBy is not in scope here")
      }

      describe("through several relationships") {
         it("checks a step after one with no target only for a concept taking part, and its own target") {
            val query = """
               $schema
               find { Bond[] } as { postCode : isIssuedBy::hasAddress::PostalCode }
            """.trimIndent().query()
            val last = query.traversal("postCode")
            last.relationship.qualifiedName.shouldBe("hasAddress")
            last.sourceType.shouldBeNull()
            last.targetConstraint.shouldNotBeNull().type.qualifiedName.shouldBe("Address")
            last.requestedType.shouldNotBeNull().qualifiedName.shouldBe("PostalCode")
            val first = last.previous.shouldNotBeNull()
            first.relationship.qualifiedName.shouldBe("isIssuedBy")
            first.sourceType!!.qualifiedName.shouldBe("Bond")
            first.requestedType.shouldBeNull()
            last.steps.map { it.relationship.qualifiedName }.shouldContainExactly("isIssuedBy", "hasAddress")
         }

         it("still checks the type against a later step's own target") {
            schema.errorsOfQuery("postCode : isIssuedBy::hasAddress::Isin")
               .shouldHaveErrorCode(ErrorCodes.CONCEPT_MEMBER_NOT_FOUND)
         }

         it("can end in a type after a later step with no target") {
            schema.errorsOfQuery("office : isIssuedBy::hasRegisteredOffice::PostalCode").shouldBeEmpty()
         }

         it("must end in a type") {
            schema.errorsOfQuery("office : isIssuedBy::hasRegisteredOffice").withCode(ErrorCodes.RELATIONSHIP_TRAVERSAL_UNTYPED)
               .single().detailMessage.shouldContain("hasRegisteredOffice has no target, so nothing says what this field would be")
         }

         it("rejects a relationship no concept takes part in") {
            """
               $schema
               relationship hasAuditor
               find { Bond[] } as { auditor : isIssuedBy::hasAuditor::LegalEntityName }
            """.errorsOf().withCode(ErrorCodes.UNRESOLVED_TYPE)
               .single().detailMessage.shouldContain("hasAuditor can't be followed, as no concept takes part in it")
         }

         it("follows a later step from the target of the step before") {
            val source = """
               $issuers
               type PostalCode inherits String
               concept Address { PostalCode }
               concept Security { Isin }
               relationship hasIssuer: Security -> Issuer
               relationship hasHeadOffice: Issuer -> Address
               relationship hasAuditor: Address -> Issuer
            """.trimIndent()
            val last = """
               $source
               find { Security } as { postCode : hasIssuer::hasHeadOffice::PostalCode }
            """.trimIndent().query().traversal("postCode")
            last.sourceType!!.qualifiedName.shouldBe("Issuer")
            last.targetConstraint!!.type.qualifiedName.shouldBe("Address")
            """
               $source
               find { Security } as { auditor : hasIssuer::hasAuditor::LegalEntityName }
            """.errorsOf().withCode(ErrorCodes.UNRESOLVED_TYPE)
               .single().detailMessage.shouldContain("hasAuditor can't be followed from Issuer, which hasIssuer leads to, as Issuer doesn't take part in it")
         }
      }
   }

   describe("following a relationship narrowed to a semantic type") {
      val schema = """
         $issuers
         type FullName inherits LegalEntityName
         relationship isIssuedBy
         concept Bond { Isin, isIssuedBy -> FullName }
         model RefBond satisfies Bond { isin: Isin }
      """.trimIndent()

      fun errorsOfQuery(projection: String): List<CompilationError> = """
         $schema
         find { Bond } as { $projection }
      """.trimIndent().errorsOf()

      it("can be followed to that type, or a type it inherits from") {
         errorsOfQuery("name : isIssuedBy::FullName").shouldBeEmpty()
         errorsOfQuery("name : isIssuedBy::LegalEntityName").shouldBeEmpty()
      }

      it("can't be followed to another type") {
         errorsOfQuery("name : isIssuedBy::Isin").withCode(ErrorCodes.CONCEPT_MEMBER_NOT_FOUND)
            .single().detailMessage.shouldContain(
               "Isin can't be reached through isIssuedBy, which leads to FullName from Bond. Follow it to FullName, or a type FullName inherits from"
            )
      }
   }

   describe("a model satisfying several concepts that narrow the same relationship") {
      val schema = """
         $issuers
         relationship isIssuedBy -> Issuer[]
         concept FinancialInstrument { Isin, isIssuedBy }
         concept InsurancePolicy { PolicyNumber, isIssuedBy -> Insurer[] }
         concept License { LicenseNumber, isIssuedBy -> Licensor[] }

         model RefIssuer satisfies Issuer { id: LegalEntityId, name: LegalEntityName }
         model RefInsurer satisfies Insurer { id: LegalEntityId, name: LegalEntityName, code: InsurerCode }
         model RefLicensor satisfies Licensor { id: LegalEntityId, name: LegalEntityName, code: LicensorCode }
      """.trimIndent()

      it("uses the most specific target when one inherits from the other") {
         val doc = """
            $schema
            model BondPolicy satisfies FinancialInstrument, InsurancePolicy { isin: Isin, number: PolicyNumber }
         """.compiled()
         doc.signature("isIssuedBy", "FinancialInstrument", "InsurancePolicy").toString().shouldBe("Insurer[]")
         """
            $schema
            model BondPolicy satisfies FinancialInstrument, InsurancePolicy { isin: Isin, number: PolicyNumber }
         """.errorsOf().shouldBeEmpty()
      }

      it("accepts narrowings to unrelated targets, which leave no single target") {
         val source = """
            $schema
            model LicensedPolicy satisfies InsurancePolicy, License { number: PolicyNumber, license: LicenseNumber }
         """
         source.errorsOf().shouldBeEmpty()
         val signature = source.compiled().signature("isIssuedBy", "InsurancePolicy", "License")
         signature.targets.map { it.target.type.qualifiedName }.shouldContainExactlyInAnyOrder("Insurer", "Licensor")
         signature.target.shouldBeNull()
         signature.cardinality.shouldBe(Cardinality.Many)
      }

      it("a traversal from a model with unrelated narrowings is treated as having no target") {
         val schemaWithModel = """
            $schema
            model LicensedPolicy satisfies InsurancePolicy, License { number: PolicyNumber, license: LicenseNumber }
         """.trimIndent()
         val traversal = """
            $schemaWithModel
            find { LicensedPolicy } as { issuerNames : isIssuedBy::LegalEntityName[] }
         """.trimIndent().query().traversal("issuerNames")
         traversal.targetConstraint.shouldBeNull()
         traversal.signature.targets.size.shouldBe(2)
         traversal.requestedType!!.qualifiedName.shouldBe("LegalEntityName")
         """
            $schemaWithModel
            find { LicensedPolicy } as { issuers : isIssuedBy }
         """.errorsOf().shouldHaveErrorCode(ErrorCodes.RELATIONSHIP_TRAVERSAL_UNTYPED)
      }

      it("a realisation's target end must satisfy every unrelated narrowing") {
         val schemaWithBoth = """
            $schema
            model RefInsuringLicensor satisfies Insurer, Licensor {
               id: LegalEntityId, name: LegalEntityName, insurerCode: InsurerCode, licensorCode: LicensorCode
            }
         """
         """
            $schemaWithBoth
            model LicensedPolicy satisfies InsurancePolicy, License, isIssuedBy {
               number: PolicyNumber
               license: LicenseNumber
               issuers: RefInsuringLicensor[]
            }
         """.errorsOf().shouldBeEmpty()
         """
            $schemaWithBoth
            model LicensedPolicy satisfies InsurancePolicy, License, isIssuedBy {
               number: PolicyNumber
               license: LicenseNumber
               issuers: RefInsurer[]
            }
         """.errorsOf().withCode(ErrorCodes.RELATIONSHIP_TARGET_NOT_SATISFIED)
            .single().detailMessage.shouldContain("its target is Insurer[] and Licensor[]")
      }

      it("a realisation uses the most specific target of the concepts it satisfies") {
         val source = """
            $schema
            model BondPolicy satisfies FinancialInstrument, InsurancePolicy, isIssuedBy {
               isin: Isin
               number: PolicyNumber
               insurers: RefInsurer[]
            }
         """
         source.errorsOf().shouldBeEmpty()
         val doc = source.compiled()
         doc.satisfaction.realisationOf(doc.model("BondPolicy"), doc.relationship("isIssuedBy")).getOrNull()
            .shouldNotBeNull().targetPath!!.dottedPath.shouldBe("insurers")
      }

      it("a field bound to the relationship holds the target end") {
         val source = """
            $schema
            model BondPolicy satisfies FinancialInstrument, InsurancePolicy, isIssuedBy {
               isin: Isin
               number: PolicyNumber
               insurers: RefInsurer[] satisfies isIssuedBy
            }
         """
         source.errorsOf().shouldBeEmpty()
         val doc = source.compiled()
         doc.satisfaction.realisationOf(doc.model("BondPolicy"), doc.relationship("isIssuedBy")).getOrNull()
            .shouldNotBeNull().targetPath!!.dottedPath.shouldBe("insurers")
      }

      it("the bound field must still hold the most specific target") {
         """
            $schema
            model BondPolicy satisfies FinancialInstrument, InsurancePolicy, isIssuedBy {
               isin: Isin
               number: PolicyNumber
               issuers: RefIssuer[] satisfies isIssuedBy
            }
         """.errorsOf().shouldHaveErrorCode(ErrorCodes.RELATIONSHIP_BINDING_TARGET_MISMATCH)
      }

      it("accepts concepts that see the relationship the same way") {
         """
            $schema
            concept Rating { LegalEntityName, isIssuedBy }
            model RatedInstrument satisfies FinancialInstrument, Rating, isIssuedBy {
               isin: Isin
               name: LegalEntityName
               issuers: RefIssuer[]
            }
         """.errorsOf().shouldBeEmpty()
      }
   }

   describe("the spec's existing examples compile unchanged") {
      val exampleC = """
         type Isin inherits String
         type SecurityName inherits String
         type CouponRate inherits Decimal
         type MaturityDate inherits Date
         type CreditRating inherits String
         type LegalEntityId inherits String
         type LegalEntityName inherits String
         type Price inherits Decimal

         // package fbc (upstream, shared)
         concept Security { Isin, SecurityName }
         concept Issuer   { LegalEntityId, LegalEntityName }
         relationship hasIssuer: Security -> Issuer?

         // package sec (downstream)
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

      it("example C compiles, with Bond taking part in hasIssuer through Security") {
         exampleC.validated().shouldBeEmpty()
         val doc = exampleC.compiled()
         doc.participants("hasIssuer").shouldContainExactlyInAnyOrder("Security", "Bond")
         doc.satisfaction.realisers(doc.relationship("hasIssuer")).map { it.model.qualifiedName }
            .shouldContainExactlyInAnyOrder("RefDataBond", "LegacyIssuance")
      }

      it("example C's query is typed by Bond's narrowing") {
         val query = """
            $exampleC
            given { Isin = 'XS123' }
            find { PricedBond } as {
                price:  Price
                issuer: LegalEntityName = hasIssuer::LegalEntityName
                rating: CreditRating    = hasIssuer::CreditRating
            }
         """.trimIndent().query()
         query.traversal("issuer").signature.toString().shouldBe("BondIssuer")
         query.traversal("issuer").signature.cardinality.shouldBe(Cardinality.One)
      }
   }

   describe("projecting a relationship's target end with as") {
      val schema = """
         $issuers
         type Lei inherits String
         type PostalCode inherits String
         concept Address { PostalCode }
         concept Holder { LegalEntityName }

         relationship isIssuedBy
         relationship isInsuredBy -> Insurer?
         relationship isGuaranteedBy -> Issuer
         relationship hasHolders -> Holder[]
         relationship hasAddress: Issuer -> Address
         relationship hasRegisteredOffice: Issuer

         concept Bond { Isin, isIssuedBy, isInsuredBy, isGuaranteedBy, hasHolders }
         model RefBond satisfies Bond { isin: Isin }
      """.trimIndent()

      fun errorsOfQuery(projection: String, scope: String = "Bond[]"): List<CompilationError> = """
         $schema
         find { $scope } as {
            $projection
         }
      """.trimIndent().errorsOf()

      fun TaxiQlQuery.projecting(fieldName: String): ProjectingExpression =
         projectedObjectType!!.field(fieldName).accessor.shouldBeInstanceOf<ProjectingExpression>()

      fun projectionOf(projection: String, scope: String = "Bond[]"): ProjectingExpression {
         val fieldName = projection.substringBefore(":").trim()
         return """
            $schema
            find { $scope } as {
               $projection
            }
         """.trimIndent().query().projecting(fieldName)
      }

      it("compiles a relationship with a target to a projection of its traversal") {
         val projecting = projectionOf("insurerName: LegalEntityName? = isInsuredBy as LegalEntityName")
         val traversal = projecting.expression.shouldBeInstanceOf<RelationshipTraversal>()
         traversal.relationship.qualifiedName.shouldBe("isInsuredBy")
         traversal.sourceType!!.qualifiedName.shouldBe("Bond")
         traversal.targetConstraint!!.type.qualifiedName.shouldBe("Insurer")
         traversal.requestedType.shouldBeNull()
         projecting.projection.sourceType.qualifiedName.shouldBe("Insurer")
         projecting.projection.projectedType.qualifiedName.shouldBe("LegalEntityName")
         projecting.returnType.qualifiedName.shouldBe("LegalEntityName")
         projecting.traversalCardinality().shouldBe(Cardinality.ZeroOrOne)
      }

      it("compiles a relationship with no target, as the projection says what to build") {
         val projecting = projectionOf("issuerName: LegalEntityName? = isIssuedBy as LegalEntityName")
         val traversal = projecting.expression.shouldBeInstanceOf<RelationshipTraversal>()
         traversal.relationship.qualifiedName.shouldBe("isIssuedBy")
         traversal.targetConstraint.shouldBeNull()
         projecting.returnType.qualifiedName.shouldBe("LegalEntityName")
         projecting.traversalCardinality().shouldBe(Cardinality.ZeroOrOne)
      }

      it("compiles a traversal that ends in a relationship") {
         val projecting = projectionOf("postCode: PostalCode? = isInsuredBy::hasAddress as PostalCode")
         val last = projecting.expression.shouldBeInstanceOf<RelationshipTraversal>()
         last.steps.map { it.relationship.qualifiedName }.shouldContainExactly("isInsuredBy", "hasAddress")
         last.sourceType!!.qualifiedName.shouldBe("Insurer")
         projecting.returnType.qualifiedName.shouldBe("PostalCode")
      }

      it("compiles a traversal that ends in a relationship with no target") {
         val projecting = projectionOf("office: PostalCode? = isInsuredBy::hasRegisteredOffice as PostalCode")
         val last = projecting.expression.shouldBeInstanceOf<RelationshipTraversal>()
         last.relationship.qualifiedName.shouldBe("hasRegisteredOffice")
         last.targetConstraint.shouldBeNull()
      }

      it("compiles an inline projection as the field's type") {
         val query = """
            $schema
            find { Bond[] } as {
               issuer: isIssuedBy as { name: LegalEntityName, lei: Lei }
            }
         """.trimIndent().query()
         val field = query.projectedObjectType!!.field("issuer")
         field.type.shouldBeInstanceOf<ObjectType>().fields.map { it.name }.shouldContainExactly("name", "lei")
         field.accessor.shouldBeInstanceOf<ProjectingExpression>().expression.shouldBeInstanceOf<RelationshipTraversal>()
      }

      it("compiles a chain projected as the field's type") {
         val query = """
            $schema
            find { Bond[] } as {
               office: isInsuredBy::hasRegisteredOffice as { code: PostalCode }
            }
         """.trimIndent().query()
         val field = query.projectedObjectType!!.field("office")
         field.projection.shouldNotBeNull().projectedType.shouldBeInstanceOf<ObjectType>()
         val projecting = field.accessor.shouldBeInstanceOf<ProjectingExpression>()
         projecting.expression.shouldBeInstanceOf<RelationshipTraversal>().relationship.qualifiedName.shouldBe("hasRegisteredOffice")
      }

      it("is followed from a model that satisfies a concept that takes part") {
         projectionOf("issuerName: LegalEntityName? = isIssuedBy as LegalEntityName", scope = "RefBond")
            .expression.shouldBeInstanceOf<RelationshipTraversal>().sourceType!!.qualifiedName.shouldBe("RefBond")
      }

      it("takes its cardinality from the traversal") {
         errorsOfQuery("issuerName: LegalEntityName = isIssuedBy as LegalEntityName")
            .withCode(ErrorCodes.TRAVERSAL_CARDINALITY_MISMATCH)
            .single().detailMessage.shouldContain("but the relationship gives LegalEntityName? (zero or one)")
         errorsOfQuery("insurerName: LegalEntityName = isInsuredBy as LegalEntityName")
            .shouldHaveErrorCode(ErrorCodes.TRAVERSAL_CARDINALITY_MISMATCH)
         errorsOfQuery("guarantorName: LegalEntityName = isGuaranteedBy as LegalEntityName").shouldBeEmpty()
         projectionOf("guarantorName: LegalEntityName = isGuaranteedBy as LegalEntityName")
            .traversalCardinality().shouldBe(Cardinality.One)
      }

      it("projects each target end of a relationship that gathers, into a collection") {
         val projecting = projectionOf("holderNames: LegalEntityName[] = hasHolders as LegalEntityName[]")
         projecting.projection.projectionKind.shouldBe(ProjectionKind.Iteration)
         projecting.traversalCardinality().shouldBe(Cardinality.Many)
         errorsOfQuery("holderNames: LegalEntityName? = hasHolders as LegalEntityName[]")
            .single().detailMessage.shouldContain("is not assignable to type LegalEntityName")
      }

      it("rejects projecting a relationship that gathers into a single value") {
         errorsOfQuery("holderName: LegalEntityName? = hasHolders as LegalEntityName")
            .withCode(ErrorCodes.TRAVERSAL_SCALAR_AFTER_COLLECTION)
            .single().detailMessage.shouldContain("hasHolders gives a collection, so each of its values must be projected. Use as LegalEntityName[]")
         """
            $schema
            find { Bond[] } as {
               holders: hasHolders as { name: LegalEntityName }
            }
         """.trimIndent().errorsOf().withCode(ErrorCodes.TRAVERSAL_SCALAR_AFTER_COLLECTION)
            .single().detailMessage.shouldContain("Use as { ... }[]")
         """
            $schema
            find { Bond[] } as {
               holders: hasHolders as { name: LegalEntityName }[]
            }
         """.trimIndent().errorsOf().shouldBeEmpty()
      }

      it("is still only followed from a concept that takes part") {
         errorsOfQuery("issuerName: LegalEntityName? = isIssuedBy as LegalEntityName", scope = "Address")
            .withCode(ErrorCodes.UNRESOLVED_TYPE)
            .single().detailMessage.shouldContain("isIssuedBy is not in scope here")
         errorsOfQuery("auditor: LegalEntityName? = isInsuredBy::isIssuedBy as LegalEntityName")
            .withCode(ErrorCodes.UNRESOLVED_TYPE)
            .single().detailMessage.shouldContain("isIssuedBy can't be followed from Insurer")
      }

      it("still rejects a relationship with no target on its own") {
         errorsOfQuery("issuer: LegalEntityName? = isIssuedBy").shouldHaveErrorCode(ErrorCodes.RELATIONSHIP_TRAVERSAL_UNTYPED)
         errorsOfQuery("office: PostalCode? = isInsuredBy::hasRegisteredOffice").shouldHaveErrorCode(ErrorCodes.RELATIONSHIP_TRAVERSAL_UNTYPED)
      }

      it("can't be projected outside a projection") {
         """
            $schema
            find { isIssuedBy as LegalEntityName }
         """.trimIndent().errorsOf().shouldNotBeEmpty()
         """
            $schema
            model BondSummary {
               isin: Isin
               issuerName: LegalEntityName? = isIssuedBy as LegalEntityName
            }
         """.trimIndent().errorsOf().withCode(ErrorCodes.UNRESOLVED_TYPE)
            .single().detailMessage.shouldContain("can only be followed in a field of a projection")
      }

      it("compiles the docs' issuer and LEI example") {
         """
            type Isin inherits String
            type Lei inherits String
            type LegalEntityName inherits String

            concept Issuer { Lei }
            relationship isIssuedBy -> Issuer?
            concept Bond { Isin, isIssuedBy }

            service LeiRegistry {
               operation lookupName(Lei): LegalEntityName
            }

            find { Bond[] } as {
               isin:       Isin
               issuerLei:  Lei?             = isIssuedBy::Lei
               issuerName: LegalEntityName? = isIssuedBy as LegalEntityName
               issuer:     isIssuedBy as { name: LegalEntityName, lei: Lei }
            }
         """.trimIndent().errorsOf().shouldBeEmpty()
      }

      it("can't be projected in criteria") {
         errorsOfQuery("others: RefBond[]( LegalEntityName == (isIssuedBy as LegalEntityName) )")
            .withCode(ErrorCodes.UNRESOLVED_TYPE)
            .single().detailMessage.shouldContain("can't be followed in criteria")
      }
   }
})
