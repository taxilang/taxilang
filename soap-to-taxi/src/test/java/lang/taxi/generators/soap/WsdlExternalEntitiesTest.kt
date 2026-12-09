package lang.taxi.generators.soap

import com.google.common.io.Resources
import io.kotest.matchers.string.shouldContain
import lang.taxi.generators.SchemaWriter
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText

/**
 * A WSDL's types are read without reading other files or URLs through a DOCTYPE.
 */
class WsdlExternalEntitiesTest {
   @field:TempDir
   lateinit var folder: Path

   @Test
   fun `the types are read without an external entity`() {
      // Reading it would fail
      val missing = folder.resolve("missing.txt")
      val wsdl = folder.resolve("service.wsdl")
      wsdl.writeText(Resources.getResource("TrimmedCountryInfoServiceSpec.wsdl").readText()
         .replaceFirst("?>", "?>\n<!DOCTYPE definitions [ <!ENTITY secret SYSTEM \"${missing.toUri()}\"> ]>")
         .replaceFirst(
            "<xs:complexType name=\"tCountryInfo\">",
            "<xs:simpleType name=\"Size\"><xs:annotation><xs:documentation>A size &secret;</xs:documentation></xs:annotation><xs:restriction base=\"xs:token\"><xs:enumeration value=\"Big\"/></xs:restriction></xs:simpleType><xs:complexType name=\"tCountryInfo\">"
         ))

      val taxi = SchemaWriter().generateSchemas(listOf(SoapTypeMapper().parseTypes(wsdl.toUri().toURL()).first)).joinToString("\n")

      taxi shouldContain "enum Size"
   }
}
