package lang.taxi.generators.openApi

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import lang.taxi.CompilationError
import lang.taxi.Compiler
import lang.taxi.ErrorCodes
import lang.taxi.TaxiDocument
import lang.taxi.TestCompilerOptions
import lang.taxi.compiled
import lang.taxi.errors
import lang.taxi.generators.GeneratedTaxiCode
import lang.taxi.generators.Level
import lang.taxi.ontology.Relationship
import lang.taxi.services.Operation
import lang.taxi.shouldHaveErrorCode
import lang.taxi.types.Concept
import lang.taxi.types.MemberBinding
import lang.taxi.validated
import org.intellij.lang.annotations.Language
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/**
 * `x-taxi-satisfies`: what a model, a field or an operation satisfies, declared in the spec.
 *
 * Each test generates Taxi from a spec, compiles it with a small ontology, and checks the result
 * is the same as compiling the Taxi a person would write by hand.
 */
class OpenApiTaxiSatisfiesTest {

   /** A cut-down copy of the ontology in the FIBO trading demo: the bank's types, some FIBO concepts, and an intent */
   private val ontology = listOf(
      """
      namespace demo.bank

      type Isin inherits String
      type Lei inherits String
      type PortfolioId inherits String
      type CurrencyCode inherits String
      type NominalAmount inherits Decimal
      type IdempotencyKey inherits String
      type OmsOrderId inherits String
      type OmsOrderStatus inherits String
      """.trimIndent(),
      """
      namespace fibo

      type IssuerShortName inherits String
      type IsNegotiable inherits Boolean

      concept LegalEntity { demo.bank.Lei, IssuerShortName }
      concept CorporateBond { demo.bank.Isin, IsNegotiable }
      relationship isIssuedBy: CorporateBond -> LegalEntity
      """.trimIndent(),
      """
      namespace demo.bank.ontology

      type OrderNominal inherits demo.bank.NominalAmount

      concept BondOrderRequest {
         demo.bank.Isin
         demo.bank.PortfolioId
         OrderNominal
         demo.bank.CurrencyCode
         demo.bank.IdempotencyKey
      }

      concept BondOrderAcknowledgement {
         demo.bank.OmsOrderId
         demo.bank.OmsOrderStatus
         demo.bank.Isin
      }

      write intent SubmitBondOrder(request: BondOrderRequest): BondOrderAcknowledgement
      """.trimIndent()
   )

   private val securityMasterNamespace = "demo.bank.securitymaster"
   private val omsNamespace = "demo.bank.oms"

   /** The security master's bond, as a person would write it */
   private val handWrittenSecurityMaster = """
      namespace demo.bank.securitymaster

      closed model IssuerReference satisfies fibo.LegalEntity {
         lei: demo.bank.Lei
         shortName: fibo.IssuerShortName
      }

      closed model SecurityMasterBond satisfies fibo.CorporateBond, fibo.isIssuedBy {
         isin: demo.bank.Isin
         issuer: IssuerReference satisfies fibo.isIssuedBy
         negotiable: fibo.IsNegotiable
      }
   """.trimIndent()

   /** The order management system's order submission, as a person would write it */
   private val handWrittenOms = """
      namespace demo.bank.oms

      parameter model OrderTicket {
         isin: demo.bank.Isin
         portfolioId: demo.bank.PortfolioId
         nominal: demo.bank.ontology.OrderNominal
         currency: demo.bank.CurrencyCode
      }

      closed model OrderAcknowledgement satisfies demo.bank.ontology.BondOrderAcknowledgement {
         orderId: demo.bank.OmsOrderId
         status: demo.bank.OmsOrderStatus
         isin: demo.bank.Isin
      }

      service OrderManagementApi {
         write operation submitOrder(idempotencyKey: demo.bank.IdempotencyKey, orderTicket: OrderTicket): OrderAcknowledgement
            satisfies demo.bank.ontology.SubmitBondOrder
      }
   """.trimIndent()

   /** [test], once per OpenAPI version */
   private fun inEachVersion(name: String, test: (version: String) -> Unit): List<DynamicTest> =
      listOf("3.0.0", "3.1.0").map { version -> dynamicTest("$name (OpenAPI $version)") { test(version) } }

   private fun generate(spec: String, namespace: String): GeneratedTaxiCode =
      TaxiGenerator().generateAsStrings(spec, namespace, primitiveScalars)

   /** The ontology compiled with [sources], which must compile without errors */
   private fun compileWithOntology(sources: List<String>): TaxiDocument {
      val errors = (ontology + sources).validated().errors()
      errors.map { "${it.errorCode}: ${it.detailMessage}" }.shouldBeEmpty()
      return (ontology + sources).compiled()
   }

   private fun compileWithOntology(generated: GeneratedTaxiCode): TaxiDocument = compileWithOntology(generated.taxi)

   private fun errorsCompilingWithOntology(generated: GeneratedTaxiCode): List<CompilationError> =
      (ontology + generated.taxi).validated().errors()

   private fun TaxiDocument.satisfiesOf(model: String): List<String> =
      objectType(model).declaredSatisfies.map { it.qualifiedName }

   private fun TaxiDocument.bindingsOf(model: String, field: String): List<MemberBinding> =
      objectType(model).field(field).memberBindings

   private fun TaxiDocument.operation(name: String): Operation =
      services.flatMap { it.operations }.single { it.name == name }

   private fun TaxiDocument.satisfiedIntentsOf(operation: String): List<String> =
      operation(operation).satisfiedIntents.map { it.qualifiedName }

   @Language("yaml")
   private fun securityMasterSpec(version: String, @Language("yaml") issuerProperty: String = issuerWrappedInAllOf) = """
openapi: "$version"
info:
  version: 1.0.0
  title: Security master
servers:
  - url: http://securityMaster/secmaster
paths:
  /instruments/{isin}:
    get:
      operationId: getInstrumentByIsin
      parameters:
        - name: isin
          in: path
          required: true
          schema:
            type: string
            x-taxi-type:
              name: demo.bank.Isin
              create: false
      responses:
        "200":
          description: The bond with this ISIN
          content:
            application/json:
              schema:
                ${'$'}ref: '#/components/schemas/SecurityMasterBond'
components:
  schemas:
    IssuerReference:
      type: object
      x-taxi-satisfies: fibo.LegalEntity
      required: [lei, shortName]
      properties:
        lei:
          type: string
          x-taxi-type:
            name: demo.bank.Lei
            create: false
        shortName:
          type: string
          x-taxi-type:
            name: fibo.IssuerShortName
            create: false
    SecurityMasterBond:
      type: object
      x-taxi-satisfies: [fibo.CorporateBond, fibo.isIssuedBy]
      required: [isin, issuer, negotiable]
      properties:
        isin:
          type: string
          x-taxi-type:
            name: demo.bank.Isin
            create: false
${issuerProperty.prependIndent("        ")}
        negotiable:
          type: boolean
          x-taxi-type:
            name: fibo.IsNegotiable
            create: false
""".trimStart()

   /** The issuer property, written as OpenAPI 3.0 needs it to keep `x-taxi-satisfies` next to a reference */
   private val issuerWrappedInAllOf = """
issuer:
  allOf:
    - ${'$'}ref: '#/components/schemas/IssuerReference'
  x-taxi-satisfies: fibo.isIssuedBy
""".trim()

   /** The issuer property, with `x-taxi-satisfies` next to the `$ref` */
   private val issuerNextToRef = """
issuer:
  ${'$'}ref: '#/components/schemas/IssuerReference'
  x-taxi-satisfies: fibo.isIssuedBy
""".trim()

   @Language("yaml")
   private fun omsSpec(version: String, intent: String = "demo.bank.ontology.SubmitBondOrder") = """
openapi: "$version"
info:
  version: 1.0.0
  title: Order management
servers:
  - url: http://orderManagement
paths:
  /oms/orders:
    post:
      operationId: submitOrder
      x-taxi-satisfies: $intent
      parameters:
        - name: idempotencyKey
          in: header
          required: true
          schema:
            type: string
            x-taxi-type:
              name: demo.bank.IdempotencyKey
              create: false
      requestBody:
        required: true
        content:
          application/json:
            schema:
              ${'$'}ref: '#/components/schemas/OrderTicket'
      responses:
        "200":
          description: The order was accepted
          content:
            application/json:
              schema:
                ${'$'}ref: '#/components/schemas/OrderAcknowledgement'
components:
  schemas:
    OrderTicket:
      type: object
      required: [isin, portfolioId, nominal, currency]
      properties:
        isin:
          type: string
          x-taxi-type: { name: demo.bank.Isin, create: false }
        portfolioId:
          type: string
          x-taxi-type: { name: demo.bank.PortfolioId, create: false }
        nominal:
          type: number
          x-taxi-type: { name: demo.bank.ontology.OrderNominal, create: false }
        currency:
          type: string
          x-taxi-type: { name: demo.bank.CurrencyCode, create: false }
    OrderAcknowledgement:
      type: object
      x-taxi-satisfies: demo.bank.ontology.BondOrderAcknowledgement
      required: [orderId, status, isin]
      properties:
        orderId:
          type: string
          x-taxi-type: { name: demo.bank.OmsOrderId, create: false }
        status:
          type: string
          x-taxi-type: { name: demo.bank.OmsOrderStatus, create: false }
        isin:
          type: string
          x-taxi-type: { name: demo.bank.Isin, create: false }
""".trimStart()

   @TestFactory
   fun `a component schema satisfies concepts and relationships, as the hand-written model does`() =
      inEachVersion("model satisfies") { version ->
         val generated = generate(securityMasterSpec(version), securityMasterNamespace)
         generated.messages.shouldBeEmpty()
         generated.concatenatedSource.shouldContain("closed model SecurityMasterBond satisfies fibo.CorporateBond, fibo.isIssuedBy {")

         val fromSpec = compileWithOntology(generated)
         val handWritten = compileWithOntology(listOf(handWrittenSecurityMaster))
         val bond = "$securityMasterNamespace.SecurityMasterBond"
         fromSpec.satisfiesOf(bond).shouldContainExactly("fibo.CorporateBond", "fibo.isIssuedBy")
         fromSpec.satisfiesOf(bond).shouldBe(handWritten.satisfiesOf(bond))
         // Resolved by the compiler to what each name is
         val (concept, relationship) = fromSpec.objectType(bond).declaredSatisfies
         concept.shouldBeInstanceOf<Concept>()
         relationship.shouldBeInstanceOf<Relationship>()
      }

   @TestFactory
   fun `a property bound to a relationship, wrapped in allOf, is bound as the hand-written field is`() =
      inEachVersion("field satisfies, ref wrapped in allOf") { version ->
         val generated = generate(securityMasterSpec(version, issuerWrappedInAllOf), securityMasterNamespace)
         generated.messages.shouldBeEmpty()
         generated.concatenatedSource.shouldContain(Regex("""issuer : IssuerReference\s+satisfies fibo.isIssuedBy"""))

         val fromSpec = compileWithOntology(generated)
         val handWritten = compileWithOntology(listOf(handWrittenSecurityMaster))
         val bond = "$securityMasterNamespace.SecurityMasterBond"
         // Typed as the referenced component, not a subtype of it
         fromSpec.objectType(bond).field("issuer").type.qualifiedName.shouldBe("$securityMasterNamespace.IssuerReference")
         fromSpec.bindingsOf(bond, "issuer").map { it.toString() }.shouldContainExactly("fibo.isIssuedBy")
         fromSpec.bindingsOf(bond, "issuer").shouldBe(handWritten.bindingsOf(bond, "issuer"))
      }

   @Test
   fun `in OpenAPI 3_1 x-taxi-satisfies next to a ref is read`() {
      val generated = generate(securityMasterSpec("3.1.0", issuerNextToRef), securityMasterNamespace)
      generated.messages.shouldBeEmpty()
      val fromSpec = compileWithOntology(generated)
      val bond = "$securityMasterNamespace.SecurityMasterBond"
      fromSpec.objectType(bond).field("issuer").type.qualifiedName.shouldBe("$securityMasterNamespace.IssuerReference")
      fromSpec.bindingsOf(bond, "issuer").map { it.toString() }.shouldContainExactly("fibo.isIssuedBy")
   }

   @Test
   fun `in OpenAPI 3_0 x-taxi-satisfies next to a ref is dropped by the parser, and reported`() {
      val generated = generate(securityMasterSpec("3.0.0", issuerNextToRef), securityMasterNamespace)
      val warning = generated.messages.single()
      warning.level.shouldBe(Level.WARN)
      warning.message.shouldContain("The x-taxi-satisfies on property 'issuer' of SecurityMasterBond")
      warning.message.shouldContain("allOf: [{ \$ref: '#/components/schemas/IssuerReference' }]")
      generated.concatenatedSource.shouldContain("issuer : IssuerReference\n")
   }

   @TestFactory
   fun `a property bound to a member of a concept is bound as the hand-written field is`() =
      inEachVersion("field satisfies a concept member") { version ->
         // Two ISINs, so the acknowledgement's ISIN is ambiguous unless one field is bound to it
         @Language("yaml")
         val spec = """
openapi: "$version"
info:
  version: 1.0.0
  title: Order management
paths: {}
components:
  schemas:
    OrderAcknowledgement:
      type: object
      x-taxi-satisfies: demo.bank.ontology.BondOrderAcknowledgement
      required: [orderId, status, isin, replacedIsin]
      properties:
        orderId:
          type: string
          x-taxi-type: { name: demo.bank.OmsOrderId, create: false }
        status:
          type: string
          x-taxi-type: { name: demo.bank.OmsOrderStatus, create: false }
        isin:
          type: string
          x-taxi-type: { name: demo.bank.Isin, create: false }
          x-taxi-satisfies: demo.bank.ontology.BondOrderAcknowledgement::demo.bank.Isin
        replacedIsin:
          type: string
          x-taxi-type: { name: demo.bank.Isin, create: false }
""".trimStart()
         val handWritten = """
            namespace demo.bank.oms

            closed model OrderAcknowledgement satisfies demo.bank.ontology.BondOrderAcknowledgement {
               orderId: demo.bank.OmsOrderId
               status: demo.bank.OmsOrderStatus
               isin: demo.bank.Isin satisfies demo.bank.ontology.BondOrderAcknowledgement::demo.bank.Isin
               replacedIsin: demo.bank.Isin
            }
         """.trimIndent()
         val generated = generate(spec, omsNamespace)
         generated.messages.shouldBeEmpty()
         generated.concatenatedSource.shouldContain(Regex("""isin : demo.bank.Isin\s+satisfies demo.bank.ontology.BondOrderAcknowledgement::demo.bank.Isin"""))

         val acknowledgement = "$omsNamespace.OrderAcknowledgement"
         val fromSpec = compileWithOntology(generated)
         fromSpec.bindingsOf(acknowledgement, "isin").map { it.toString() }
            .shouldContainExactly("demo.bank.ontology.BondOrderAcknowledgement::demo.bank.Isin")
         fromSpec.bindingsOf(acknowledgement, "isin")
            .shouldBe(compileWithOntology(listOf(handWritten)).bindingsOf(acknowledgement, "isin"))
      }

   @TestFactory
   fun `an operation satisfies an intent, as the hand-written operation does`() = inEachVersion("operation satisfies") { version ->
      val generated = generate(omsSpec(version), omsNamespace)
      generated.messages.shouldBeEmpty()
      generated.concatenatedSource.shouldContain(Regex("""write operation submitOrder\(.*\) : OrderAcknowledgement satisfies demo.bank.ontology.SubmitBondOrder"""))
      generated.concatenatedSource.shouldContain("closed model OrderAcknowledgement satisfies demo.bank.ontology.BondOrderAcknowledgement {")

      val fromSpec = compileWithOntology(generated)
      val handWritten = compileWithOntology(listOf(handWrittenOms))
      fromSpec.satisfiedIntentsOf("submitOrder").shouldContainExactly("demo.bank.ontology.SubmitBondOrder")
      fromSpec.satisfiedIntentsOf("submitOrder").shouldBe(handWritten.satisfiedIntentsOf("submitOrder"))
      val acknowledgement = "$omsNamespace.OrderAcknowledgement"
      fromSpec.satisfiesOf(acknowledgement).shouldBe(handWritten.satisfiesOf(acknowledgement))
   }

   @Test
   fun `names without a namespace are put in the spec's namespace`() {
      val generated = generate(omsSpec("3.0.0", intent = "SubmitBondOrder"), "demo.bank.ontology")
      generated.concatenatedSource.shouldContain(Regex("""write operation submitOrder\(.*\) : OrderAcknowledgement satisfies SubmitBondOrder"""))
      compileWithOntology(generated).satisfiedIntentsOf("submitOrder").shouldContainExactly("demo.bank.ontology.SubmitBondOrder")
   }

   @Test
   fun `an operation that names a concept as its intent is reported when the taxi compiles`() {
      val generated = generate(omsSpec("3.0.0", intent = "demo.bank.ontology.BondOrderRequest"), omsNamespace)
      generated.messages.shouldBeEmpty()
      errorsCompilingWithOntology(generated).shouldHaveErrorCode(ErrorCodes.SATISFIES_NON_INTENT)
   }

   @Test
   fun `a name that doesn't exist is reported when the taxi compiles`() {
      val generated = generate(omsSpec("3.0.0", intent = "demo.bank.ontology.NoSuchIntent"), omsNamespace)
      generated.messages.shouldBeEmpty()
      errorsCompilingWithOntology(generated).map { it.detailMessage }.joinToString("\n")
         .shouldContain("demo.bank.ontology.NoSuchIntent")
   }

   @Test
   fun `calling the intent selects the generated operation`() {
      val schema = compileWithOntology(generate(omsSpec("3.0.0"), omsNamespace))
      val (messages, queries) = Compiler(
         source = """
            import demo.bank.ontology.SubmitBondOrder
            call SubmitBondOrder
         """.trimIndent(),
         importSources = listOf(schema),
         config = TestCompilerOptions.config
      ).queriesWithErrorMessages()
      messages.errors().map { "${it.errorCode}: ${it.detailMessage}" }.shouldBeEmpty()
      val mutation = queries.single().mutation.shouldNotBeNull()
      mutation.operation.name.shouldBe("submitOrder")
      mutation.service.qualifiedName.shouldBe("$omsNamespace.OmsOrdersService")
      mutation.intent.shouldNotBeNull().qualifiedName.shouldBe("demo.bank.ontology.SubmitBondOrder")
   }

   @Test
   fun `a query follows the relationship from the generated model`() {
      val schema = compileWithOntology(generate(securityMasterSpec("3.0.0"), securityMasterNamespace))
      val (messages, queries) = Compiler(
         source = """
            import demo.bank.securitymaster.SecurityMasterBond
            import fibo.isIssuedBy
            import demo.bank.Lei
            find { SecurityMasterBond } as {
               issuerLei: Lei = isIssuedBy::Lei
            }
         """.trimIndent(),
         importSources = listOf(schema),
         config = TestCompilerOptions.config
      ).queriesWithErrorMessages()
      messages.errors().map { "${it.errorCode}: ${it.detailMessage}" }.shouldBeEmpty()
      queries.shouldHaveSize(1)
   }

   @Test
   fun `satisfies on a component that doesn't become a model is ignored, and reported`() {
      @Language("yaml")
      val spec = """
openapi: "3.0.0"
info:
  version: 1.0.0
  title: Security master
paths: {}
components:
  schemas:
    IsinCode:
      type: string
      x-taxi-satisfies: fibo.CorporateBond
    BondStatus:
      type: string
      enum: [Active, Matured]
      x-taxi-satisfies: fibo.CorporateBond
    ExistingBond:
      type: object
      x-taxi-type:
        name: demo.bank.Bond
        create: false
      x-taxi-satisfies: fibo.CorporateBond
      properties:
        isin:
          type: string
    Bond:
      type: object
      properties:
        isin:
          ${'$'}ref: '#/components/schemas/IsinCode'
        status:
          ${'$'}ref: '#/components/schemas/BondStatus'
""".trimStart()
      val generated = generate(spec, securityMasterNamespace)
      val warnings = generated.messages.map { it.message }
      generated.messages.map { it.level }.shouldContainExactly(Level.WARN, Level.WARN, Level.WARN)
      warnings[0].shouldContain("The x-taxi-satisfies on schema IsinCode (#/components/schemas/IsinCode) has been ignored: it's a scalar type")
      warnings[1].shouldContain("The x-taxi-satisfies on schema BondStatus (#/components/schemas/BondStatus) has been ignored: it's an enum")
      warnings[2].shouldContain("The x-taxi-satisfies on schema ExistingBond (#/components/schemas/ExistingBond) has been ignored: its x-taxi-type has create: false")
      generated.concatenatedSource.shouldNotContainSatisfies()
   }

   @Test
   fun `a value that isn't a name, or a list of names, is ignored and reported`() {
      @Language("yaml")
      val spec = """
openapi: "3.0.0"
info:
  version: 1.0.0
  title: Security master
paths: {}
components:
  schemas:
    Bond:
      type: object
      x-taxi-satisfies: 42
      properties:
        isin:
          type: string
          x-taxi-satisfies: [fibo.isIssuedBy, { name: fibo.CorporateBond }]
""".trimStart()
      val generated = generate(spec, securityMasterNamespace)
      val warnings = generated.messages.map { it.message }
      warnings.shouldHaveSize(2)
      warnings.single { it.contains("schema Bond") }
         .shouldContain("should be a name, or a list of names such as [fibo.CorporateBond], but was 42. It has been ignored")
      warnings.single { it.contains("property 'isin'") }
         .shouldContain("entry '{name=fibo.CorporateBond}'")
      generated.concatenatedSource.shouldContain("closed model Bond {")
      // The entry that could be read is kept
      generated.concatenatedSource.shouldContain(Regex("""isin : String\s+satisfies fibo.isIssuedBy"""))
   }

   private fun String.shouldNotContainSatisfies() {
      this.contains("satisfies").shouldBe(false)
   }
}
