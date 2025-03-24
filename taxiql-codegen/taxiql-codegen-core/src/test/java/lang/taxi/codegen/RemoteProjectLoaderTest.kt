package lang.taxi.codegen

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.KotlinModule
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.google.common.io.Resources
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.core.spec.style.StringSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import lang.taxi.errors
import lang.taxi.packages.TaxiPackageLoader
import lang.taxi.packages.TaxiSourcesLoader
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.http4k.client.ApacheClient
import org.http4k.core.Request
import org.http4k.core.Response
import org.http4k.core.Status
import java.net.URI
import java.net.URL
import kotlin.io.path.toPath

class RemoteProjectLoaderTest :  DescribeSpec({
    val mapper = jacksonObjectMapper()

    val tempDir = tempdir()

   describe("Remote project loader") {
      it("should calculate remote correctly") {
         RemoteProjectLoader.buildDownloadUrl("https://orbitalhq.cloud")
            .toString().shouldBe("https://orbitalhq.cloud${RemoteProjectLoader.DEFAULT_API_PATH}")

         RemoteProjectLoader.buildDownloadUrl("https://orbitalhq.cloud/")
            .toString().shouldBe("https://orbitalhq.cloud${RemoteProjectLoader.DEFAULT_API_PATH}")

         RemoteProjectLoader.buildDownloadUrl("https://orbitalhq.cloud/api/foo/bar")
            .toString().shouldBe("https://orbitalhq.cloud/api/foo/bar")
      }
   }
   it("should correctly saved fetched packages to disk, then use cache") {
      val taxiPackageSources = TaxiSourcesLoader.loadPackage(Resources.getResource("simple-test-project").toURI().toPath())
         .toSummary()
      val responseJson = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(listOf(taxiPackageSources))
      val server = MockWebServer()
      server.enqueue(MockResponse().setBody(responseJson).setHeader("Content-Type", "application/json")
         .setHeader("ETag", "foo"))

      server.enqueue(MockResponse().setResponseCode(304))
      server.start()

      val baseUrl = server.url("/taxi-packages").toUri()
      val loader = RemoteProjectLoader()
      val (errors, taxiDoc) = loader.loadRemoteTaxi(baseUrl, tempDir.absolutePath)
      errors.errors().shouldBeEmpty()
      taxiDoc.containsType("com.films.FilmName").shouldBeTrue()

      // Now load it again... triggers the 302, should load from local disk cache
      val (errors2, taxiDoc2) = loader.loadRemoteTaxi(baseUrl, tempDir.absolutePath)
      errors2.errors().shouldBeEmpty()
      taxiDoc2.containsType("com.films.FilmName").shouldBeTrue()

      // Finally, load again, but this time return another project.
      val otherSources = TaxiSourcesLoader.loadPackage(Resources.getResource("another-test-project").toURI().toPath())
         .toSummary()
      val responseJson2 = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(listOf(otherSources))
      server.enqueue(MockResponse().setBody(responseJson2).setHeader("Content-Type", "application/json")
         .setHeader("ETag", "foo2"))

      // Now load it again... triggers the 302, should load from local disk cache
      val (errors3, taxiDoc3) = loader.loadRemoteTaxi(baseUrl, tempDir.absolutePath)
      errors3.errors().shouldBeEmpty()
      // This was part of the original project - should now be deleted
      taxiDoc3.containsType("com.films.FilmName").shouldBeFalse()
      taxiDoc3.containsType("com.films.Title").shouldBeTrue()

   }

 })
