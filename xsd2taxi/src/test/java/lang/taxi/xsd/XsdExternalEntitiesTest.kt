package lang.taxi.xsd

import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText

/**
 * An XSD is converted without reading other files through a DOCTYPE, which could otherwise put any file on the
 * machine into the generated Taxi.
 */
class XsdExternalEntitiesTest {
   @field:TempDir
   lateinit var folder: Path

   @Test
   fun `an external entity isn't read`() {
      val secret = folder.resolve("secret.txt").also { it.writeText("TOP-SECRET-CONTENT") }
      val xsd = """<?xml version="1.0"?>
<!DOCTYPE xs:schema [ <!ENTITY secret SYSTEM "${secret.toUri()}"> ]>
<xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema" targetNamespace="http://acme.com/x" xmlns="http://acme.com/x">
   <xs:simpleType name="Thing">
      <xs:annotation><xs:documentation>A thing &secret;</xs:documentation></xs:annotation>
      <xs:restriction base="xs:token">
         <xs:enumeration value="Big"/>
      </xs:restriction>
   </xs:simpleType>
</xs:schema>"""

      val taxi = try {
         TaxiGenerator().generateAsStrings(xsd.byteInputStream()).taxi.joinToString("\n")
      } catch (e: Exception) {
         e.toString()
      }

      taxi shouldNotContain "TOP-SECRET-CONTENT"
      taxi shouldContain "enum Thing"
   }
}
