package lang.taxi.cli.smoke

import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.paths.shouldBeADirectory
import io.kotest.matchers.paths.shouldExist
import io.kotest.matchers.paths.shouldNotExist
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

@SmokeTest("init")
class InitSmokeIT {

   @Test
   fun `creates a project from the options given, without prompting`(cli: TaxiCli) {
      val project = cli.project()
      cli.taxi("init", "--group", "demo", "--name", "hello-world", "--includeOrbital", "false", dir = project)
         .shouldSucceed()

      val taxiConf = project.resolve("taxi.conf").text()
      taxiConf.shouldContain("name: demo/hello-world")
      taxiConf.shouldContain("version: 0.1.0")
      taxiConf.shouldContain("sourceRoot: src/")
      project.resolve("src").shouldBeADirectory()
      // Where taxi keeps converted files and its log
      project.resolve(".gitignore").text().lines().shouldContain(".taxi/")
      project.resolve(".vscode/extensions.json").text().shouldContain("taxi-lang.taxi-language-server")
      project.resolve("workspace").shouldNotExist()
   }

   @Test
   fun `says what to do next`(cli: TaxiCli) {
      val project = cli.project()
      val result = cli.taxi("init", "--group", "demo", "--name", "hello-world", "--includeOrbital", "false", dir = project)
         .shouldSucceed()
      result.stdout.shouldContain("Created project demo/hello-world in $project")
      result.stdout.shouldContain("Next, put your .taxi files in src, and run 'taxi build'.")
   }

   @Test
   fun `accepts a relative project directory with an absolute source directory`(cli: TaxiCli) {
      val directory = cli.project()
      val sources = cli.directory.resolve("elsewhere/sources")
      val result = cli.taxi(
         "init", "-p", "sub", "--group", "demo", "--name", "hello-world", "--includeOrbital", "false", "--src", sources.toString(),
         dir = directory
      ).shouldSucceed()

      directory.resolve("sub/taxi.conf").text().shouldContain("name: demo/hello-world")
      sources.shouldBeADirectory()
      result.stdout.shouldContain("Created project demo/hello-world in ${directory.resolve("sub")}")
      result.stdout.shouldContain("Next, put your .taxi files in $sources, and run 'taxi build'.")
   }

   @Test
   fun `reads answers to its prompts from stdin`(cli: TaxiCli) {
      val project = cli.project()
      // group, name, version, source directory (default), include Orbital
      cli.taxi("init", dir = project, stdin = "demo\npiped\n2.0.0\n\nN\n").shouldSucceed()

      val taxiConf = project.resolve("taxi.conf").text()
      taxiConf.shouldContain("name: demo/piped")
      taxiConf.shouldContain("version: 2.0.0")
   }

   @Test
   fun `fails with a clear message when a required answer is missing and there's no stdin`(cli: TaxiCli) {
      val project = cli.project()
      val result = cli.taxi("init", dir = project).shouldFail(2)
      result.output.shouldContain("No value provided for 'Project group (eg., com.acme)' and stdin is not an interactive terminal. Pass it with --group")
      project.resolve("taxi.conf").shouldNotExist()
   }

   @Test
   fun `with Orbital config, creates a workspace with the project inside it`(cli: TaxiCli) {
      val directory = cli.project()
      cli.taxi("init", "--group", "demo", "--name", "hello-world", "--includeOrbital", "true", dir = directory)
         .shouldSucceed()

      directory.resolve("workspace/workspace.conf").text().shouldContain("path=\"projects/hello-world\"")
      val project = directory.resolve("workspace/projects/hello-world")
      val taxiConf = project.resolve("taxi.conf").text()
      taxiConf.shouldContain("name: demo/hello-world")
      taxiConf.shouldContain("\"com.orbitalhq/core\" : \"github:orbitalapi/orbital-core-taxi#")
      taxiConf.shouldContain("\"@orbital/config\" : \"orbital/config/*.conf\"")
      listOf("auth.conf", "connections.conf", "env.conf", "services.conf").forEach {
         project.resolve("orbital/config/$it").shouldExist()
      }
      project.resolve("orbital/nebula/stack.nebula.kts").shouldExist()
   }

   @Test
   @Tag(NETWORK)
   fun `a project created with Orbital config builds, fetching Orbital's taxonomy from GitHub`(cli: TaxiCli) {
      val directory = cli.project()
      cli.taxi("init", "--group", "demo", "--name", "hello-world", "--includeOrbital", "true", dir = directory)
         .shouldSucceed()

      cli.taxi("build", dir = directory.resolve("workspace/projects/hello-world"))
         .shouldSucceed()
         .output.shouldContain("Compilation succeeded")
   }
}
