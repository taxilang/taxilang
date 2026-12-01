package lang.taxi.cli.smoke

import io.kotest.matchers.paths.shouldExist
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test

@SmokeTest("build")
class BuildSmokeIT {

   @Test
   fun `compiles a project`(cli: TaxiCli) {
      val project = cli.sample("references-std-lib")
      cli.taxi("build", dir = project)
         .shouldSucceed()
         .output.shouldContain("Compilation succeeded")
   }

   @Test
   fun `reports compilation errors with their location, and exits with 1`(cli: TaxiCli) {
      val project = cli.project {
         taxiConf(name = "demo/errors")
         file(
            "src/bad.taxi", """
            model Person {
              name : Name
              age : Int inherits Strng
            }
         """
         )
      }
      val result = cli.taxi("build", dir = project).shouldFail(1)
      result.output.shouldContain("bad.taxi(2,9) Name is not a defined type")
      result.output.shouldContain("bad.taxi(3,21) Strng is not a defined type")
      result.output.shouldContain("Failed to compile the taxi project")
   }

   @Test
   fun `generates Kotlin with the kotlin plugin`(cli: TaxiCli) {
      val project = cli.project {
         taxiConf(
            name = "demo/kotlin", more = """
            plugins: {
               taxi/kotlin: {
                  outputPath: "kotlin"
               }
            }
         """
         )
         file(
            "src/people.taxi", """
            namespace demo
            type PersonName inherits String
            model Person {
               name : PersonName
            }
         """
         )
      }
      cli.taxi("build", dir = project)
         .shouldSucceed()
         .output.shouldContain("Running generator @taxi/kotlin")

      project.resolve("dist/kotlin/demo/Person.kt").text().shouldContain("open class Person(")
      project.resolve("dist/kotlin/demo/PersonName.kt").shouldExist()
   }

   @Test
   fun `generates a Maven project with the kotlin plugin's maven settings`(cli: TaxiCli) {
      val project = cli.sample("maven")
      cli.taxi("build", dir = project).shouldSucceed()

      val pom = project.resolve("dist/pom.xml").text()
      pom.shouldContain("<artifactId>parent</artifactId>")
      pom.shouldContain("<url>https://newcorp.nexus.com</url>")
      // Read from the build info bundled with the CLI
      pom.shouldContain(Regex("<kotlin.version>\\d+\\.\\d+\\.\\d+</kotlin.version>"))
      project.resolve("dist/src/main/java/com/foo/Person.kt").text().shouldContain("Person")
   }

   @Test
   fun `generates an OpenAPI spec with the open-api plugin`(cli: TaxiCli) {
      val project = cli.sample("open-api")
      cli.taxi("build", dir = project)
         .shouldSucceed()
         .output.shouldContain("Generator @taxi/open-api generated 1 files")

      val spec = project.resolve("dist/open-api/PersonService.yaml").text()
      spec.shouldContain("title: PersonService")
      spec.shouldContain("/people/{id}:")
      spec.shouldContain("\$ref: \"#/components/schemas/Person\"")
   }
}
