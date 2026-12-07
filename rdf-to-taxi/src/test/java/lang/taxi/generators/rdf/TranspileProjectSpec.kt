package lang.taxi.generators.rdf

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldContain
import lang.taxi.packages.TaxiPackageLoader
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TaxiSourcesLoader
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * Transpiling a project through the loader's public entry point, as anything that loads a package (eg, a package
 * registry) does.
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
})
