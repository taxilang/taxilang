package lang.taxi.cli.smoke

import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.paths.shouldExist
import io.kotest.matchers.string.shouldContain
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.PersonIdent
import org.junit.jupiter.api.Test
import java.nio.file.Path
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
      entries(zip).shouldContainAll("taxi.conf", "src/a.taxi")
   }

   @Test
   fun `a project in git carries every file git tracks, and nothing else`(cli: TaxiCli) {
      val project = cli.project {
         taxiConf(name = "demo/pub")
         file("src/a.taxi", "type Foo inherits String")
         file("README.md", "# Pub")
         file("ontology/pub.ttl", "@prefix ex: <http://example.com/> .")
         file(".gitignore", "secrets.env\n")
      }
      val person = PersonIdent("Smoke Test", "smoke@example.com")
      Git.init().setDirectory(project.toFile()).setInitialBranch("main").call().use { git ->
         git.add().addFilepattern(".").call()
         git.commit().setMessage("Version 0.1.0").setAuthor(person).setCommitter(person).setSign(false).call()
      }
      project.resolve("secrets.env").toFile().writeText("TOKEN=abc")
      project.resolve("notes.txt").toFile().writeText("not added to git")

      cli.taxi("package", dir = project).shouldSucceed()

      entries(project.resolve("pub-0.1.0.taxi.zip")).shouldContainExactlyInAnyOrder(
         "taxi.conf", "src/a.taxi", "README.md", "ontology/pub.ttl", ".gitignore"
      )
   }

   private fun entries(zip: Path): List<String> =
      ZipFile(zip.toFile()).use { file -> file.entries().toList().map { it.name } }
}
