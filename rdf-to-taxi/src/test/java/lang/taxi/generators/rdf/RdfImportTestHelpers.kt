package lang.taxi.generators.rdf

import io.kotest.assertions.fail
import lang.taxi.Compiler
import lang.taxi.messages.Severity
import lang.taxi.packages.PROJECT_TAXI_FOLDER
import lang.taxi.packages.SourceTranspiler
import lang.taxi.packages.SourceTranspilerRunner
import lang.taxi.packages.SourcesTypes
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TranspileResult
import lang.taxi.sources.SourceCode
import lang.taxi.testing.TestHelpers
import java.nio.file.Path
import kotlin.io.path.readText

/**
 * The prefixes every Turtle fixture assumes, as in the running example of the design.
 */
const val PREFIXES = """
@prefix fi:   <https://ontology.acme.example/fi/> .
@prefix party: <https://ontology.acme.example/party/> .
@prefix owl:  <http://www.w3.org/2002/07/owl#> .
@prefix rdf:  <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
@prefix skos: <http://www.w3.org/2004/02/skos/core#> .
@prefix xsd:  <http://www.w3.org/2001/XMLSchema#> .
"""

const val FI = "https://ontology.acme.example/fi/"

/**
 * The directory of the package that declares the annotations the generated Taxi uses ([RdfAnnotations.PACKAGE]).
 */
val rdfAnnotationsPackage: Path = Path.of("../taxi-packages/rdf").toAbsolutePath().normalize()

/**
 * The declarations of the annotations the generated Taxi uses, from the [rdfAnnotationsPackage].
 */
val rdfAnnotationsTaxi: String = rdfAnnotationsPackage.resolve("src/rdf.taxi").readText()

val acmeProfile = RdfImportProfile(
   namespaces = mapOf(
      "https://ontology.acme.example/fi/" to "acme.fi",
      "https://ontology.acme.example/party/" to "acme.party"
   )
)

fun importTurtle(turtle: String, profile: RdfImportProfile = acmeProfile): RdfImportResult {
   return RdfTaxiGenerator(profile).generate(PREFIXES + turtle.trimIndent())
}

/**
 * Asserts the generated Taxi, compiled with the declarations of the annotations it uses, has no errors.
 */
fun RdfImportResult.shouldCompileWithoutErrors() {
   val sources = listOf(rdfAnnotationsTaxi) + taxi
   val errors = Compiler.forStrings(sources).validate().filter { it.severity == Severity.ERROR }
   if (errors.isNotEmpty()) {
      fail(
         "Generated Taxi has ${errors.size} compilation errors:\n${errors.joinToString("\n") { it.detailMessage }}" +
            "\n\nGenerated:\n${taxi.joinToString("\n")}"
      )
   }
}

/**
 * Asserts the generated Taxi compiles without errors, and compiles to the same schema as [expected].
 * [expected] is written in namespace `acme.fi`, and can use `@Iri` without importing it.
 */
infix fun RdfImportResult.shouldGenerate(expected: String) {
   shouldCompileWithoutErrors()
   val expectedSource = "import ${RdfAnnotations.IRI}\nimport ${RdfAnnotations.OWL_STATEMENT}\n" +
      "namespace acme.fi {\n${expected.trimIndent()}\n}"
   TestHelpers.expectToCompileTheSame(
      listOf(rdfAnnotationsTaxi) + taxi,
      listOf(rdfAnnotationsTaxi, expectedSource)
   )
}

/**
 * The IRIs of every report line with this code, one list per line.
 */
fun RdfImportResult.reported(code: ReportCode): List<List<String>> = report.entries(code).map { it.iris }

fun fi(localName: String) = FI + localName

/**
 * The files the RDF transpiler is given for [project], a project on disk: its RDF files, then its settings files.
 * Empty when it wouldn't be called.
 */
fun rdfFilesFound(project: TaxiPackageProject): List<SourceCode> {
   var found = emptyList<SourceCode>()
   val recorder = object : SourceTranspiler {
      override val sourcesTypes = setOf(SourcesTypes.RDF)
      override val settingsFileNames = RdfTranspiler().settingsFileNames
      override val stateFileNames = RdfTranspiler().stateFileNames
      override fun transpile(project: TaxiPackageProject, files: List<SourceCode>): TranspileResult {
         found = files
         return TranspileResult.EMPTY
      }
   }
   // What an earlier call kept would be used instead of calling the recorder
   project.packageRootPath?.resolve(PROJECT_TAXI_FOLDER)?.toFile()?.deleteRecursively()
   SourceTranspilerRunner(listOf(recorder)).transpile(project)
   return found
}
