package lang.taxi.generators.soap

import com.google.common.io.Resources
import com.winterbe.expekt.should
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import lang.taxi.types.Modifier
import lang.taxi.types.UnresolvedImportedType
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URL
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.createFile

class SoapToTaxiGeneratorTest {

   @TempDir
   @JvmField
   var folder: Path? = null


   @Test
   fun `generate from wsdl`() {
      val wsdl = deployToTempDir(Resources.getResource("CountryInfoServiceSpec.wsdl"))
      val generator = TaxiGenerator()
      println("Using URL at ${wsdl.toExternalForm()}")
      val taxi = generator.generateTaxiDocument(wsdl)
      // Includes the built-in stdlib types, such as taxi.stdlib.Format and taxi.stdlib.UncheckedContract
      taxi.types.should.have.size(173)
      taxi.services.should.have.size(1)
      taxi.services.single().operations.should.have.size(21)
   }

   @Test
   fun `return types from services are correct`() {
      val wsdl = deployToTempDir(Resources.getResource("CountryInfoServiceSpec.wsdl"))
      val taxi = TaxiGenerator().generateTaxiDocument(wsdl)
      val service = taxi.service("org.oorsprong.CountryInfoService")
      val operation = service.operation("CountryName")
      // Note that the return type is NOT the wrapper type (in this case, CountryNameResponse),
      // which is just SOAP envelope stuff -- it's the actual thing inside.
      operation.returnType.qualifiedName.shouldBe("org.oorsprong.countrynameresponse.CountryNameResult")
      operation.returnType.isScalar.shouldBeTrue()
   }

   /**
    * This test ensures that SOAP responses which are scalar get correctly unwrapped from the envelope
    * types, when the response type is an imported name.
    *
    * Note that SOAP clients unwrap envelope responses when that envelope contains a single scalar value.
    * The value returned out of the client isn't the envelope, but the scalar value from inside.
    *
    * The implementation needs to consider this - but the approach is different
    * when we're using an imported type, as we're not responsible for generating the actual
    * type - it's imported from elsewhere in the schema
    *
    */
   @Test
   fun `return types from services are correct when they are using an assigned taxi name`() {
      val wsdl = deployToTempDir(Resources.getResource("AnnotatedCountryInfoServiceSpec.wsdl"))
      val taxi = TaxiGenerator().generateTaxiDocument(wsdl)
      val service = taxi.service("org.oorsprong.CountryInfoService")
      val operation = service.operation("CountryName")
      // Note that the return type is NOT the wrapper type (in this case, CountryNameResponse),
      // which is just SOAP envelope stuff -- it's the actual thing inside.
      operation.returnType.qualifiedName.shouldBe("com.orbitalhq.CountryName")
      // We can't assert that the type is scalar here, as it's not actually defined
      // in this schema.
      operation.returnType.shouldBeInstanceOf<UnresolvedImportedType>()
   }

   @Test
   fun `input parameter types are declared as closed parameter types`() {
      val wsdl = deployToTempDir(Resources.getResource("CountryInfoServiceSpec.wsdl"))
      val taxi = TaxiGenerator().generateTaxiDocument(wsdl)

      // The request wrapper is used to construct requests, so must be a parameter type.
      // It's also a model generated from the XSD, so must remain closed (matching the OpenAPI
      // generator, which declares such types as `closed parameter`).
      val inputType = taxi.objectType("org.oorsprong.CountryName")
      inputType.modifiers.shouldContainAll(Modifier.PARAMETER_TYPE, Modifier.CLOSED)

      // A response-only model must remain closed, and must NOT be a parameter type.
      val responseModel = taxi.objectType("org.oorsprong.tCountryInfo")
      responseModel.modifiers.shouldContainAll(Modifier.CLOSED)
      responseModel.modifiers.shouldNotContain(Modifier.PARAMETER_TYPE)
   }

   @Test
   fun `parameter modifier is pushed down into nested request models`() {
      val wsdl = deployToTempDir(Resources.getResource("NestedRequestServiceSpec.wsdl"))
      val taxi = TaxiGenerator().generateTaxiDocument(wsdl)

      // The request wrapper is a closed parameter type
      taxi.objectType("org.oorsprong.SaveCountryInfo").modifiers
         .shouldContainAll(Modifier.PARAMETER_TYPE, Modifier.CLOSED)

      // The field's semantic subtype (Country inherits tCountryInfo) is also a parameter type,
      // so it can be constructed when building the request.
      taxi.objectType("org.oorsprong.savecountryinfo.Country").modifiers
         .shouldContain(Modifier.PARAMETER_TYPE)

      // tCountryInfo is used both as a nested request field (via the Country subtype) AND as a
      // response type, so it accumulates both modifiers - it's a closed parameter model.
      taxi.objectType("org.oorsprong.tCountryInfo").modifiers
         .shouldContainAll(Modifier.PARAMETER_TYPE, Modifier.CLOSED)

      // The modifier is pushed down recursively into models nested inside nested models.
      taxi.objectType("org.oorsprong.tAddress").modifiers
         .shouldContainAll(Modifier.PARAMETER_TYPE, Modifier.CLOSED)
   }

   @Test
   fun `scalar semantic subtypes are not marked as parameter types`() {
      val wsdl = deployToTempDir(Resources.getResource("TrimmedCountryInfoServiceSpec.wsdl"))
      val taxi = TaxiGenerator().generateTaxiDocument(wsdl)

      // FullCountryInfo's request field carries a taxi:createsType, producing a scalar
      // semantic subtype (com.test.IsoCountryCode inherits String). Scalar subtypes must not
      // be declared as parameter types - matching the OpenAPI generator.
      val scalarSubtype = taxi.objectType("com.test.IsoCountryCode")
      scalarSubtype.modifiers.shouldNotContain(Modifier.PARAMETER_TYPE)
   }

   @Test
   fun `every complex-type model is closed, at any nesting depth`() {
      // The closed modifier is applied uniformly to every complex type at XSD generation time
      // (unlike the parameter modifier, which is applied contextually to request types). This
      // guards against a regression where closed becomes top-level only.
      val wsdl = deployToTempDir(Resources.getResource("NestedRequestServiceSpec.wsdl"))
      val taxi = TaxiGenerator().generateTaxiDocument(wsdl)

      val nonClosedModels = taxi.types
         .filterIsInstance<lang.taxi.types.ObjectType>()
         .filter { it.definition != null && it.fields.isNotEmpty() }
         .filterNot { it.modifiers.contains(Modifier.CLOSED) }
         .map { it.qualifiedName }

      nonClosedModels.shouldBe(emptyList())
   }

   private fun deployToTempDir(resource: URL): URL {
      val file = folder!!.resolve("spec.wsdl")
      file.createFile()
      Resources.copy(resource, file.toFile().outputStream())
      return file.toUri().toURL()
   }

   @Test
   fun `wsdl source is attached to the service`() {
      val wsdl = deployToTempDir(Resources.getResource("TrimmedCountryInfoServiceSpec.wsdl"))
      val generator = TaxiGenerator()
      val taxi = generator.generateTaxiDocument(wsdl)

      val service = taxi.services.single()
      val compilationUnit = service.compilationUnits.single { unit -> unit.source.language == SoapLanguage.WSDL }
      compilationUnit.source.content.should.equal(wsdl.readText())
   }

}
