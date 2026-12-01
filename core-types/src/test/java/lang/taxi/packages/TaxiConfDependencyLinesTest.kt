package lang.taxi.packages

import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText

class TaxiConfDependencyLinesTest {
   @field:TempDir
   lateinit var folder: Path

   @Test
   fun `finds the line of each dependency`() {
      val taxiConf = folder.resolve("taxi.conf")
      taxiConf.writeText(
         """name: acme/orders
version: 1.0.0
dependencies: {
   "acme/common": "1.0.0"
   // A comment
   "org.test/base": "0.3.0",
   acme/git: "github:acme/git#main"
}
"""
      )

      TaxiConfDependencyLines.read(taxiConf).shouldBe(
         mapOf(
            "acme/common" to 4,
            "org.test/base" to 6,
            "acme/git" to 7
         )
      )
   }

   @Test
   fun `a dependency declared in an included file has no line`() {
      folder.resolve("shared.conf").writeText(
         """


dependencies: { "acme/shared": "1.0.0" }
"""
      )
      val taxiConf = folder.resolve("taxi.conf")
      taxiConf.writeText(
         """name: acme/orders
include "shared.conf"
dependencies: { "acme/common": "1.0.0" }
"""
      )

      TaxiConfDependencyLines.read(taxiConf).shouldBe(mapOf("acme/common" to 3))
   }

   @Test
   fun `is empty when there are no dependencies`() {
      val taxiConf = folder.resolve("taxi.conf")
      taxiConf.writeText("name: acme/orders\nversion: 1.0.0\n")

      TaxiConfDependencyLines.read(taxiConf).shouldBeEmpty()
   }

   @Test
   fun `is empty when the file cannot be parsed`() {
      val taxiConf = folder.resolve("taxi.conf")
      taxiConf.writeText("dependencies: [")

      TaxiConfDependencyLines.read(taxiConf).shouldBeEmpty()
   }
}
