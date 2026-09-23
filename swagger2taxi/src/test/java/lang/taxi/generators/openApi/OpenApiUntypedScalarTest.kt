package lang.taxi.generators.openApi

import lang.taxi.generators.UntypedScalarTyping
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import lang.taxi.generators.MemberRef
import lang.taxi.generators.TypeCandidate
import lang.taxi.generators.openApi.BillingOpenApiSpec.DEBTOR
import lang.taxi.generators.openApi.BillingOpenApiSpec.DEBTORS_BY_CODE_SERVICE
import lang.taxi.generators.openApi.BillingOpenApiSpec.DEBTORS_SERVICE
import lang.taxi.generators.openApi.BillingOpenApiSpec.NAMESPACE
import lang.taxi.testing.TestHelpers.expectToCompileTheSame
import lang.taxi.types.PrimitiveType
import org.intellij.lang.annotations.Language
import org.junit.jupiter.api.Test

/**
 * What the generator does with scalars the spec doesn't give a taxi type, by default and
 * with [UntypedScalarTyping.Primitive].
 */
class OpenApiUntypedScalarTest {

   private fun generate(options: GeneratorOptions = GeneratorOptions()) =
      TaxiGenerator().generateAsStrings(BillingOpenApiSpec.yaml, NAMESPACE, options)

   /**
    * The type a member's semantic type is named for sits in its own namespace, lowercased,
    * under the default one - as the Avro generator names them.
    */
   private val debtorTypes = "${NAMESPACE.lowercase()}.debtor"
   private val addressTypes = "${NAMESPACE.lowercase()}.address"
   private val createDebtorBodyTypes = "${NAMESPACE.lowercase()}.anonymoustypecreatedebtorbody"
   private val debtorsByCodeServiceTypes = "${NAMESPACE.lowercase()}.debtorsdebtorcodeservice"
   private val debtorsServiceTypes = "${NAMESPACE.lowercase()}.debtorsservice"

   @Test
   fun `by default every untyped scalar property, parameter and response gets a type named for it`() {
      val generated = generate()

      @Language("taxi")
      val expected = """
         namespace $NAMESPACE {
            closed model Debtor {
               debtor_code : $debtorTypes.DebtorCode
               [[ The registered name ]]
               legal_name : $debtorTypes.LegalName
               balance : $debtorTypes.Balance
               address : Address
            }

            closed model Address {
               street : $addressTypes.Street
            }

            parameter model AnonymousTypeCreateDebtorBody {
               legal_name : $createDebtorBodyTypes.LegalName
            }

            service DebtorsDebtorCodeService {
               @taxi.http.HttpOperation(method = "GET" , url = "http://billing.acme.com/api/debtors/{debtorCode}")
               operation getDebtor(
                  @taxi.http.PathVariable(value = "debtorCode") debtorCode : $debtorsByCodeServiceTypes.DebtorCode,
                  @taxi.http.QueryVariable(value = "include-archived") include_archived : $debtorsByCodeServiceTypes.IncludeArchived?,
                  @taxi.http.QueryVariable(value = "region") region : $debtorsByCodeServiceTypes.Region?
               ) : Debtor
            }
            service DebtorsService {
               @taxi.http.HttpOperation(method = "POST" , url = "http://billing.acme.com/api/debtors")
               operation createDebtor( @taxi.http.RequestBody anonymousTypeCreateDebtorBody : AnonymousTypeCreateDebtorBody? ) : $debtorsServiceTypes.CreateDebtor
            }
         }
         namespace $debtorTypes {
            type DebtorCode inherits String
            type LegalName inherits String
            type Balance inherits Decimal
         }
         namespace $addressTypes {
            type Street inherits String
         }
         namespace $createDebtorBodyTypes {
            type LegalName inherits String
         }
         namespace $debtorsByCodeServiceTypes {
            type DebtorCode inherits String
            type IncludeArchived inherits Boolean
            type Region inherits String
         }
         namespace $debtorsServiceTypes {
            type CreateDebtor inherits String
         }
      """.trimIndent()
      expectToCompileTheSame(generated.taxi, expected)
   }

   @Test
   fun `a type named for a member is reported as the generator's default, declaring a new type over the primitive`() {
      val generated = generate()

      val decision = generated.typeRecommendations[MemberRef.FieldRef(DEBTOR, "balance")]
      decision.shouldNotBeNull()
      decision.selected!!.type.fullyQualifiedName.shouldBe("$debtorTypes.Balance")
      decision.selected!!.inheritsFrom.shouldBe(PrimitiveType.DECIMAL.toQualifiedName())
      decision.selected!!.recommendedBy.shouldBe(TypeCandidate.GENERATOR_DEFAULT)
      decision.candidates.shouldBe(listOf(decision.selected))

      generated.typeRecommendations[MemberRef.OperationParameterRef(DEBTORS_BY_CODE_SERVICE, "getDebtor", "include_archived")]!!
         .selected!!.type.fullyQualifiedName.shouldBe("$debtorsByCodeServiceTypes.IncludeArchived")
      generated.typeRecommendations[MemberRef.OperationReturnRef(DEBTORS_SERVICE, "createDebtor")]!!
         .selected!!.type.fullyQualifiedName.shouldBe("$debtorsServiceTypes.CreateDebtor")
   }

   @Test
   fun `the new type is located at the member it was named for`() {
      val generated = generate(GeneratorOptions(sourceFileName = BillingOpenApiSpec.FILE_NAME))
      val document = OpenApiSourceDocument.parse(BillingOpenApiSpec.yaml, BillingOpenApiSpec.FILE_NAME)

      document.pointerAt(generated.sourceMap.locationOf(MemberRef.TypeRef("$debtorTypes.Balance"))!!.location)
         .shouldBe("#/components/schemas/Debtor/properties/balance")
   }

   @Test
   fun `with primitive scalars, untyped scalars are the primitive the OpenAPI type maps to`() {
      val generated = generate(GeneratorOptions(untypedScalars = UntypedScalarTyping.Primitive))

      @Language("taxi")
      val expected = """
         namespace $NAMESPACE {
            closed model Debtor {
               debtor_code : String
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
      expectToCompileTheSame(generated.taxi, expected)
      generated.typeRecommendations[MemberRef.FieldRef(DEBTOR, "balance")]!!.selected
         .shouldBe(TypeCandidate.generatorDefault(PrimitiveType.DECIMAL.toQualifiedName(), declareNewType = false, baseType = PrimitiveType.DECIMAL))
   }
}
