package lang.taxi.generators.openApi

import lang.taxi.generators.UntypedScalarTyping
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import lang.taxi.compiled
import lang.taxi.generators.MemberRef
import lang.taxi.generators.TypeCandidate
import lang.taxi.generators.TypeRecommendation
import lang.taxi.generators.TypeRecommendationContext
import lang.taxi.generators.TypeRecommender
import lang.taxi.generators.openApi.BillingOpenApiSpec.DEBTOR
import lang.taxi.generators.openApi.BillingOpenApiSpec.DEBTORS_BY_CODE_SERVICE
import lang.taxi.generators.openApi.BillingOpenApiSpec.DEBTORS_SERVICE
import lang.taxi.generators.openApi.BillingOpenApiSpec.NAMESPACE
import lang.taxi.testing.TestHelpers.expectToCompileTheSame
import lang.taxi.types.PrimitiveType
import lang.taxi.types.QualifiedName
import org.intellij.lang.annotations.Language
import org.junit.jupiter.api.Test

class OpenApiTypeRecommendationTest {

   private val debtorCode = MemberRef.FieldRef(DEBTOR, "debtor_code")

   /**
    * Selects [answer] for the member it's told to (with a second, unselected candidate),
    * recommends nothing for everything else, and remembers what it was asked.
    */
   private class RecordingRecommender(
      private val answerFor: MemberRef? = null,
      private val answer: TypeCandidate? = null
   ) : TypeRecommender {
      val contexts = mutableListOf<TypeRecommendationContext>()
      override fun recommend(context: TypeRecommendationContext): TypeRecommendation {
         contexts.add(context)
         return if (context.member == answerFor && answer != null) {
            val alsoConsidered = answer.copy(type = QualifiedName.from("com.acme.AlsoConsidered"), matchScore = 20)
            TypeRecommendation(answer, listOf(answer, alsoConsidered))
         } else {
            TypeRecommendation.none()
         }
      }

      fun contextFor(member: MemberRef): TypeRecommendationContext = contexts.single { it.member == member }
   }

   /**
    * Untyped scalars stay primitives here, so what the recommender changes stands out; the
    * default - a semantic type per untyped scalar - has its own tests in [OpenApiUntypedScalarTest].
    */
   private fun generate(spec: String, recommender: TypeRecommender = RecordingRecommender()) =
      TaxiGenerator().generateAsStrings(
         spec,
         NAMESPACE,
         GeneratorOptions(
            sourceFileName = BillingOpenApiSpec.FILE_NAME,
            typeRecommender = recommender,
            untypedScalars = UntypedScalarTyping.Primitive
         )
      )

   private val document = OpenApiSourceDocument.parse(BillingOpenApiSpec.yaml, BillingOpenApiSpec.FILE_NAME)

   @Test
   fun `a property typed with x-taxi-type is reported as declared in the source, and the recommender isn't asked`() {
      val recommender = RecordingRecommender()
      val generated = generate(
         billingSpecWith(
            debtorCodeProperty = """
               debtor_code:
                 type: string
                 x-taxi-type:
                   name: com.acme.DebtorCode
            """
         ),
         recommender
      )
      val decision = generated.typeRecommendations[debtorCode]
      decision.shouldNotBeNull()
      decision.selected!!.type.shouldBe(QualifiedName.from("com.acme.DebtorCode"))
      decision.selected!!.declareNewType.shouldBe(false)
      decision.selected!!.matchScore.shouldBe(100)
      decision.selected!!.recommendedBy.shouldBe(TypeCandidate.DECLARED_IN_SOURCE)
      decision.candidates.shouldBe(listOf(decision.selected))
      recommender.contexts.none { it.member == debtorCode }.shouldBe(true)
   }

   @Test
   fun `x-taxi-type with create is reported as a new type over the property's primitive`() {
      val generated = generate(
         billingSpecWith(
            debtorCodeProperty = """
               debtor_code:
                 type: string
                 x-taxi-type:
                   name: DebtorCode
                   create: true
            """
         )
      )
      generated.typeRecommendations[debtorCode]!!.selected!!.inheritsFrom
         .shouldBe(PrimitiveType.STRING.toQualifiedName())
   }

   @Test
   fun `with primitive scalars, an untyped property gets the primitive, reported as the generator's default`() {
      val recommender = RecordingRecommender()
      val generated = generate(BillingOpenApiSpec.yaml, recommender)

      val decision = generated.typeRecommendations[debtorCode]
      decision.shouldNotBeNull()
      decision.selected!!.type.shouldBe(PrimitiveType.STRING.toQualifiedName())
      decision.selected!!.declareNewType.shouldBe(false)
      decision.selected!!.matchScore.shouldBe(0)
      decision.selected!!.recommendedBy.shouldBe(TypeCandidate.GENERATOR_DEFAULT)

      val context = recommender.contextFor(debtorCode)
      context.name.shouldBe("debtor_code")
      context.baseType.shouldBe(PrimitiveType.STRING)
      context.formatType.shouldBe("string")
      context.defaultNamespace.shouldBe(NAMESPACE)
      // What a new type for the member would be called, following the naming every generator shares
      context.defaultName.shouldBe(QualifiedName.from("${NAMESPACE.lowercase()}.debtor.DebtorCode"))

      generated.taxi.compiled().objectType(DEBTOR).field("debtor_code").type.qualifiedName
         .shouldBe(PrimitiveType.STRING.qualifiedName)
   }

   @Test
   fun `the context carries the spec's own type and description`() {
      val recommender = RecordingRecommender()
      generate(BillingOpenApiSpec.yaml, recommender)

      val balance = recommender.contextFor(MemberRef.FieldRef(DEBTOR, "balance"))
      balance.baseType.shouldBe(PrimitiveType.DECIMAL)
      balance.formatType.shouldBe("number/double")

      recommender.contextFor(MemberRef.FieldRef(DEBTOR, "legal_name")).documentation.shouldBe("The registered name")
   }

   @Test
   fun `parameters and scalar return types are put to the recommender, models and references aren't`() {
      val recommender = RecordingRecommender()
      generate(BillingOpenApiSpec.yaml, recommender)

      val pathParameter = recommender.contextFor(MemberRef.OperationParameterRef(DEBTORS_BY_CODE_SERVICE, "getDebtor", "debtorCode"))
      pathParameter.name.shouldBe("debtorCode")

      val queryParameter = recommender.contextFor(MemberRef.OperationParameterRef(DEBTORS_BY_CODE_SERVICE, "getDebtor", "include_archived"))
      // The parameter's name as generated - the member's name - not as written in the spec
      queryParameter.name.shouldBe("include_archived")
      queryParameter.baseType.shouldBe(PrimitiveType.BOOLEAN)

      // A return type is named for its operation
      val scalarReturn = recommender.contextFor(MemberRef.OperationReturnRef(DEBTORS_SERVICE, "createDebtor"))
      scalarReturn.name.shouldBe("createDebtor")
      scalarReturn.baseType.shouldBe(PrimitiveType.STRING)

      // Model returns and $ref properties have no scalar to recommend
      recommender.contexts.map { it.member }.shouldContainExactly(
         debtorCode,
         MemberRef.FieldRef(DEBTOR, "legal_name"),
         MemberRef.FieldRef(DEBTOR, "balance"),
         MemberRef.FieldRef("$NAMESPACE.Address", "street"),
         MemberRef.OperationParameterRef(DEBTORS_BY_CODE_SERVICE, "getDebtor", "debtorCode"),
         MemberRef.OperationParameterRef(DEBTORS_BY_CODE_SERVICE, "getDebtor", "include_archived"),
         MemberRef.OperationParameterRef(DEBTORS_BY_CODE_SERVICE, "getDebtor", "region"),
         MemberRef.FieldRef(BillingOpenApiSpec.CREATE_DEBTOR_BODY, "legal_name"),
         MemberRef.OperationReturnRef(DEBTORS_SERVICE, "createDebtor"),
      )
   }

   @Test
   fun `recommending an existing type makes the field that type, imported`() {
      val existingType = TypeCandidate(
         type = QualifiedName.from("com.acme.Foo"),
         declareNewType = false,
         inheritsFrom = null,
         matchScore = 80,
         rationale = "name matches",
         recommendedBy = "test"
      )
      val generated = generate(BillingOpenApiSpec.yaml, RecordingRecommender(debtorCode, existingType))

      generated.typeRecommendations[debtorCode]!!.selected!!.shouldBe(existingType)
      generated.typeRecommendations[debtorCode]!!.candidates.size.shouldBe(2)

      val existingTaxonomy = """
         namespace com.acme {
            type Foo inherits String
         }
      """.trimIndent()
      val compiled = expectToCompileTheSame(
         generated = generated.taxi + existingTaxonomy,
         expected = listOf(existingTaxonomy, expectedBillingTaxi(debtorCodeType = "com.acme.Foo"))
      )
      compiled.objectType(DEBTOR).field("debtor_code").type.qualifiedName.shouldBe("com.acme.Foo")
   }

   @Test
   fun `recommending a new type declares it, inheriting from the primitive`() {
      val newType = TypeCandidate(
         type = QualifiedName.from("$NAMESPACE.DebtorCode"),
         declareNewType = true,
         inheritsFrom = PrimitiveType.STRING.toQualifiedName(),
         matchScore = 50,
         rationale = "named from the field",
         recommendedBy = "test"
      )
      val generated = generate(BillingOpenApiSpec.yaml, RecordingRecommender(debtorCode, newType))

      val compiled = expectToCompileTheSame(
         generated = generated.taxi,
         expected = expectedBillingTaxi(
            debtorCodeType = "DebtorCode",
            additionalTypes = "type DebtorCode inherits String"
         )
      )
      compiled.objectType(DEBTOR).field("debtor_code").type.qualifiedName.shouldBe("$NAMESPACE.DebtorCode")
      document.pointerAt(generated.sourceMap.locationOf(MemberRef.TypeRef("$NAMESPACE.DebtorCode"))!!.location)
         .shouldBe("#/components/schemas/Debtor/properties/debtor_code")
   }

   /** The billing spec with the `debtor_code` property replaced */
   private fun billingSpecWith(@Language("yaml") debtorCodeProperty: String): String {
      // The property sits under components/schemas/Debtor/properties: four levels in
      val propertyIndent = "        "
      val original = """
        debtor_code:
          type: string
      """.trimIndent().prependIndent(propertyIndent)
      val replacement = debtorCodeProperty.trimIndent().prependIndent(propertyIndent)
      require(BillingOpenApiSpec.yaml.contains(original)) { "The billing spec no longer declares debtor_code as expected" }
      return BillingOpenApiSpec.yaml.replace(original, replacement)
   }

   /** What the billing spec generates, with `debtor_code` typed as [debtorCodeType] */
   @Language("taxi")
   private fun expectedBillingTaxi(debtorCodeType: String, additionalTypes: String = ""): String = """
      namespace $NAMESPACE {
         $additionalTypes

         closed model Debtor {
            debtor_code : $debtorCodeType
            [[ The registered name ]]
            legal_name : String
            balance : Decimal
            address : Address
         }

         closed model Address {
            street : String
         }

         parameter model AnonymousTypeCreateDebtorBody {
            legal_name : String
         }

         service DebtorsDebtorCodeService {
            @taxi.http.HttpOperation(method = "GET" , url = "http://billing.acme.com/api/debtors/{debtorCode}")
            operation getDebtor(
               @taxi.http.PathVariable(value = "debtorCode") debtorCode : String,
               @taxi.http.QueryVariable(value = "include-archived") include_archived : Boolean?,
               @taxi.http.QueryVariable(value = "region") region : String?
            ) : Debtor
         }
         service DebtorsService {
            @taxi.http.HttpOperation(method = "POST" , url = "http://billing.acme.com/api/debtors")
            operation createDebtor( @taxi.http.RequestBody anonymousTypeCreateDebtorBody : AnonymousTypeCreateDebtorBody? ) : String
         }
      }
   """.trimIndent()
}
