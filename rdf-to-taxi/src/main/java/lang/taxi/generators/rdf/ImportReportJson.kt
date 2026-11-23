package lang.taxi.generators.rdf

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue

/**
 * The JSON the import report and lock file are written with: indented, with map keys sorted,
 * so the same input always gives the same bytes.
 */
internal object RdfImportJson {
   val mapper: ObjectMapper = jacksonObjectMapper()
      .enable(SerializationFeature.INDENT_OUTPUT)
      .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
      .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
      .setSerializationInclusion(JsonInclude.Include.NON_NULL)
}

/**
 * The import report as written to JSON.  [summary] counts the lines in each bucket, and [codes] the lines with each code.
 */
internal data class ImportReportDocument(
   val sources: List<String> = emptyList(),
   val summary: Map<String, Int> = emptyMap(),
   val codes: Map<String, Int> = emptyMap(),
   val entries: List<ReportEntryDocument> = emptyList(),
   val changes: List<NameChange>? = null,
   val suggestedVersions: Map<String, String>? = null
)

internal data class ReportEntryDocument(
   val bucket: String,
   val code: String,
   val iris: List<String>,
   val taxiNames: List<String> = emptyList(),
   val detail: String? = null
)

/**
 * How the number of lines needing a decision has changed since a previous report.
 * [increasedCodes] lists each code whose count went up, with its count before and after.
 */
data class NeedsDecisionComparison(
   val before: Int,
   val after: Int,
   val increasedCodes: Map<ReportCode, Pair<Int, Int>>
) {
   val increased: Boolean
      get() = after > before

   fun describe(): String = buildString {
      append("Lines needing a decision: $before before, $after now.")
      increasedCodes.forEach { (code, counts) -> append("\n  ${code.name}: ${counts.first} -> ${counts.second}") }
   }
}

fun ImportReport.toJson(): String {
   val document = ImportReportDocument(
      sources = sources,
      summary = ReportBucket.entries.associate { it.name to entries(it).size },
      codes = entries.groupBy { it.code }.map { (code, codeEntries) -> code.name to codeEntries.size }.toMap(),
      entries = entries.map { entry ->
         ReportEntryDocument(entry.bucket.name, entry.code.name, entry.iris, entry.taxiNames, entry.detail)
      },
      changes = changes?.changes,
      suggestedVersions = changes?.suggestedVersions
   )
   return RdfImportJson.mapper.writeValueAsString(document) + "\n"
}

/**
 * Reads a report written by [toJson].  Lines with codes this version doesn't know are left out.
 */
fun importReportFromJson(json: String): ImportReport {
   val document = RdfImportJson.mapper.readValue<ImportReportDocument>(json)
   val known = ReportCode.entries.associateBy { it.name }
   return ImportReport(
      sources = document.sources,
      entries = document.entries.mapNotNull { entry ->
         known[entry.code]?.let { code -> ReportEntry(code, entry.iris, entry.detail, entry.taxiNames) }
      },
      changes = document.changes?.let { ChangeSummary(it, document.suggestedVersions.orEmpty()) }
   )
}

/**
 * Compares the lines needing a decision with an earlier report, so a CI build can fail when the count goes up.
 */
fun ImportReport.compareNeedsDecision(baseline: ImportReport): NeedsDecisionComparison {
   fun counts(report: ImportReport) = report.entries(ReportBucket.NEEDS_DECISION).groupingBy { it.code }.eachCount()
   val before = counts(baseline)
   val after = counts(this)
   val increased = after.filter { (code, count) -> count > (before[code] ?: 0) }
      .mapValues { (code, count) -> (before[code] ?: 0) to count }
      .toSortedMap(compareBy { it.name })
   return NeedsDecisionComparison(before.values.sum(), after.values.sum(), increased)
}
