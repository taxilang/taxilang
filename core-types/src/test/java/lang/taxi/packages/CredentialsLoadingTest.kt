package lang.taxi.packages

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText

class CredentialsLoadingTest {
   @field:TempDir
   lateinit var folder: Path

   @Test
   fun `an entry's token is read, and left out of the project's toString`() {
      val taxiConf = folder.resolve("taxi.conf")
      taxiConf.writeText(
         """
         name: acme/orders
         version: 1.0.0
         credentials: [
            { repositoryName: "taxihub", token: "thp_secret" }
         ]
         """.trimIndent()
      )
      val project = TaxiProjectLoader(taxiConf, searchPaths = emptyList()).load()
      project.credentials.shouldContainExactly(Credentials("taxihub", "thp_secret"))
      project.toString().shouldNotContain("thp_secret")
   }
}
