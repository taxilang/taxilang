package lang.taxi.cli.smoke

import io.kotest.matchers.paths.shouldExist
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import kotlin.io.path.createDirectories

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
   fun `reports compilation errors as path, line and column, and exits with 1`(cli: TaxiCli) {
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
      result.stderr.shouldContain("src/bad.taxi:2:10: error: Name is not a defined type")
      result.stderr.shouldContain("src/bad.taxi:3:22: error: Strng is not a defined type")
      result.stderr.trim().lines().last().shouldBe("Build failed: 2 errors")
   }

   @Test
   fun `a source directory that doesn't exist fails the build, naming the directory and the setting`(cli: TaxiCli) {
      val project = cli.project { file("taxi.conf", "name: demo/missing\nversion: 0.1.0\nsourceRoot: srcs/") }
      val result = cli.taxi("build", dir = project).shouldFail(1)
      result.stderr.shouldContain("The source directory 'srcs/' doesn't exist (looked for ${project.resolve("srcs")}). It's set by sourceRoot in taxi.conf.")
      result.output.shouldNotContain("Compilation succeeded")
   }

   @Test
   fun `an empty source directory builds, with a warning`(cli: TaxiCli) {
      val project = cli.project { taxiConf(name = "demo/empty") }
      project.resolve("src").createDirectories()
      val result = cli.taxi("build", dir = project).shouldSucceed()
      result.stderr.shouldContain("No sources were found at")
      result.stdout.shouldContain("Compilation succeeded")
   }

   @Test
   fun `compiles a project whose only sources are RDF files`(cli: TaxiCli) {
      val project = cli.project {
         file(
            "taxi.conf", """
            name: demo/ontology
            version: 0.1.0
            additionalSources: { "@taxi/rdf" = "rdf/*.ttl" }
         """
         )
         file(
            "rdf/fi.ttl", """
            @prefix fi:   <https://ontology.acme.example/fi/> .
            @prefix owl:  <http://www.w3.org/2002/07/owl#> .
            @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
            @prefix xsd:  <http://www.w3.org/2001/XMLSchema#> .
            fi:Bond a owl:Class .
            fi:hasIsin a owl:DatatypeProperty ; rdfs:range xsd:string ; rdfs:domain fi:Bond .
         """
         )
      }
      val result = cli.taxi("build", dir = project).shouldSucceed()
      result.stdout.shouldContain("Compilation succeeded")
      result.output.shouldNotContain("No sources were found")
   }

   @Test
   fun `a plugin setting the plugin doesn't have is warned about`(cli: TaxiCli) {
      val project = cli.project {
         taxiConf(
            name = "demo/kotlin", more = """
            plugins: {
               taxi/kotlin: {
                  outputPth: "kotlin"
               }
            }
         """
         )
         file("src/people.taxi", "type PersonName inherits String")
      }
      cli.taxi("build", dir = project)
         .shouldSucceed()
         .stderr.shouldContain("Plugin @taxi/kotlin has no setting called 'outputPth', so it's ignored. Its settings are: ")
   }

   @Test
   fun `a dependency that can't be found fails the build without a stack trace`(cli: TaxiCli) {
      val project = cli.project {
         taxiConf(
            name = "demo/app", more = """
            dependencies: {
               demo/not-installed: 0.1.0
            }
         """
         )
         file("src/app.taxi", "type CustomerId inherits String")
      }
      val result = cli.taxi("build", dir = project).shouldFail(1)
      result.stderr.shouldContain("demo/not-installed/0.1.0 was not found in")
      result.stderr.shouldContain("Build failed: couldn't fetch the dependencies of demo/app/0.1.0.")
      result.output.shouldNotContain("\tat ")
      result.output.shouldNotContain("Failed to execute CommandLineRunner")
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
