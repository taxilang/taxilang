package lang.taxi.cli.smoke

import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test

/**
 * Finding and reading the project (taxi.conf), for the commands that need one.
 */
@SmokeTest
class ProjectFileSmokeIT {

   @Test
   fun `a command that needs a project fails outside one, saying where it looked`(cli: TaxiCli) {
      val emptyDirectory = cli.project()
      val result = cli.taxi("build", dir = emptyDirectory).shouldFail(1)
      result.stderr.shouldContain("The 'build' command needs a taxi project, but no taxi.conf was found in $emptyDirectory.")
      result.stderr.shouldContain("create a project with 'taxi init'")
   }

   @Test
   fun `a project directory that doesn't exist is reported`(cli: TaxiCli) {
      val missing = cli.directory.resolve("not-here")
      cli.taxi("build", "-p", missing.toString())
         .shouldFail(1)
         .stderr.shouldContain("The 'build' command needs a taxi project, but the directory $missing doesn't exist.")
   }

   @Test
   fun `the project directory can be given after the command`(cli: TaxiCli) {
      val project = cli.sample("references-std-lib")
      cli.taxi("build", "-p", project.toString(), dir = cli.project("elsewhere"))
         .shouldSucceed()
         .stdout.shouldContain("Compilation succeeded")
   }

   @Test
   fun `a taxi conf that can't be parsed is reported with the file and line`(cli: TaxiCli) {
      val project = cli.project { file("taxi.conf", "name: demo/broken\nversion: 0.1.0\nplugins: {\n  foo = ") }
      val result = cli.taxi("build", dir = project).shouldFail(1)
      result.stderr.shouldContain("Invalid project file ${project.resolve("taxi.conf")} (line 5): Expecting a value but got wrong token: end of file")
      result.output.shouldNotContain("Exception")
   }

   @Test
   fun `a taxi conf without a name says the name is missing`(cli: TaxiCli) {
      val project = cli.project { file("taxi.conf", "version: 0.1.0") }
      cli.taxi("build", dir = project)
         .shouldFail(1)
         .stderr.shouldContain("Invalid project file ${project.resolve("taxi.conf")}: the 'name' setting is missing, and is required.")
   }
}
