package lang.taxi.generators.rdf

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.string.shouldContain
import lang.taxi.packages.TaxiPackageLoader
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TaxiSourcesLoader
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * Transpiling a project through the loader's public entry point, as anything that loads a package (eg, a package
 * registry) does, and what it refuses before reading anything.
 */
class TranspileProjectSpec : DescribeSpec({
   val turtle = PREFIXES + "fi:Bond a owl:Class ."

   /** A project in a new directory, beside a `shared` directory holding RDF that's outside it */
   fun project(rdfGlob: String, vararg files: Pair<String, String>): Path {
      val parent = Files.createTempDirectory("transpile")
      parent.resolve("shared").createDirectories().resolve("fi.ttl").writeText(turtle)
      val projectRoot = parent.resolve("project").createDirectories()
      projectRoot.resolve("taxi.conf").writeText("name: acme/ontology\nversion: 0.1.0\nadditionalSources: { \"@taxi/rdf\" = \"$rdfGlob\" }")
      files.forEach { (path, content) ->
         projectRoot.resolve(path).also { it.parent.createDirectories() }.writeText(content)
      }
      return projectRoot
   }

   fun load(projectRoot: Path): TaxiPackageProject = TaxiPackageLoader.forDirectoryContainingTaxiFile(projectRoot).load()

   it("gives the Taxi transpiled from the project's RDF files") {
      val projectRoot = project("rdf/*.ttl", "rdf/fi.ttl" to turtle)
      val sources = TaxiSourcesLoader.transpile(load(projectRoot))
      sources.map { it.sourceName.substringAfterLast('/') }.shouldContain("GeneratedFromRdf_0.taxi")
   }

   it("refuses a glob outside the project, naming it, before reading anything") {
      listOf("../shared/*.ttl", "/etc/*.ttl", "rdf/../../shared/*.ttl").forEach { glob ->
         val projectRoot = project(glob)
         shouldThrow<RdfImportException> { TaxiSourcesLoader.transpile(load(projectRoot)) }
            .message.shouldContain("The additionalSources entry \"@taxi/rdf\" = \"$glob\" in taxi.conf names files outside the project")
      }
   }

   it("refuses a glob whose directory is a link to a directory outside the project") {
      val projectRoot = project("linked/*.ttl")
      Files.createSymbolicLink(projectRoot.resolve("linked"), projectRoot.resolveSibling("shared"))
      shouldThrow<RdfImportException> { TaxiSourcesLoader.transpile(load(projectRoot)) }
         .message.shouldContain("names files outside the project")
   }

   it("refuses an RDF file that's a link to a file outside the project") {
      val projectRoot = project("rdf/*.ttl", "rdf/own.ttl" to turtle)
      Files.createSymbolicLink(projectRoot.resolve("rdf/linked.ttl"), projectRoot.resolveSibling("shared").resolve("fi.ttl"))
      shouldThrow<RdfImportException> { TaxiSourcesLoader.transpile(load(projectRoot)) }
         .message.shouldContain("(a symbolic link) is outside the project")
   }

   it("refuses a profile that includes a file or reads an environment variable, and a lock file outside the project") {
      val cases = mapOf(
         "include file(\"/etc/hosts\")" to "can't include other files or URLs",
         "defaultNamespace: \${HOME}" to "Can't read the import profile",
         "lockFile: \"/tmp/outside.lock.json\"" to "is outside the project",
      )
      cases.forEach { (profile, message) ->
         val projectRoot = project("rdf/*.ttl", "rdf/fi.ttl" to turtle, "rdf/${RdfProjectSettings.PROFILE_FILE_NAME}" to profile)
         shouldThrow<RdfImportException> { TaxiSourcesLoader.transpile(load(projectRoot)) }.message.shouldContain(message)
      }
   }
})
