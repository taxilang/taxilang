package lang.taxi.cli.smoke

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.paths.shouldExist
import io.kotest.matchers.paths.shouldNotExist
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.writeText

@SmokeTest("build")
class BuildSmokeIT {

   @Test
   fun `compiles a project`(cli: TaxiCli) {
      val project = cli.sample("references-std-lib")
      val result = cli.taxi("build", dir = project).shouldSucceed()
      result.output.shouldContain("Compilation succeeded")
      // Most projects have no generators, so there's nothing to say about them
      result.output.shouldNotContain("generated")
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
      RdfAnnotationsPackage.installFor(cli)
      val project = cli.project {
         file(
            "taxi.conf", """
            name: demo/ontology
            version: 0.1.0
            additionalSources: { "@taxi/rdf" = "rdf/*.ttl" }
            ${RdfAnnotationsPackage.DEPENDENCY}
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
   fun `compiles RDF XML and N-Triples files`(cli: TaxiCli) {
      // Each format is read by a different parser, found at runtime with a ServiceLoader
      RdfAnnotationsPackage.installFor(cli)
      val project = cli.project {
         file(
            "taxi.conf", """
            name: demo/ontology
            version: 0.1.0
            additionalSources: { "@taxi/rdf" = "rdf/*.{rdf,nt}" }
            ${RdfAnnotationsPackage.DEPENDENCY}
         """
         )
         file(
            "rdf/fi.rdf", """
            <?xml version="1.0"?>
            <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#" xmlns:owl="http://www.w3.org/2002/07/owl#">
              <owl:Class rdf:about="https://ontology.acme.example/fi/Bond"/>
            </rdf:RDF>
         """
         )
         file(
            "rdf/more.nt",
            "<https://ontology.acme.example/fi/Loan> <http://www.w3.org/1999/02/22-rdf-syntax-ns#type> <http://www.w3.org/2002/07/owl#Class> ."
         )
      }
      cli.taxi("build", dir = project).shouldSucceed().stdout.shouldContain("Compilation succeeded")
      val lock = project.resolve("rdf/ontology-import.lock.json").text()
      lock.shouldContain("\"name\" : \"ontology.fi.Bond\"")
      lock.shouldContain("\"name\" : \"ontology.fi.Loan\"")
   }

   @Test
   fun `writes the names given to RDF terms to the lock file in the RDF directory`(cli: TaxiCli) {
      val project = rdfProject(cli, "fi:Bond a owl:Class .\nfi:hasIsin a owl:DatatypeProperty ; rdfs:range xsd:string ; rdfs:domain fi:Bond .")
      cli.taxi("build", dir = project).shouldSucceed()

      val lock = project.resolve("rdf/ontology-import.lock.json")
      lock.shouldExist()
      lock.text().shouldContain("\"name\" : \"acme.fi.Isin\"")
   }

   @Test
   fun `writes the lock file only when the names change, saying so`(cli: TaxiCli) {
      val project = rdfProject(cli, "fi:Bond a owl:Class .")
      cli.taxi("build", dir = project).shouldSucceed().output.shouldContain("Wrote rdf/ontology-import.lock.json")
      cli.taxi("build", dir = project).shouldSucceed().output.shouldNotContain("Wrote rdf/ontology-import.lock.json")
   }

   @Test
   fun `doesn't write the lock file when the project doesn't compile`(cli: TaxiCli) {
      val project = rdfProject(cli, "fi:Bond a owl:Class .")
      project.resolve("taxi.conf").writeText(project.resolve("taxi.conf").text() + "sourceRoot: src/\n")
      project.resolve("src").createDirectories()
      project.resolve("src/bad.taxi").writeText("model Holding { bond : Strng }")
      cli.taxi("build", dir = project).shouldFail(1)
      project.resolve("rdf/ontology-import.lock.json").shouldNotExist()
   }

   @Test
   fun `a profile that can't be read fails the build with one message`(cli: TaxiCli) {
      val project = rdfProject(cli, "fi:Bond a owl:Class .")
      project.resolve("rdf/ontology-import.conf").writeText("namespaces { broken")
      val result = cli.taxi("build", dir = project).shouldFail(1)
      // Reported by the RDF converter, which is given the file as it is
      result.stderr.shouldContain(Regex("rdf/ontology-import.conf:\\d+:\\d+: error: Can't read the import profile"))
      result.stderr.split("Can't read").size.shouldBe(2)
      result.stderr.trim().lines().last().shouldBe("Build failed: 1 error")
      result.stderr.shouldNotContain("--debug")
   }

   @Test
   fun `a profile can read environment variables and include other files`(cli: TaxiCli) {
      // Publishing refuses both, as a published package must be self-contained
      val project = rdfProject(cli, "fi:Bond a owl:Class .")
      val namespaces = project.resolve("rdf/namespaces.conf")
      namespaces.writeText(PROFILE)
      project.resolve("rdf/ontology-import.conf").writeText("include file(\"$namespaces\")\nunstatedCardinality: \${SMOKE_CARDINALITY}")
      cli.taxi("build", dir = project, env = mapOf("SMOKE_CARDINALITY" to "optional")).shouldSucceed()
   }

   @Test
   fun `fails when the RDF files remove a name the lock file records, unless the profile allows it`(cli: TaxiCli) {
      val project = rdfProject(cli, "fi:Bond a owl:Class .\nfi:Loan a owl:Class .")
      cli.taxi("build", dir = project).shouldSucceed()
      val lockBefore = project.resolve("rdf/ontology-import.lock.json").text()

      project.resolve("rdf/fi.ttl").writeText(PREFIXES + "fi:Bond a owl:Class .")
      val result = cli.taxi("build", dir = project).shouldFail(1)
      result.stderr.shouldContain("rdf/ontology-import.lock.json:1:1: error: The RDF files change names that rdf/ontology-import.lock.json records")
      result.stderr.shouldContain("REMOVED https://ontology.acme.example/fi/Loan acme.fi.Loan")
      result.stderr.shouldContain("set allowBreakingChanges: true in rdf/ontology-import.conf")
      project.resolve("rdf/ontology-import.lock.json").text().shouldBe(lockBefore)

      project.resolve("rdf/ontology-import.conf").writeText(PROFILE + "\nallowBreakingChanges: true")
      cli.taxi("build", dir = project).shouldSucceed()
      project.resolve("rdf/ontology-import.lock.json").text().shouldNotContain("acme.fi.Loan")
   }

   @Test
   fun `fails when every RDF file is deleted while the lock file records names, unless the profile allows it`(cli: TaxiCli) {
      val project = rdfProject(cli, "fi:Bond a owl:Class .\nfi:Loan a owl:Class .")
      project.resolve("src").createDirectories()
      project.resolve("src/own.taxi").writeText("type Note inherits String")
      cli.taxi("build", dir = project).shouldSucceed()
      val lockBefore = project.resolve("rdf/ontology-import.lock.json").text()

      project.resolve("rdf/fi.ttl").deleteExisting()
      val result = cli.taxi("build", dir = project).shouldFail(1)
      result.stderr.shouldContain("REMOVED https://ontology.acme.example/fi/Bond acme.fi.Bond")
      result.stderr.shouldContain("REMOVED https://ontology.acme.example/fi/Loan acme.fi.Loan")
      project.resolve("rdf/ontology-import.lock.json").text().shouldBe(lockBefore)

      project.resolve("rdf/ontology-import.conf").writeText(PROFILE + "\nallowBreakingChanges: true")
      cli.taxi("build", dir = project).shouldSucceed()
      project.resolve("rdf/ontology-import.lock.json").text().shouldNotContain("acme.fi.")
   }

   @Test
   fun `keeps the lock file in the RDF directory when files are added in another directory`(cli: TaxiCli) {
      RdfAnnotationsPackage.installFor(cli)
      val project = cli.project {
         file(
            "taxi.conf", """
            name: demo/ontology
            version: 0.1.0
            additionalSources: { "@taxi/rdf" = "rdf/**/*.ttl" }
            ${RdfAnnotationsPackage.DEPENDENCY}
         """
         )
         file("rdf/fi/fi.ttl", PREFIXES + "fi:Bond a owl:Class .")
      }
      cli.taxi("build", dir = project).shouldSucceed()
      project.resolve("rdf/ontology-import.lock.json").shouldExist()

      project.resolve("rdf/party").createDirectories()
      project.resolve("rdf/party/party.ttl").writeText(PREFIXES + "fi:Loan a owl:Class .")
      cli.taxi("build", dir = project).shouldSucceed()
      project.resolve("rdf/fi/ontology-import.lock.json").shouldNotExist()
      project.resolve("rdf/ontology-import.lock.json").text().shouldContain("Loan")
      project.resolve("rdf").listDirectoryEntries("*.tmp").shouldBeEmpty()
   }

   @Test
   fun `warns about each RDF term that needs a decision`(cli: TaxiCli) {
      val project = rdfProject(cli, "fi:Bond a owl:Class .\nfi:hasParty a owl:ObjectProperty .\nfi:hasCode a owl:DatatypeProperty .")
      val result = cli.taxi("build", dir = project).shouldSucceed()
      result.stderr.shouldContain("rdf/ontology-import.conf:1:1: warning: DOMAIN_MISSING: An object property with no usable domain")
      result.stderr.shouldContain("https://ontology.acme.example/fi/hasParty")
      result.stderr.shouldContain("rdf/ontology-import.conf:1:1: warning: RANGE_MISSING: ")
      result.stderr.shouldContain("https://ontology.acme.example/fi/hasCode")
      // DOMAIN_MISSING already says no concept takes part in hasParty, so the compiler's warning isn't shown too
      result.stderr.shouldNotContain("No concept takes part in relationship")
      result.stdout.shouldContain("Compilation succeeded with 2 warnings\n")
   }

   @Test
   fun `shows a dependency's errors, but not its warnings`(cli: TaxiCli) {
      val library = cli.project("lib") {
         taxiConf(name = "demo/lib")
         file(
            "src/lib.taxi", """
            namespace demo.lib
            type CustomerId inherits String
            concept Issuer { CustomerId }
            relationship isIssuedBy -> Issuer[]
         """
         )
      }
      cli.taxi("install", dir = library).shouldSucceed()
         .output.shouldContain("No concept takes part in relationship isIssuedBy")
      val app = cli.project("app") {
         taxiConf(name = "demo/app", more = "dependencies: { demo/lib: 0.1.0 }")
         file("src/app.taxi", "import demo.lib.CustomerId\nmodel Customer { id : CustomerId }")
      }
      val result = cli.taxi("build", dir = app).shouldSucceed()
      result.output.shouldNotContain("No concept takes part")
      result.stdout.shouldContain("Compilation succeeded\n")

      val installedSource = cli.home.resolve(".taxi/repository/demo/lib/0.1.0/bundle/src/lib.taxi")
      // Installed files are read-only
      installedSource.toFile().setWritable(true)
      installedSource.writeText(installedSource.text() + "\ntype Broken inherits Strng\n")
      val broken = cli.taxi("build", dir = app).shouldFail(1)
      broken.stderr.shouldContain("$installedSource:")
      broken.stderr.shouldContain("error: Strng is not a defined type")
      broken.output.shouldNotContain("No concept takes part")
      broken.stderr.trim().lines().last().shouldBe("Build failed: 1 error")
   }

   @Test
   fun `fails when a project with RDF files doesn't depend on the package declaring their annotations`(cli: TaxiCli) {
      val project = rdfProject(cli, "fi:Bond a owl:Class .", dependencies = "")
      val result = cli.taxi("build", dir = project).shouldFail(1)
      result.stderr.shouldContain(
         "taxi.conf:1:1: error: This project has RDF files, so it needs the taxi/rdf package, which declares the " +
            "annotations on the Taxi converted from them. Add this line to taxi.conf:\n" +
            "  ${RdfAnnotationsPackage.DEPENDENCY}"
      )
      result.stderr.trim().lines().last().shouldBe("Build failed: 1 error")

      RdfAnnotationsPackage.installFor(cli)
      project.resolve("taxi.conf").writeText(project.resolve("taxi.conf").text() + "\n" + RdfAnnotationsPackage.DEPENDENCY)
      cli.taxi("build", dir = project).shouldSucceed().stdout.shouldContain("Compilation succeeded")
   }

   /**
    * A project whose RDF files hold [turtle], depending on the package declaring the annotations the converted Taxi
    * uses, which is installed, unless [dependencies] says otherwise.
    */
   private fun rdfProject(cli: TaxiCli, turtle: String, dependencies: String = RdfAnnotationsPackage.DEPENDENCY): Path {
      if (dependencies.isNotEmpty()) RdfAnnotationsPackage.installFor(cli)
      return cli.project {
         file(
            "taxi.conf", """
            name: demo/ontology
            version: 0.1.0
            additionalSources: { "@taxi/rdf" = "rdf/*.ttl" }
            $dependencies
         """
         )
         file("rdf/ontology-import.conf", PROFILE)
         file("rdf/fi.ttl", PREFIXES + turtle)
      }
   }

   @Test
   fun `compiles a project's Avro schemas`(cli: TaxiCli) {
      val project = cli.project {
         taxiConf(name = "demo/avro", more = """additionalSources: { "@taxi/avro" = "avro/*.avsc" }""")
         file("avro/person.avsc", PERSON_AVRO_SCHEMA)
      }
      cli.shouldBuildWithType(project, "com.acme.Person")
   }

   @Test
   fun `compiles a project whose Avro schemas are named with the older @orbital key`(cli: TaxiCli) {
      val project = cli.project {
         taxiConf(name = "demo/avro", more = """additionalSources: { "@orbital/avro" = "avro/*.avsc" }""")
         file("avro/person.avsc", PERSON_AVRO_SCHEMA)
      }
      cli.shouldBuildWithType(project, "com.acme.Person")
   }

   @Test
   fun `keeps the Taxi converted from a project's files in its taxi folder, and uses it in the next build`(cli: TaxiCli) {
      val project = cli.project {
         taxiConf(name = "demo/avro", more = """additionalSources: { "@taxi/avro" = "avro/*.avsc" }""")
         file("avro/person.avsc", PERSON_AVRO_SCHEMA)
         file("src/ConvertedTypeCheck.taxi", "model ConvertedTypeCheck { value : com.acme.Person }")
      }
      val first = cli.taxi("build", dir = project).shouldSucceed()
      val entry = project.resolve(".taxi/transpiled/lang.taxi.generators.avro.AvroTranspiler.json")
      entry.shouldExist()
      val stored = entry.text()
      val written = Files.getLastModifiedTime(entry)

      cli.taxi("build", dir = project).shouldSucceed().stdout.shouldBe(first.stdout)
      cli.taxi("--debug", "build", dir = project).shouldSucceed()

      entry.text().shouldBe(stored)
      Files.getLastModifiedTime(entry).shouldBe(written)
      project.resolve(".taxi/debug.log").text().shouldContain("Using the stored conversion in")
   }

   @Test
   fun `compiles a project's protobuf files, which import each other`(cli: TaxiCli) {
      val project = cli.project {
         taxiConf(name = "demo/protobuf", more = """additionalSources: { "@taxi/protobuf" = "src/proto/**/*.proto" }""")
         file(
            "src/proto/acme/names/names.proto", """
            syntax = "proto3";
            package acme.names;
            message Name {
               string first = 1;
               string last = 2;
            }
         """
         )
         file(
            "src/proto/acme/people/person.proto", """
            syntax = "proto3";
            package acme.people;
            import "acme/names/names.proto";
            message Person {
               int32 id = 1;
               acme.names.Name name = 2;
            }
         """
         )
      }
      cli.shouldBuildWithType(project, "acme.people.Person")
   }

   @Test
   fun `compiles a project's OpenAPI specs`(cli: TaxiCli) {
      val project = cli.project {
         taxiConf(name = "demo/pets", more = """additionalSources: { "@taxi/openapi": "src/openapi/*.yaml" }""")
         file("src/openapi/petstore.yaml", PETSTORE_OPENAPI_SPEC)
         // untypedScalars is read into an enum, which the native binary needs registering for
         file("src/openapi/petstore.taxi.conf", "defaultNamespace: com.acme.pets\nuntypedScalars: Primitive")
      }
      cli.shouldBuildWithType(project, "com.acme.pets.Pet")
   }

   @Test
   fun `an OpenAPI spec without a settings file beside it fails the build, naming the spec`(cli: TaxiCli) {
      val project = cli.project {
         taxiConf(name = "demo/pets", more = """additionalSources: { "@taxi/openapi": "src/openapi/*.yaml" }""")
         file("src/openapi/petstore.yaml", PETSTORE_OPENAPI_SPEC)
      }
      val result = cli.taxi("build", dir = project).shouldFail(1)
      result.stderr.shouldContain(Regex("src/openapi/petstore.yaml:\\d+:\\d+: error: The OpenAPI spec petstore.yaml has no settings file. Add petstore.taxi.conf beside it"))
      result.output.shouldNotContain("Compilation succeeded")
   }

   @Test
   fun `compiles a project's XSD files`(cli: TaxiCli) {
      val project = cli.project {
         taxiConf(name = "demo/orders", more = """additionalSources: { "@taxi/xsd": "xsd/*.xsd" }""")
         file(
            "xsd/purchase-order.xsd", """
            <?xml version="1.0" encoding="UTF-8"?>
            <xsd:schema xmlns:xsd="http://www.w3.org/2001/XMLSchema"
                        xmlns:tns="http://tempuri.org/PurchaseOrderSchema.xsd"
                        targetNamespace="http://tempuri.org/PurchaseOrderSchema.xsd"
                        elementFormDefault="qualified">
               <xsd:element name="PurchaseOrder" type="tns:PurchaseOrderType"/>
               <xsd:complexType name="PurchaseOrderType">
                  <xsd:sequence>
                     <xsd:element name="customerName" type="xsd:string"/>
                  </xsd:sequence>
                  <xsd:attribute name="OrderDate" type="xsd:date"/>
               </xsd:complexType>
            </xsd:schema>
         """
         )
         // Read into the XSD settings classes, which the native binary needs registering for.
         // A settings file that can't be read fails the build.
         file("xsd/xsd.taxi.conf", "defaultModelModifiers = []")
      }
      cli.shouldBuildWithType(project, "org.tempuri.PurchaseOrderType")
   }

   @Test
   @OnlyOn(
      Distribution.JAVA,
      reason = "reading a WSDL generates Java classes and compiles them while the CLI runs, which the native binary can't do"
   )
   fun `compiles a project's WSDL files`(cli: TaxiCli) {
      // A type declared in the WSDL. It's only there if the whole WSDL, services included, was converted
      cli.shouldBuildWithType(cli.sample("wsdl"), "com.test.CountryName")
   }

   @Test
   @OnlyOn(
      Distribution.NATIVE,
      reason = "the native binary can't convert a WSDL (it can't compile the classes generated for it), so the build fails"
   )
   fun `a WSDL fails the build on the native binary, naming the WSDL`(cli: TaxiCli) {
      val project = cli.sample("wsdl")
      // The sample's taxi.conf names src/ as its source directory
      project.resolve("src").createDirectories()
      val result = cli.taxi("build", dir = project)
      result.exitCode.shouldNotBeNull().shouldNotBe(0)
      result.output.shouldContain("CountryInfoService.wsdl")
   }

   /**
    * Builds [project] with a Taxi source that refers to [type], so the build only succeeds if [type] was
    * converted from the project's files in other formats.
    */
   private fun TaxiCli.shouldBuildWithType(project: Path, type: String) {
      ProjectFiles(project).file("src/ConvertedTypeCheck.taxi", "model ConvertedTypeCheck { value : $type }")
      taxi("build", dir = project)
         .shouldSucceed()
         .stdout.shouldContain("Compilation succeeded")
   }

   companion object {
      private const val PREFIXES = """
         @prefix fi:   <https://ontology.acme.example/fi/> .
         @prefix owl:  <http://www.w3.org/2002/07/owl#> .
         @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
         @prefix xsd:  <http://www.w3.org/2001/XMLSchema#> .
      """
      private const val PROFILE = """namespaces { "https://ontology.acme.example/fi/": "acme.fi" }"""

      private val PERSON_AVRO_SCHEMA = """
         {
            "type": "record",
            "name": "Person",
            "namespace": "com.acme",
            "fields": [
               { "name": "id", "type": "int" },
               { "name": "name", "type": "string" }
            ]
         }
      """

      private val PETSTORE_OPENAPI_SPEC = """
         openapi: 3.0.3
         info:
           title: Petstore
           version: 1.0.0
         servers:
           - url: http://petstore.acme.com
         paths:
           /pets/{id}:
             get:
               operationId: getPet
               parameters:
                 - name: id
                   in: path
                   required: true
                   schema:
                     type: string
               responses:
                 '200':
                   description: A pet
                   content:
                     application/json:
                       schema:
                         ${'$'}ref: '#/components/schemas/Pet'
         components:
           schemas:
             Pet:
               type: object
               properties:
                 name:
                   type: string
      """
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
