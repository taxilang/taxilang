package lang.taxi.cli.plugins.internal

import com.google.common.io.Resources
import com.winterbe.expekt.should
import io.kotest.matchers.shouldBe
import org.apache.commons.io.FileUtils
import org.apache.maven.model.Model
import org.apache.maven.model.io.xpp3.MavenXpp3Reader
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.boot.info.BuildProperties
import java.io.File
import java.io.FileReader
import java.nio.file.Path
import java.util.*

class MavenPomProjectTest {

   @TempDir
   @JvmField
   var folder: File? = null

   private fun copyProject(path: String) {
      folder!!.deployProject(path)
   }

   @Test
   fun generateMavenProject() {
      copyProject("samples/maven")
      executeBuild(folder!!.toPath(), listOf(KotlinPlugin(BuildProperties(Properties()))))

      val model = loadMavenModel()

      model.repositories.should.have.size(3)
      val internalRepo = model.repositories.first { it.id == "internal-repo" }
      internalRepo.releases.isEnabled.should.be.`true`
      internalRepo.snapshots.isEnabled.should.be.`true`
      internalRepo.url.should.equal("https://newcorp.nexus.com")

      model.distributionManagement.repository.id.should.equal("some-internal-repo")
      model.distributionManagement.repository.url.should.equal("https://our-internal-repo")

      assert(this.folder!!.exists())
      assert(folder!!.list().contains("taxi.conf"))
      assert(folder!!.list().contains("src"))
      assert(folder!!.list().contains("dist"))
      assert(File(folder!!.absolutePath, "dist").list().contains("pom.xml"))
   }


   @Test
   fun usesFixedTaxiVersion() {
      copyProject("samples/maven-fixed-version")
      executeBuild(folder!!.toPath(), listOf(KotlinPlugin(BuildProperties(Properties()))))
      val model = loadMavenModel()

      val taxiDependency = model.dependencies.first { it.groupId == "org.taxilang" }
      taxiDependency.version.should.equal("\${taxi.version}")
      model.properties.getProperty("taxi.version").should.equal("0.5.0")
   }

   // ORB-1249: the generated pom must compile against taxi-annotations, which is built with the
   // repo's kotlin.version - so the default has to be the version taxi-cli was built with, not a literal.
   @Test
   fun `defaults kotlin version to the version recorded by the build`() {
      copyProject("samples/maven-minimal")
      val buildProperties = BuildProperties(Properties().apply {
         setProperty(KotlinPlugin.KOTLIN_VERSION_BUILD_PROPERTY, "9.8.7")
      })
      executeBuild(folder!!.toPath(), listOf(KotlinPlugin(buildProperties)))
      val model = loadMavenModel()

      model.properties.getProperty("kotlin.version").shouldBe("9.8.7")
      model.dependencies.first { it.artifactId == "kotlin-stdlib" }.version.shouldBe("\${kotlin.version}")
      model.build.plugins.first { it.artifactId == "kotlin-maven-plugin" }.version.shouldBe("\${kotlin.version}")
   }

   @Test
   fun `falls back to the kotlin stdlib on the classpath when there is no build info`() {
      copyProject("samples/maven-minimal")
      executeBuild(folder!!.toPath(), listOf(KotlinPlugin(BuildProperties(Properties()))))
      val model = loadMavenModel()

      model.properties.getProperty("kotlin.version").shouldBe(KotlinVersion.CURRENT.toString())
   }

   @Test
   fun `an explicit kotlinVersion in taxi conf wins over the build default`() {
      copyProject("samples/maven-fixed-kotlin-version")
      val buildProperties = BuildProperties(Properties().apply {
         setProperty(KotlinPlugin.KOTLIN_VERSION_BUILD_PROPERTY, "9.8.7")
      })
      val plugin = KotlinPlugin(buildProperties)
      executeBuild(folder!!.toPath(), listOf(plugin))
      val model = loadMavenModel()

      model.properties.getProperty("kotlin.version").shouldBe("1.9.25")
      plugin.kotlinLanguageVersion.shouldBe("1.9")
   }

   @Test
   fun `uses defaults when not provided`() {
      copyProject("samples/maven-minimal")
      executeBuild(folder!!.toPath(), listOf(KotlinPlugin(BuildProperties(Properties()))))
      val model = loadMavenModel()
      model.groupId.shouldBe("org.taxi")
      model.artifactId.shouldBe("maven-sample")
      model.version.shouldBe("0.3.0")
   }

   private fun loadMavenModel(): Model {
      val pom = File(folder!!.absolutePath, "dist/pom.xml")
      val mvnReader = MavenXpp3Reader()
      val reader = FileReader(pom)
      var model = Model()
      model = mvnReader.read(reader)
      model.pomFile = pom
      return model
   }


}


fun File.deployProject(path: String) {
   val testProject = File(Resources.getResource(path).toURI())
   FileUtils.copyDirectory(testProject, this)
}

fun Path.deployProject(path: String) =
   this.toFile().deployProject(path)
