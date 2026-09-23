package lang.taxi.generators.openApi

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import lang.taxi.Compiler
import lang.taxi.generators.MemberRef
import lang.taxi.sources.SourceCodeLanguages
import lang.taxi.types.CompilationUnit
import lang.taxi.generators.openApi.BillingOpenApiSpec.CREATE_DEBTOR_BODY
import lang.taxi.generators.openApi.BillingOpenApiSpec.DEBTOR
import lang.taxi.generators.openApi.BillingOpenApiSpec.DEBTORS_BY_CODE_SERVICE
import lang.taxi.generators.openApi.BillingOpenApiSpec.DEBTORS_SERVICE
import lang.taxi.generators.openApi.BillingOpenApiSpec.FILE_NAME
import lang.taxi.generators.openApi.BillingOpenApiSpec.NAMESPACE
import org.junit.jupiter.api.Test

/**
 * Members are located as the [CompilationUnit] the generated objects carry: the file, the
 * element's text, and where it starts. These tests check the location by asking the document
 * which element starts there - the same lookup [OpenApiSourceAnnotator] does - and comparing
 * the JSON pointer, which is easier to read than a line and column.
 */
class OpenApiSourceMapTest {

   private val generated = TaxiGenerator().generateAsStrings(
      BillingOpenApiSpec.yaml,
      NAMESPACE,
      GeneratorOptions(sourceFileName = FILE_NAME)
   )
   private val sourceMap = generated.sourceMap
   private val document = OpenApiSourceDocument.parse(BillingOpenApiSpec.yaml, FILE_NAME)

   private fun locationOf(member: MemberRef): CompilationUnit {
      val location = sourceMap.locationOf(member)
      location.shouldNotBeNull()
      location.source.sourceName.shouldBe(FILE_NAME)
      location.source.language.shouldBe(SourceCodeLanguages.OAS)
      return location
   }

   /** The pointer of the element a member's location points at */
   private val CompilationUnit.path: String
      get() {
         val pointer = document.pointerAt(location)
         pointer.shouldNotBeNull()
         return pointer
      }

   @Test
   fun `a member's location carries the element's own text, as Avro's does`() {
      val debtorCode = locationOf(MemberRef.FieldRef(DEBTOR, "debtor_code"))
      debtorCode.source.content.shouldContain("\"type\":\"string\"")
      // The generated field carries the same compilation unit
      val debtorType = generated.sourceMap // the strings don't carry objects; the type mapper's Field does, checked via the document below
      document.pointerAt(debtorCode.location).shouldBe("#/components/schemas/Debtor/properties/debtor_code")
   }

   @Test
   fun `a component model and its properties are located under components`() {
      locationOf(MemberRef.TypeRef(DEBTOR)).path.shouldBe("#/components/schemas/Debtor")
      locationOf(MemberRef.FieldRef(DEBTOR, "debtor_code")).path
         .shouldBe("#/components/schemas/Debtor/properties/debtor_code")
      locationOf(MemberRef.FieldRef(DEBTOR, "balance")).path
         .shouldBe("#/components/schemas/Debtor/properties/balance")
      // A property that references another schema is still a property: the reference is
      // where the field is declared, even though its type is declared elsewhere
      locationOf(MemberRef.FieldRef(DEBTOR, "address")).path
         .shouldBe("#/components/schemas/Debtor/properties/address")
      locationOf(MemberRef.TypeRef("$NAMESPACE.Address")).path.shouldBe("#/components/schemas/Address")
   }

   @Test
   fun `services and operations are located under paths, with the path escaped as a pointer segment`() {
      locationOf(MemberRef.ServiceRef(DEBTORS_BY_CODE_SERVICE)).path.shouldBe("#/paths/~1debtors~1{debtorCode}")
      locationOf(MemberRef.OperationRef(DEBTORS_BY_CODE_SERVICE, "getDebtor")).path
         .shouldBe("#/paths/~1debtors~1{debtorCode}/get")
   }

   @Test
   fun `parameters are located at their schema, where they are declared in the document`() {
      // Declared in the operation. Its name has been made legal for taxi; the pointer hasn't
      locationOf(MemberRef.OperationParameterRef(DEBTORS_BY_CODE_SERVICE, "getDebtor", "include_archived")).path
         .shouldBe("#/paths/~1debtors~1{debtorCode}/get/parameters/0/schema")
      // Declared on the path item, and merged into the operation by the parser
      locationOf(MemberRef.OperationParameterRef(DEBTORS_BY_CODE_SERVICE, "getDebtor", "debtorCode")).path
         .shouldBe("#/paths/~1debtors~1{debtorCode}/parameters/0/schema")
      // Declared in components, and referenced from the operation
      locationOf(MemberRef.OperationParameterRef(DEBTORS_BY_CODE_SERVICE, "getDebtor", "region")).path
         .shouldBe("#/components/parameters/Region/schema")
   }

   @Test
   fun `a request body is located at the schema of its content, and is the parameter it becomes`() {
      val bodyPath = "#/paths/~1debtors/post/requestBody/content/application~1json/schema"
      locationOf(MemberRef.OperationParameterRef(DEBTORS_SERVICE, "createDebtor", "anonymousTypeCreateDebtorBody")).path
         .shouldBe(bodyPath)
      // The anonymous model the body became is located at the schema that produced it
      locationOf(MemberRef.TypeRef(CREATE_DEBTOR_BODY)).path.shouldBe(bodyPath)
      locationOf(MemberRef.FieldRef(CREATE_DEBTOR_BODY, "legal_name")).path.shouldBe("$bodyPath/properties/legal_name")
   }

   @Test
   fun `a return type is located at the schema of the successful response`() {
      locationOf(MemberRef.OperationReturnRef(DEBTORS_BY_CODE_SERVICE, "getDebtor")).path
         .shouldBe("#/paths/~1debtors~1{debtorCode}/get/responses/200/content/application~1json/schema")
      locationOf(MemberRef.OperationReturnRef(DEBTORS_SERVICE, "createDebtor")).path
         .shouldBe("#/paths/~1debtors/post/responses/201/content/text~1plain/schema")
   }

   @Test
   fun `the file-name maps are filled as before`() {
      sourceMap.getSourceFileNameForType(DEBTOR).shouldBe(listOf(FILE_NAME))
      sourceMap.getSourceFileName(DEBTORS_BY_CODE_SERVICE).shouldBe(listOf(FILE_NAME))
      sourceMap.containsService(DEBTORS_SERVICE).shouldBe(true)
   }

   @Test
   fun `every parameter of a spec that declares them by reference is located`() {
      // Spotify's spec declares nearly every parameter in components and references it
      val (_, spotify) = testFile("/openApiSpec/v3.0/spotify-openapi-v3.yaml")
      val generated = TaxiGenerator().generateAsStrings(spotify, NAMESPACE, GeneratorOptions(serviceBasePath = "http://spotify/", sourceFileName = "spotify.yaml"))
      val spotifyDocument = OpenApiSourceDocument.parse(spotify, "spotify.yaml")
      generated.messages.filter { it.message.contains("Couldn't find where parameter") }.shouldBeEmpty()
      val sourceMap = generated.sourceMap
      val parameterLocations = sourceMap.locations.filterKeys { it is MemberRef.OperationParameterRef }
      parameterLocations.values.map { spotifyDocument.pointerAt(it.location) }.shouldContain("#/components/parameters/PathAlbumId/schema")

      // Every parameter of every operation - request bodies included - has a location
      // Spotify's generated taxi has a compile error unrelated to parameters (a type inheriting
      // an enum), so read the services from the compiled document rather than requiring success
      val (_, compiled) = Compiler(generated.concatenatedSource).compileWithMessages()
      val parameters = compiled.services
         .flatMap { service -> service.operations.flatMap { operation -> operation.parameters } }
      parameterLocations.size.shouldBe(parameters.size)
   }
}
