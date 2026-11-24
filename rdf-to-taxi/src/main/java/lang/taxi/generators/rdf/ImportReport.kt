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
   RELATIONSHIP_PARTICIPATION(ReportBucket.EMITTED, "relationships a concept lists in its body without narrowing them"),
   PACKAGE(ReportBucket.EMITTED, "packages"),
   ENUM(ReportBucket.EMITTED, "enums"),
   DEPRECATED(ReportBucket.EMITTED, "deprecated terms, still written with @Deprecated"),
   ENUM_CONSTANT(ReportBucket.EMITTED, "enum constants"),
   SYNTHESIZED_TYPE(ReportBucket.EMITTED, "synthesized semantic types"),
   LINK_AS_MEMBER(ReportBucket.EMITTED, "object properties pointing at an enum, written as concept members"),

   COLLAPSED(ReportBucket.COLLAPSED, "A class that only wraps a value, written as a semantic type, or a property that collapsing made unnecessary"),

   OBJECT_SUBPROPERTY_DROPPED(ReportBucket.DROPPED, "An object property's parent property. Taxi relationships have no hierarchy, so each is imported on its own"),
   INVERSE_DROPPED(ReportBucket.DROPPED, "owl:inverseOf. Both directions are imported as separate relationships"),
   CARDINALITY_ROUNDED(ReportBucket.DROPPED, "A cardinality other than 0 or 1, written as []"),
   CARDINALITY_ZERO(ReportBucket.DROPPED, "A restriction saying a class has no values for a property"),
   NARROWING_DROPPED(ReportBucket.DROPPED, "A restriction on an object property that wasn't imported as a relationship"),
   RESTRICTION_REDUNDANT(ReportBucket.DROPPED, "A restriction that says no more than the class already inherits"),
   REDUNDANT_SUPERCLASS(ReportBucket.DROPPED, "A parent class that is already an ancestor through another parent"),
   UNSUPPORTED_CLASS_EXPRESSION(ReportBucket.DROPPED, "An anonymous class expression (union, intersection, complement, ...)"),
   UNSUPPORTED_RESTRICTION(ReportBucket.DROPPED, "A restriction with no Taxi equivalent"),
   INDIVIDUALS_DROPPED(ReportBucket.DROPPED, "Named individuals of a class that isn't imported as an enum. The individuals are instance data"),
   PARENT_NOT_A_CONCEPT(ReportBucket.DROPPED, "A parent class that became an enum or a semantic type, so can't be inherited by a concept"),
   EQUIVALENT_CLASS_DROPPED(ReportBucket.DROPPED, "owl:equivalentClass between two named classes"),
   DISJOINT_WITH_DROPPED(ReportBucket.DROPPED, "owl:disjointWith, owl:AllDisjointClasses and owl:propertyDisjointWith"),
   PROPERTY_CHAIN_DROPPED(ReportBucket.DROPPED, "owl:propertyChainAxiom"),
   HAS_VALUE_DROPPED(ReportBucket.DROPPED, "owl:hasValue restrictions"),
   SAME_AS_DROPPED(ReportBucket.DROPPED, "owl:sameAs"),
   COMPLEMENT_OF_DROPPED(ReportBucket.DROPPED, "owl:complementOf"),
   TRANSITIVE_PROPERTY_DROPPED(ReportBucket.DROPPED, "owl:TransitiveProperty. The relationship is still written"),
   SYMMETRIC_PROPERTY_DROPPED(ReportBucket.DROPPED, "owl:SymmetricProperty. The relationship is still written"),
   REFLEXIVE_PROPERTY_DROPPED(ReportBucket.DROPPED, "owl:ReflexiveProperty. The relationship is still written"),
   OTHER_PROPERTY_CHARACTERISTIC_DROPPED(ReportBucket.DROPPED, "owl:IrreflexiveProperty, owl:AsymmetricProperty and owl:InverseFunctionalProperty"),
   UNHANDLED_STATEMENT(ReportBucket.DROPPED, "A statement no rule used. Counted so nothing is lost silently"),

   UNDECLARED_TERM(ReportBucket.NEEDS_DECISION, "Referenced, but not declared in the loaded files"),
   PACKAGE_UNASSIGNED(ReportBucket.NEEDS_DECISION, "Terms no loaded ontology defines, put in the default package"),
   PACKAGE_CYCLE(ReportBucket.NEEDS_DECISION, "Packages that depend on each other"),
   UNION_RANGE_DROPPED(ReportBucket.NEEDS_DECISION, "An object property whose range is a union. There's no root concept to point to, so the relationship was written without a target"),
   DOMAIN_NOT_A_CONCEPT(ReportBucket.NEEDS_DECISION, "An object property whose domain became an enum or a semantic type, so it can't take part in the relationship"),
   GENERIC_PROPERTY_AMBIGUOUS(ReportBucket.NEEDS_DECISION, "A class that inherits two synthesized subtypes of the same property, and restates the property itself"),
   GENERIC_PROPERTY_SPLIT(ReportBucket.NEEDS_DECISION, "A datatype property used by unrelated classes, given a synthesized subtype for each"),
   COLLAPSE_SHAPE_MISMATCH(ReportBucket.NEEDS_DECISION, "A collapsed class that doesn't have exactly one value-carrying datatype property"),
   COLLAPSE_CANDIDATE(ReportBucket.NEEDS_DECISION, "A class that only wraps a value, and could be collapsed by adding it to the profile"),
   DOMAIN_MISSING(ReportBucket.NEEDS_DECISION, "An object property with no usable domain, that no class's restrictions use. It's written, but no concept takes part in it"),
   RANGE_MISSING(ReportBucket.NEEDS_DECISION, "A property with no usable range. For an object property, also no restriction names a class it points to"),
   PARTICIPANT_TARGET_MISSING(ReportBucket.NEEDS_DECISION, "A class that uses a relationship with no target, without saying what it points to, so it doesn't take part"),
   PROFILE_SETTING_IGNORED(ReportBucket.NEEDS_DECISION, "A profile setting that no longer has any effect, and can be removed"),
   RANGE_UNMAPPED(ReportBucket.NEEDS_DECISION, "A datatype property whose range has no Taxi equivalent, written as String"),
   RANGE_CONFLICT(ReportBucket.NEEDS_DECISION, "A sub-property that states a different range to its parent. The parent's range is used"),
   MULTIPLE_DOMAINS(ReportBucket.NEEDS_DECISION, "A property with several domains. The first in IRI order is used"),
   MULTIPLE_RANGES(ReportBucket.NEEDS_DECISION, "A property with several ranges. The first in IRI order is used"),
   MULTIPLE_SUPER_PROPERTIES(ReportBucket.NEEDS_DECISION, "A datatype property with several parent properties. The first in IRI order is used"),
   MEMBER_CARDINALITY_CONFLICT(ReportBucket.NEEDS_DECISION, "A restriction that would widen the cardinality a class inherits, so was left out"),
   RELATIONSHIP_REFINEMENT_CONFLICT(ReportBucket.NEEDS_DECISION, "A restriction on a relationship that can't be written as a valid narrowing, so was left out"),
   SUBCLASS_CYCLE(ReportBucket.NEEDS_DECISION, "Classes that are subclasses of each other. One link was left out"),
   SUBPROPERTY_CYCLE(ReportBucket.NEEDS_DECISION, "Properties that are sub-properties of each other. One link was left out"),
   NAME_COLLISION(ReportBucket.NEEDS_DECISION, "Terms that want the same Taxi name"),
   NAME_RESERVED(ReportBucket.NEEDS_DECISION, "A name that is a Taxi keyword or built-in type, so was suffixed with _"),
   NAME_OPAQUE(ReportBucket.NEEDS_DECISION, "A meaningless local name with no label to build a name from"),
   NAME_FROM_LABEL(ReportBucket.NEEDS_DECISION, "A meaningless local name, so the name was built from the label");
}

/**
 * One line of the report.
 *
 * [iris] are the ontology terms behind the line, starting with the term it's about.
 * [taxiNames] are the names the terms were given in Taxi, when they have them.
 * A line about a name collision lists each term, and the name it was given, in the same order.
 */
data class ReportEntry(
   val code: ReportCode,
   val iris: List<String>,
   val detail: String? = null,
   val taxiNames: List<String> = emptyList()
) {
   val bucket: ReportBucket
      get() = code.bucket

   /**
    * The Taxi name, when the line is about one term.
    */
   val taxiName: String?
      get() = taxiNames.singleOrNull()
}

/**
 * Says where every term and axiom in the ontology ended up: emitted, collapsed, dropped, or needing a decision.
 *
 * The entries are the data.  [toText] is one way of reading them.
 */
data class ImportReport(
   val sources: List<String>,
   val entries: List<ReportEntry>,
   /**
    * What changed since the previous import, when there was one.
    */
   val changes: ChangeSummary? = null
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
      }
      appendLine(ReportBucket.entries.joinToString(", ") { "${it.heading.lowercase()} ${entries(it).size}" })
      appendLine()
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
      changes?.let { appendLine(it.toText()) }
   }.trimEnd()

   private fun describe(entry: ReportEntry, codeWidth: Int): String {
      val name = if (entry.taxiNames.isEmpty()) "" else "  -> ${entry.taxiNames.joinToString(", ")}"
      val detail = entry.detail?.let { "  (${oneLine(it)})" } ?: ""
      return "${entry.code.name.padEnd(codeWidth)}  ${entry.iris.joinToString("  /  ")}$name$detail"
   }

   /**
    * Keeps each entry on one line: details can quote an ontology's multi-paragraph notes.
    * The JSON report keeps the detail in full.
    */
   private fun oneLine(detail: String): String {
      val flattened = detail.replace(Regex("\\s+"), " ").trim()
      return if (flattened.length <= MAX_DETAIL_LENGTH) flattened else flattened.take(MAX_DETAIL_LENGTH - 1).trimEnd() + "…"
   }

   private companion object {
      const val MAX_DETAIL_LENGTH = 160
   }
}

/**
 * Collects report lines while an import runs.
 */
internal class ImportReportBuilder {
   private val entries = mutableListOf<ReportEntry>()

   fun add(code: ReportCode, iris: List<String>, detail: String? = null, taxiName: String? = null) {
      entries.add(ReportEntry(code, iris, detail, listOfNotNull(taxiName)))
   }

   fun addWithNames(code: ReportCode, iris: List<String>, taxiNames: List<String>, detail: String? = null) {
      entries.add(ReportEntry(code, iris, detail, taxiNames))
   }

   fun add(code: ReportCode, iri: String, detail: String? = null, taxiName: String? = null) =
      add(code, listOf(iri), detail, taxiName)

   fun addAll(other: ImportReportBuilder) {
      entries.addAll(other.entries)
   }

   fun build(sources: List<String>, changes: ChangeSummary? = null): ImportReport = ImportReport(sources, entries.toList(), changes)
}
