package lang.taxi.generators.rdf

/**
 * Where a term or axiom from the ontology ended up.
 */
enum class ReportBucket(val heading: String) {
   /**
    * Written to the Taxi output.
    */
   EMITTED("EMITTED"),

   /**
    * Folded into another declaration, such as a class that only wraps a value becoming a semantic type.
    */
   COLLAPSED("COLLAPSED"),

   /**
    * Has no equivalent in Taxi (yet), so was left out.  Counted, so the loss is visible.
    */
   DROPPED("DROPPED AND COUNTED"),

   /**
    * The importer made a choice a person should check, or couldn't make one.
    * Usually resolved by adding an entry to the profile.
    */
   NEEDS_DECISION("NEEDS A DECISION")
}

/**
 * What a report line says happened.  Each code belongs to one [bucket].
 */
enum class ReportCode(val bucket: ReportBucket, val description: String) {
   CONCEPT(ReportBucket.EMITTED, "concepts"),
   SEMANTIC_TYPE(ReportBucket.EMITTED, "semantic types"),
   RELATIONSHIP(ReportBucket.EMITTED, "relationships"),
   CONCEPT_MEMBER(ReportBucket.EMITTED, "concept members"),
   RELATIONSHIP_NARROWING(ReportBucket.EMITTED, "relationship narrowings"),

   OBJECT_SUBPROPERTY_DROPPED(ReportBucket.DROPPED, "An object property's parent property. Taxi relationships have no hierarchy, so each is imported on its own"),
   INVERSE_DROPPED(ReportBucket.DROPPED, "owl:inverseOf. Both directions are imported as separate relationships"),
   CARDINALITY_ROUNDED(ReportBucket.DROPPED, "A cardinality other than 0 or 1, written as []"),
   CARDINALITY_ZERO(ReportBucket.DROPPED, "A restriction saying a class has no values for a property"),
   NARROWING_DROPPED(ReportBucket.DROPPED, "A restriction on a relationship that wasn't imported"),
   RESTRICTION_REDUNDANT(ReportBucket.DROPPED, "A restriction that says no more than the class already inherits"),
   REDUNDANT_SUPERCLASS(ReportBucket.DROPPED, "A parent class that is already an ancestor through another parent"),
   UNSUPPORTED_CLASS_EXPRESSION(ReportBucket.DROPPED, "An anonymous class expression (union, intersection, complement, ...)"),
   UNSUPPORTED_RESTRICTION(ReportBucket.DROPPED, "A restriction with no Taxi equivalent (eg: owl:hasValue)"),

   UNDECLARED_TERM(ReportBucket.NEEDS_DECISION, "Referenced, but not declared in the loaded files"),
   DOMAIN_MISSING(ReportBucket.NEEDS_DECISION, "An object property with no usable domain, so no relationship was written"),
   RANGE_MISSING(ReportBucket.NEEDS_DECISION, "A property with no usable range"),
   RANGE_UNMAPPED(ReportBucket.NEEDS_DECISION, "A datatype property whose range has no Taxi equivalent, written as String"),
   RANGE_CONFLICT(ReportBucket.NEEDS_DECISION, "A sub-property that states a different range to its parent. The parent's range is used"),
   MULTIPLE_DOMAINS(ReportBucket.NEEDS_DECISION, "A property with several domains. The first in IRI order is used"),
   MULTIPLE_RANGES(ReportBucket.NEEDS_DECISION, "A property with several ranges. The first in IRI order is used"),
   MULTIPLE_SUPER_PROPERTIES(ReportBucket.NEEDS_DECISION, "A datatype property with several parent properties. The first in IRI order is used"),
   MEMBER_CARDINALITY_CONFLICT(ReportBucket.NEEDS_DECISION, "A restriction that would widen the cardinality a class inherits, so was left out"),
   RELATIONSHIP_REFINEMENT_CONFLICT(ReportBucket.NEEDS_DECISION, "A restriction on a relationship that can't be written as a valid narrowing, so was left out"),
   SUBCLASS_CYCLE(ReportBucket.NEEDS_DECISION, "Classes that are subclasses of each other. One link was left out"),
   SUBPROPERTY_CYCLE(ReportBucket.NEEDS_DECISION, "Properties that are sub-properties of each other. One link was left out"),
   NAME_COLLISION(ReportBucket.NEEDS_DECISION, "Two terms that want the same Taxi name"),
   NAME_RESERVED(ReportBucket.NEEDS_DECISION, "A name that is a Taxi keyword or built-in type, so was suffixed with _"),
   NAME_OPAQUE(ReportBucket.NEEDS_DECISION, "A meaningless local name with no label to build a name from"),
   NAME_FROM_LABEL(ReportBucket.NEEDS_DECISION, "A meaningless local name, so the name was built from the label");
}

/**
 * One line of the report.
 *
 * [iris] are the ontology terms behind the line, starting with the term it's about.
 * [taxiName] is the name the term was given in Taxi, when it has one.
 */
data class ReportEntry(
   val code: ReportCode,
   val iris: List<String>,
   val detail: String? = null,
   val taxiName: String? = null
) {
   val bucket: ReportBucket
      get() = code.bucket
}

/**
 * Says where every term and axiom in the ontology ended up: emitted, collapsed, dropped, or needing a decision.
 *
 * The entries are the data.  [toText] is one way of reading them.
 */
data class ImportReport(
   val sources: List<String>,
   val entries: List<ReportEntry>
) {
   fun entries(code: ReportCode): List<ReportEntry> = entries.filter { it.code == code }

   fun entries(bucket: ReportBucket): List<ReportEntry> = entries.filter { it.bucket == bucket }

   fun count(code: ReportCode): Int = entries(code).size

   /**
    * Counts for emitted, collapsed and dropped lines; each line in full for those needing a decision.
    * With [expand], every line is listed in full, with the IRIs behind it.
    */
   fun toText(expand: Boolean = false): String = buildString {
      if (sources.isNotEmpty()) {
         appendLine("from ${sources.joinToString(", ")}")
         appendLine()
      }
      ReportBucket.entries.forEach { bucket ->
         val bucketEntries = entries(bucket)
         if (bucketEntries.isEmpty()) {
            return@forEach
         }
         appendLine(bucket.heading)
         val codeWidth = bucketEntries.maxOf { it.code.name.length }
         if (bucket == ReportBucket.NEEDS_DECISION || expand) {
            bucketEntries.forEach { entry -> appendLine("  " + describe(entry, codeWidth)) }
         } else {
            bucketEntries.groupBy { it.code }.forEach { (code, codeEntries) ->
               appendLine("  ${code.name.padEnd(codeWidth)}  ${codeEntries.size.toString().padStart(5)}")
            }
         }
         appendLine()
      }
   }.trimEnd()

   private fun describe(entry: ReportEntry, codeWidth: Int): String {
      val name = entry.taxiName?.let { "  -> $it" } ?: ""
      val detail = entry.detail?.let { "  ($it)" } ?: ""
      return "${entry.code.name.padEnd(codeWidth)}  ${entry.iris.joinToString("  /  ")}$name$detail"
   }
}

/**
 * Collects report lines while an import runs.
 */
internal class ImportReportBuilder {
   private val entries = mutableListOf<ReportEntry>()

   fun add(code: ReportCode, iris: List<String>, detail: String? = null, taxiName: String? = null) {
      entries.add(ReportEntry(code, iris, detail, taxiName))
   }

   fun add(code: ReportCode, iri: String, detail: String? = null, taxiName: String? = null) =
      add(code, listOf(iri), detail, taxiName)

   fun addAll(other: ImportReportBuilder) {
      entries.addAll(other.entries)
   }

   fun build(sources: List<String>): ImportReport = ImportReport(sources, entries.toList())
}
