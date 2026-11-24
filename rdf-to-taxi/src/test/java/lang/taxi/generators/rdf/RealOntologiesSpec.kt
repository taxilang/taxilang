package lang.taxi.generators.rdf

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.shouldBe
import lang.taxi.types.ArrayType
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
      val result by lazy {
         RdfTaxiGenerator(
            RdfImportProfile(
               namespaces = mapOf(
                  "https://spec.edmcouncil.org/fibo/ontology/" to "fibo",
                  "https://www.omg.org/spec/Commons/" to "omg.commons"
               )
            )
         ).generate(zippedSources("/ontologies/fibo-and-commons.zip"))
      }

      it("reads every file, and the Taxi it generates compiles without errors") {
         result.report.sources.size shouldBe 211
         result.shouldCompileWithoutErrors()
      }

      it("keeps a class's parents, and narrows relationships from its restrictions") {
         val bond = result.document.concept("fibo.Bond")
         bond.inheritsFrom.map { it.qualifiedName }.shouldContainAll("fibo.TradableDebtInstrument", "fibo.CreditAgreementRepaidAtMaturity")
         bond.restrictions.map { it.relationship.qualifiedName to elementName(it.targetType) }
            .shouldContain("fibo.hasInterestPaymentTerms" to "fibo.CouponPaymentTerms")
      }

      // FIBO states isServicedBy's range, but not its domain: only Loan's restrictions use it
      it("takes a relationship's source from the classes whose restrictions use it, when no domain is stated") {
         result.document.relationship("fibo.isServicedBy").source?.qualifiedName shouldBe "fibo.Loan"
      }

      it("refers to terms FIBO takes from OMG Commons in their own namespace") {
         result.document.types.map { it.qualifiedName }.shouldContain("omg.commons.Identifier")
      }

      it("produces the same report counts as last time") {
         result.report shouldMatchCountsIn "/ontologies/fibo.report-counts.txt"
      }
   }

   describe("the QUDT schema") {
      val result by lazy {
         RdfTaxiGenerator(
            RdfImportProfile(namespaces = mapOf("http://qudt.org/schema/qudt/" to "qudt"))
         ).generate(listOf("SCHEMA_QUDT.ttl", "SCHEMA_QUDT-DATATYPE.ttl").map { resourceSource("/ontologies/qudt/$it") })
      }

      it("the Taxi it generates compiles without errors") {
         result.shouldCompileWithoutErrors()
      }

      it("writes datatype properties as members, object properties as relationships, and closed sets as enums") {
         result.document.concept("qudt.Unit").members.map { it.type.qualifiedName }.shouldContain("qudt.UnitUcumCode")
         result.document.relationship("qudt.baseUnitOfSystem").let { relationship ->
            relationship.source?.qualifiedName shouldBe "qudt.Unit"
            relationship.target?.let(::elementName) shouldBe "qudt.SystemOfUnits"
         }
         result.document.enumType("qudt.AlignmentType").values.size shouldBe 3
      }

      // qudt:hasQuantityKind has no domain: Unit, QuantityValue and others use it in restrictions
      it("links a Unit to its QuantityKind, though hasQuantityKind states no domain") {
         val hasQuantityKind = result.document.relationship("qudt.hasQuantityKind")
         hasQuantityKind.target?.let(::elementName) shouldBe "qudt.QuantityKind"
         val unit = result.document.concept("qudt.Unit")
         (listOf(unit) + unit.inheritsFrom).map { it.qualifiedName }.shouldContain(hasQuantityKind.source!!.qualifiedName)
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
