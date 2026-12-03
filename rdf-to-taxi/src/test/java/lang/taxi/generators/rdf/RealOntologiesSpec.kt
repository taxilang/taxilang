package lang.taxi.generators.rdf

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.shouldBe
import lang.taxi.types.ArrayType
import lang.taxi.types.QualifiedName
import lang.taxi.types.Type
import org.eclipse.rdf4j.rio.RDFFormat
import org.eclipse.rdf4j.rio.Rio
import java.io.File
import java.util.zip.ZipInputStream

/**
 * Imports published ontologies, to show the importer copes with real, non-trivial input.
 * The ontologies, and where they come from, are described in `src/test/resources/ontologies/README.md`.
 *
 * Each import must compile without errors, keep a few well-known terms the way the ontology states them,
 * and produce the same counts in its import report as last time.  The counts are recorded next to the ontologies:
 * when they change, the test fails, and the new counts are written there (except on CI), so the change shows up in review.
 */
class RealOntologiesSpec : DescribeSpec({

   describe("FIBO, with the parts of OMG Commons it imports") {
      val fiboSources by lazy { zippedSources("/ontologies/fibo-and-commons.zip") }
      val fibo by lazy { OntologyGraph.load(fiboSources) }
      val result by lazy {
         RdfTaxiGenerator(
            RdfImportProfile(
               namespaces = mapOf(
                  "https://spec.edmcouncil.org/fibo/ontology/" to "fibo",
                  "https://www.omg.org/spec/Commons/" to "omg.commons"
               )
            )
         ).generate(fiboSources)
      }

      it("reads every file, and the Taxi it generates compiles without errors") {
         result.report.sources.size shouldBe 211
         result.shouldCompileWithoutErrors()
      }

      it("keeps a class's parents, and the relationships it takes part in, with what its restrictions say") {
         val bond = result.document.concept("fibo.Bond")
         bond.inheritsFrom.map { it.qualifiedName }.shouldContainAll("fibo.TradableDebtInstrument", "fibo.CreditAgreementRepaidAtMaturity")
         // FIBO says a bond has some coupon payment terms (owl:someValuesFrom), which doesn't narrow the relationship
         val interestTerms = bond.participations.single { it.relationship.qualifiedName == "fibo.hasInterestPaymentTerms" }
         interestTerms.annotations.single { it.qualifiedName == RdfAnnotations.OWL_STATEMENT }.parameters["value"] shouldBe
            "<https://spec.edmcouncil.org/fibo/ontology/SEC/Debt/DebtInstruments/hasInterestPaymentTerms> some " +
            "<https://spec.edmcouncil.org/fibo/ontology/SEC/Debt/Bonds/CouponPaymentTerms>"
      }

      it("writes one relationship for each object property, with no inferred source or target (E-03)") {
         val isIssuedBy = result.document.relationship("fibo.isIssuedBy")
         isIssuedBy.source shouldBe null
         isIssuedBy.target shouldBe null
         result.document.relationships.size shouldBe 1113
      }

      it("M-01: writes nothing the ontology doesn't say") {
         OntologyFidelity(fibo.model, result).nothingInvented().shouldBeEmpty()
      }

      it("M-02: imports every class and every object property") {
         OntologyFidelity(fibo.model, result).nothingBlocked().shouldBeEmpty()
      }

      it("refers to terms FIBO takes from OMG Commons in their own namespace") {
         result.document.types.map { it.qualifiedName }.shouldContain("omg.commons.Identifier")
      }

      it("writes terms from namespaces the profile doesn't map under the name of their package, named after their prefix") {
         val typeNames = result.document.types.map { it.qualifiedName }
         typeNames.shouldContainAll("shared.mvf.VocabularyEntry", "shared.wgs84_pos.Lat")
         typeNames.filter { QualifiedName.from(it).namespace.isEmpty() }.shouldBeEmpty()
      }
      it("writes terms from different modules that want the same name in namespaces named after their modules") {
         // FIBO's Contracts and private label MBS issuance modules both declare hasCounterparty
         result.document.relationship("fibo.contracts.hasCounterparty").shouldNotBeNull()
         result.document.relationship("fibo.privatelabelmbsissuance.hasCounterparty").shouldNotBeNull()
         // Two CDO modules each declare isCash
         result.document.type("fibo.collateralizeddebtobligations.IsCash").shouldNotBeNull()
         result.document.type("fibo.syntheticcdos.IsCash").shouldNotBeNull()
         (result.document.types.map { it.qualifiedName } + result.document.relationships.map { it.qualifiedName })
            .filter { it.endsWith("Ontology") || it.endsWith("Ontology2") }.shouldBeEmpty()
      }

      it("produces the same report counts as last time") {
         result.report shouldMatchCountsIn "/ontologies/fibo.report-counts.txt"
      }
   }

   describe("the QUDT schema") {
      val qudtSources by lazy { listOf("SCHEMA_QUDT.ttl", "SCHEMA_QUDT-DATATYPE.ttl").map { resourceSource("/ontologies/qudt/$it") } }
      val result by lazy {
         RdfTaxiGenerator(
            RdfImportProfile(namespaces = mapOf("http://qudt.org/schema/qudt/" to "qudt"), defaultNamespace = "qudt")
         ).generate(qudtSources)
      }

      it("the Taxi it generates compiles without errors") {
         result.shouldCompileWithoutErrors()
      }

      it("writes datatype properties as members, object properties as relationships, and closed sets as enums") {
         result.document.concept("qudt.Unit").members.map { elementName(it.type) }.shouldContain("qudt.UcumCode")
         result.document.relationship("qudt.baseUnitOfSystem").let { relationship ->
            relationship.source?.qualifiedName shouldBe "qudt.Unit"
            relationship.target?.let(::elementName) shouldBe "qudt.SystemOfUnits"
         }
         result.document.enumType("qudt.AlignmentType").values.size shouldBe 3
      }

      it("writes relationships with no domain, and the concepts that use them take part (E-03)") {
         val applicableUnit = result.document.relationship("qudt.applicableUnit")
         applicableUnit.source shouldBe null
         applicableUnit.target?.let(::elementName) shouldBe "qudt.Unit"
         result.document.concept("qudt.QuantityKind").participations.map { it.relationship.qualifiedName }.shouldContain("qudt.applicableUnit")
      }

      it("M-01: writes nothing the ontology doesn't say") {
         OntologyFidelity(OntologyGraph.load(qudtSources).model, result).nothingInvented().shouldBeEmpty()
      }

      it("M-02: imports every class and every object property") {
         val fidelity = OntologyFidelity(OntologyGraph.load(qudtSources).model, result)
         fidelity.nothingBlocked().shouldBeEmpty()
         // qudt:alignment links to an enum, and no class uses it, so there's no concept to give it to as a member
         fidelity.unusedEnumLinks() shouldBe listOf("http://qudt.org/schema/qudt/alignment")
      }

      it("writes terms from namespaces the profile doesn't map under defaultNamespace, named after their prefix") {
         val typeNames = result.document.types.map { it.qualifiedName }
         typeNames.shouldContainAll("qudt.dcterms.Description", "qudt.skos.Concept", "qudt.dtype.EnumeratedValue")
         typeNames.filter { QualifiedName.from(it).namespace.isEmpty() }.shouldBeEmpty()
         result.document.relationship("qudt.skos.broader")
      }
      it("produces the same report counts as last time") {
         result.report shouldMatchCountsIn "/ontologies/qudt.report-counts.txt"
      }
   }
})

private fun elementName(type: Type): String = ((type as? ArrayType)?.type ?: type).qualifiedName

private fun resourceSource(path: String): RdfSource {
   val content = RealOntologiesSpec::class.java.getResource(path)!!.readText()
   return RdfSource(path.substringAfterLast('/'), content, Rio.getParserFormatForFileName(path).orElseThrow())
}

private fun zippedSources(path: String): List<RdfSource> {
   val sources = mutableListOf<RdfSource>()
   ZipInputStream(RealOntologiesSpec::class.java.getResourceAsStream(path)!!).use { zip ->
      generateSequence { zip.nextEntry }.filterNot { it.isDirectory }.forEach { entry ->
         sources.add(RdfSource(entry.name, zip.readBytes().toString(Charsets.UTF_8), RDFFormat.RDFXML))
      }
   }
   return sources
}

/**
 * One line per report code: its bucket, the code, and how many lines the report has with that code.
 */
private fun ImportReport.counts(): String = entries
   .groupBy { it.bucket to it.code }
   .entries
   .sortedWith(compareBy({ it.key.first.ordinal }, { it.key.second.name }))
   .joinToString("\n", postfix = "\n") { (key, lines) -> "${key.first.name} ${key.second.name} ${lines.size}" }

private infix fun ImportReport.shouldMatchCountsIn(resourcePath: String) {
   val expected = RealOntologiesSpec::class.java.getResource(resourcePath)?.readText()
   val actual = counts()
   if (expected != actual && System.getenv("CI")?.toBoolean() != true) {
      File("src/test/resources$resourcePath").writeText(actual)
   }
   actual shouldBe expected
}
