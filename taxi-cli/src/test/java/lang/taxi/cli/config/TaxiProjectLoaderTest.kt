package lang.taxi.cli.config

import com.google.common.io.Resources
import com.winterbe.expekt.should
import lang.taxi.packages.TaxiProjectLoader
import org.junit.jupiter.api.Test
import java.nio.file.Paths


// Use a TaxiSourcesLoader instead
class TaxiProjectLoaderTest {

   @Test
   fun `when merging configs then both sets of settings are merged`() {
      val project = TaxiProjectLoader(
         Paths.get(Resources.getResource("samples/merging/folderA/taxi.conf").toURI()),
         searchPaths = emptyList()
      )
         .withConfigFileAt(Paths.get(Resources.getResource("samples/merging/folderB/taxi.conf").toURI()))
         .load()
      project.credentials.should.have.size(1)
      project.repositories.should.have.size(1)

      // Test deserialzation of repository properties
      project.publishToRepository!!.type.should.equal("taxihub")
      project.publishToRepository!!.url.should.equal("http://localhost:9022/")
   }

   @Test
   fun `additional sources are available`() {
      val project = TaxiProjectLoader(
         Paths.get(Resources.getResource("samples/otherSources/taxi.conf").toURI()),
         searchPaths = emptyList()
      )
         .load()
      project.additionalSources.should.not.be.empty

//      should.be.equal(mapOf("@orbital/pipelines" to Paths.get("pipelines/")))
   }
}
