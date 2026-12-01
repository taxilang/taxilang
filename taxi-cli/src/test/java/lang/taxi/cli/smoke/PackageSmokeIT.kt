package lang.taxi.cli.smoke

import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.paths.shouldExist
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.util.zip.ZipFile

@SmokeTest("package")
class PackageSmokeIT {

   @Test
   fun `zips the project into the project directory`(cli: TaxiCli) {
      val project = cli.project {
         taxiConf(name = "demo/pub")
         file("src/a.taxi", "type Foo inherits String")
      }
      cli.taxi("package", dir = project)
         .shouldSucceed()
         .output.shouldContain("Project package created at")

      val zip = project.resolve("pub-0.1.0.taxi.zip")
      zip.shouldExist()
      val entries = ZipFile(zip.toFile()).use { file -> file.entries().toList().map { it.name } }
      entries.shouldContainAll("taxi.conf", "src/a.taxi")
   }
}
