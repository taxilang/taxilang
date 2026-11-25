package lang.taxi.cli.commands

import com.beust.jcommander.JCommander
import com.beust.jcommander.ParameterException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import lang.taxi.packages.TaxiPackageLoader
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

class ImportCommandTest {

   @TempDir
   lateinit var folder: Path

   private val prefixes = """
      @prefix fi:   <https://ontology.acme.example/fi/> .
      @prefix owl:  <http://www.w3.org/2002/07/owl#> .
      @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
      @prefix xsd:  <http://www.w3.org/2001/XMLSchema#> .
   """.trimIndent()

   private fun writeProject(ontology: String) {
      folder.resolve("fi.ttl").writeText("$prefixes\n$ontology")
      folder.resolve("ontology-import.conf").writeText(
         """
         source { files: ["fi.ttl"] }
         namespaces { "https://ontology.acme.example/fi/": "acme.fi" }
         """.trimIndent()
      )
   }

   private fun parse(vararg args: String): ImportCommand {
      val command = ImportCommand()
      JCommander.newBuilder()
         .addCommand("import", command)
         .build()
         .parse("import", *args)
      return command
   }

   private fun importRdf(vararg extraArgs: String): Int = parse(
      "rdf",
      "--profile", folder.resolve("ontology-import.conf").toString(),
      "--output", folder.resolve("out").toString(),
      *extraArgs
   ).run()

   @Test
   fun `imports an ontology and writes the packages, the report and the lock file`() {
      writeProject(
         """
         <https://ontology.acme.example/fi/> a owl:Ontology ; owl:versionInfo "2026.3" .
         fi:Bond a owl:Class .
         fi:hasIsin a owl:DatatypeProperty ; rdfs:range xsd:string ; rdfs:domain fi:Bond .
         """.trimIndent()
      )
      importRdf() shouldBe 0

      val project = TaxiPackageLoader.forDirectoryContainingTaxiFile(folder.resolve("out/imported-fi")).load()
      project.name shouldBe "imported/fi"
      project.version shouldBe "2026.3.0"
      folder.resolve("out/imported-fi/src/acme.fi.taxi").readText() shouldContain "concept Bond"
      folder.resolve("out/taxi-rdf-annotations/taxi.conf").exists() shouldBe true
      folder.resolve("out/import-report.json").exists() shouldBe true
      folder.resolve("ontology-import.lock.json").exists() shouldBe true
   }

   @Test
   fun `exits with an error when the ontology has breaking changes, unless they're allowed`() {
      writeProject("fi:Bond a owl:Class .\nfi:Loan a owl:Class .")
      importRdf() shouldBe 0

      writeProject("fi:Bond a owl:Class .")
      importRdf() shouldBe 1
      importRdf("--allow-breaking") shouldBe 0
   }

   @Test
   fun `exits with an error when more lines need a decision than in the baseline report`() {
      writeProject("fi:Bond a owl:Class .")
      importRdf() shouldBe 0
      val baseline = folder.resolve("baseline.json")
      baseline.writeText(folder.resolve("out/import-report.json").readText())

      writeProject("fi:Bond a owl:Class ; rdfs:subClassOf fi:DebtInstrument .")
      importRdf("--baseline-report", baseline.toString()) shouldBe 1
   }

   @Test
   fun `exits with an error when the profile is missing or has a setting it can't read`() {
      parse("rdf", "--profile", folder.resolve("no-such-profile.conf").toString(), "--output", folder.resolve("out").toString()).run() shouldBe 1

      writeProject("fi:Bond a owl:Class .")
      folder.resolve("ontology-import.conf").writeText(folder.resolve("ontology-import.conf").readText() + "\nunstatedCardinality: \"single\"")
      importRdf() shouldBe 1
      folder.resolve("out").exists() shouldBe false
   }

   @Test
   fun `rejects formats other than rdf`() {
      writeProject("fi:Bond a owl:Class .")
      shouldThrow<ParameterException> {
         parse("avro", "--profile", "x.conf", "--output", "out").run()
      }.message!! shouldContain "Supported formats: rdf"
   }
}
