package lang.taxi.generators.rdf

import lang.taxi.ontology.Cardinality
import lang.taxi.types.PrimitiveType
import org.eclipse.rdf4j.model.BNode
import org.eclipse.rdf4j.model.IRI
import org.eclipse.rdf4j.model.vocabulary.OWL
import org.eclipse.rdf4j.model.vocabulary.RDFS

/**
 * The parts of an ontology the importer uses, read out of the RDF statements and keyed by IRI.
 * Everything is in IRI order.
 */
internal class OntologyTerms(
   /**
    * Classes declared in the loaded files, and classes that are referenced but not declared.
    * Both become concepts.
    */
   val allClasses: List<IRI>,
   val classHierarchy: Hierarchy,
   val datatypeProperties: List<IRI>,
   /**
    * Each datatype property's parent property (at most one).
    */
   val propertyHierarchy: Hierarchy,
   /**
    * The Taxi base type of each datatype property that has no parent property and a range Taxi can represent.
    */
   val baseTypes: Map<IRI, PrimitiveType>,
   val functionalProperties: Set<IRI>,
   val valueFacts: Map<IRI, Map<IRI, PropertyFacts>>,
   val linkFacts: Map<IRI, Map<IRI, PropertyFacts>>,
   /**
    * The object properties that can become relationships: those with a domain and a range.
    */
   val relationshipEnds: Map<IRI, RelationshipEnds>
)

/**
 * Reads the classes, properties and restrictions out of an ontology, reporting anything it can't use.
 */
internal class OntologyReading(
   private val graph: OntologyGraph,
   private val report: ImportReportBuilder,
   private val unstated: Cardinality
) {
   private enum class End(val predicate: IRI, val description: String) {
      DOMAIN(RDFS.DOMAIN, "domain"),
      RANGE(RDFS.RANGE, "range");

      val opposite: End
         get() = if (this == DOMAIN) RANGE else DOMAIN
   }

   private val declaredClasses: Set<IRI> = (
      graph.subjectsOfType(OWL.CLASS) + graph.subjectsOfType(RDFS.CLASS) + graph.subjectsWith(RDFS.SUBCLASSOF)
      ).filterNot { graph.isBuiltInClass(it) || graph.isDatatype(it) }
      .toSortedSet(compareBy { it.stringValue() })
   private val undeclaredClasses = sortedSetOf<IRI>(compareBy { it.stringValue() })
   private val reportedUndeclared = mutableSetOf<IRI>()

   private val datatypeProperties = graph.subjectsOfType(OWL.DATATYPEPROPERTY).toSortedSet(compareBy { it.stringValue() })
   private val objectProperties = graph.subjectsOfType(OWL.OBJECTPROPERTY)
      .filterNot { it in datatypeProperties }
      .toSortedSet(compareBy { it.stringValue() })
   private val inferredRanges = mutableMapOf<IRI, IRI>()

   private val valueFacts = mutableMapOf<IRI, MutableMap<IRI, PropertyFacts>>()
   private val linkFacts = mutableMapOf<IRI, MutableMap<IRI, PropertyFacts>>()

   fun read(): OntologyTerms {
      readRestrictions()
      val statedClassParents = declaredClasses.associateWith { classIri ->
         graph.iriObjects(classIri, RDFS.SUBCLASSOF).filter { it != classIri && referenceClass(it, classIri) }
      }
      val (propertyHierarchy, baseTypes) = readDatatypeProperties()
      readDatatypePropertyDomains()
      val relationshipEnds = readObjectProperties()

      // Built last, as reading properties can turn up classes that are referenced but not declared
      val allClasses = (declaredClasses + undeclaredClasses).sortedBy { it.stringValue() }
      val classHierarchy = Hierarchy.build(
         allClasses,
         statedClassParents,
         report,
         ReportCode.SUBCLASS_CYCLE,
         removeRedundantParents = true
      )
      return OntologyTerms(
         allClasses = allClasses,
         classHierarchy = classHierarchy,
         datatypeProperties = datatypeProperties.toList(),
         propertyHierarchy = propertyHierarchy,
         baseTypes = baseTypes,
         functionalProperties = (datatypeProperties + objectProperties).filter { graph.hasType(it, OWL.FUNCTIONALPROPERTY) }.toSet(),
         valueFacts = valueFacts,
         linkFacts = linkFacts,
         relationshipEnds = relationshipEnds
      )
   }

   /**
    * Records that a class is used.  A class that isn't declared in the loaded files is still emitted (as an empty concept),
    * and reported.  Returns false for terms that never become a concept, such as `owl:Thing` and XSD datatypes.
    */
   private fun referenceClass(iri: IRI, referencedBy: IRI): Boolean {
      if (graph.isBuiltInClass(iri) || graph.isDatatype(iri)) {
         return false
      }
      if (iri !in declaredClasses && undeclaredClasses.add(iri)) {
         reportUndeclared(iri, "referenced by ${referencedBy.stringValue()}, emitted as an empty concept")
      }
      return true
   }

   private fun reportUndeclared(iri: IRI, detail: String) {
      if (reportedUndeclared.add(iri)) {
         report.add(ReportCode.UNDECLARED_TERM, iri.stringValue(), detail = detail)
      }
   }

   private fun readRestrictions() {
      declaredClasses.forEach { classIri ->
         graph.otherClassExpressionsOn(classIri).forEach { _ ->
            report.add(ReportCode.UNSUPPORTED_CLASS_EXPRESSION, classIri.stringValue(), detail = "an anonymous superclass that isn't a restriction")
         }
         graph.restrictionsOn(classIri).forEach { restriction ->
            val property = graph.iriObjects(restriction, OWL.ONPROPERTY).firstOrNull()
            if (property == null) {
               report.add(ReportCode.UNSUPPORTED_RESTRICTION, classIri.stringValue(), detail = "a restriction on an anonymous property")
               return@forEach
            }
            val iris = listOf(classIri.stringValue(), property.stringValue())
            if (graph.objects(restriction, OWL.HASVALUE).isNotEmpty()) {
               report.add(ReportCode.UNSUPPORTED_RESTRICTION, iris, detail = "owl:hasValue")
               return@forEach
            }
            val fillerValues = listOf(OWL.ALLVALUESFROM, OWL.SOMEVALUESFROM, OWL.ONCLASS, OWL.ONDATARANGE)
               .flatMap { graph.objects(restriction, it) }
            fillerValues.filterNot { it is IRI }.forEach { _ ->
               report.add(ReportCode.UNSUPPORTED_CLASS_EXPRESSION, iris, detail = "a restriction whose values are an anonymous class or data range")
            }
            val fillers = fillerValues.filterIsInstance<IRI>().filterNot { graph.isBuiltInClass(it) }.distinct()
            val exactly = listOfNotNull(graph.integer(restriction, OWL.CARDINALITY), graph.integer(restriction, OWL.QUALIFIEDCARDINALITY))
            val atLeastOne = if (graph.objects(restriction, OWL.SOMEVALUESFROM).isNotEmpty()) 1 else null
            val facts = PropertyFacts(
               min = (exactly + listOfNotNull(
                  graph.integer(restriction, OWL.MINCARDINALITY),
                  graph.integer(restriction, OWL.MINQUALIFIEDCARDINALITY),
                  atLeastOne
               )).maxOrNull(),
               max = (exactly + listOfNotNull(
                  graph.integer(restriction, OWL.MAXCARDINALITY),
                  graph.integer(restriction, OWL.MAXQUALIFIEDCARDINALITY)
               )).minOrNull(),
               fillers = fillers.sortedBy { it.stringValue() }
            )

            when {
               property in datatypeProperties -> addFacts(valueFacts, classIri, property, facts.copy(fillers = emptyList()))

               property in objectProperties -> {
                  val classFillers = fillers.filter { referenceClass(it, classIri) }
                  addFacts(linkFacts, classIri, property, facts.copy(fillers = classFillers))
               }

               fillers.isNotEmpty() && fillers.all { graph.isDatatype(it) } -> {
                  datatypeProperties.add(property)
                  inferredRanges[property] = fillers.first()
                  reportUndeclared(property, "used in a restriction on ${classIri.stringValue()} with a datatype, so imported as a datatype property")
                  addFacts(valueFacts, classIri, property, facts.copy(fillers = emptyList()))
               }

               else -> reportUndeclared(
                  property,
                  "used in a restriction on ${classIri.stringValue()}, but not declared as a datatype or object property, so the restriction was left out"
               )
            }
         }
      }
   }

   private fun addFacts(
      factsByClass: MutableMap<IRI, MutableMap<IRI, PropertyFacts>>,
      classIri: IRI,
      property: IRI,
      facts: PropertyFacts
   ) {
      val classFacts = factsByClass.getOrPut(classIri) { mutableMapOf() }
      classFacts[property] = classFacts[property]?.combine(facts) ?: facts
   }

   private fun readDatatypeProperties(): Pair<Hierarchy, Map<IRI, PrimitiveType>> {
      val statedParents = datatypeProperties.associateWith { property ->
         val parents = graph.iriObjects(property, RDFS.SUBPROPERTYOF).filter { parent ->
            when {
               parent == property -> false
               parent in datatypeProperties -> true
               parent.namespace == OWL.NAMESPACE || parent in objectProperties -> false
               else -> {
                  reportUndeclared(parent, "parent property of ${property.stringValue()}, which inherits from its own range instead")
                  false
               }
            }
         }
         if (parents.size > 1) {
            report.add(
               ReportCode.MULTIPLE_SUPER_PROPERTIES,
               (listOf(property) + parents).map { it.stringValue() },
               detail = "${property.localName} inherits from ${parents.first().localName}"
            )
         }
         parents.take(1)
      }
      val hierarchy = Hierarchy.build(datatypeProperties, statedParents, report, ReportCode.SUBPROPERTY_CYCLE)

      val effectiveRanges = mutableMapOf<IRI, IRI?>()
      val baseTypes = mutableMapOf<IRI, PrimitiveType>()
      hierarchy.parentsFirst().forEach { property ->
         val ownRange = statedRange(property)
         val parent = hierarchy.parentsOf(property).firstOrNull()
         if (parent != null) {
            val inheritedRange = effectiveRanges[parent]
            if (ownRange != null && ownRange != inheritedRange) {
               report.add(
                  ReportCode.RANGE_CONFLICT,
                  listOf(property.stringValue(), parent.stringValue()),
                  detail = "${property.localName} states ${ownRange.localName}, but ${parent.localName}'s range is ${inheritedRange?.localName ?: "not stated"}. ${parent.localName}'s is used"
               )
            }
            effectiveRanges[property] = inheritedRange
         } else {
            effectiveRanges[property] = ownRange
            val baseType = ownRange?.let { XsdTypes.baseTypeFor(it) }
            when {
               ownRange == null -> report.add(ReportCode.RANGE_MISSING, property.stringValue(), detail = "written as String")
               baseType == null -> report.add(ReportCode.RANGE_UNMAPPED, property.stringValue(), detail = "${ownRange.stringValue()}, written as String")
               else -> baseTypes[property] = baseType
            }
         }
      }
      return hierarchy to baseTypes
   }

   private fun statedRange(property: IRI): IRI? {
      val ranges = (graph.iriObjects(property, RDFS.RANGE) + listOfNotNull(inferredRanges[property]))
         .distinct()
         .sortedBy { it.stringValue() }
      if (ranges.size > 1) {
         report.add(ReportCode.MULTIPLE_RANGES, (listOf(property) + ranges).map { it.stringValue() })
      }
      return ranges.firstOrNull()
   }

   /**
    * A datatype property's domain gets the property as a member, as if the domain class had a restriction on it.
    */
   private fun readDatatypePropertyDomains() {
      datatypeProperties.forEach { property ->
         if (graph.objects(property, RDFS.DOMAIN).any { it is BNode }) {
            report.add(ReportCode.UNSUPPORTED_CLASS_EXPRESSION, property.stringValue(), detail = "an anonymous domain")
         }
         val domains = graph.iriObjects(property, RDFS.DOMAIN).filter { referenceClass(it, property) }
         if (domains.size > 1) {
            report.add(
               ReportCode.MULTIPLE_DOMAINS,
               (listOf(property) + domains).map { it.stringValue() },
               detail = "a member of ${domains.first().localName} only"
            )
         }
         domains.firstOrNull()?.let { domain -> addFacts(valueFacts, domain, property, PropertyFacts()) }
      }
   }

   private fun readObjectProperties(): Map<IRI, RelationshipEnds> {
      val statedParents = objectProperties.associateWith { property ->
         graph.iriObjects(property, RDFS.SUBPROPERTYOF).filter { it != property && it in objectProperties }
      }
      statedParents.forEach { (property, parents) ->
         if (parents.isNotEmpty()) {
            report.add(ReportCode.OBJECT_SUBPROPERTY_DROPPED, (listOf(property) + parents).map { it.stringValue() })
         }
      }
      val hierarchy = Hierarchy.build(objectProperties, statedParents, report, ReportCode.SUBPROPERTY_CYCLE)
      val inverses = readInverses()

      /**
       * A property's own domain (or range).  Failing that, its parent property's, and failing that,
       * the range (or domain) of its inverse.
       */
      fun resolve(property: IRI, end: End, visited: Set<IRI>): IRI? {
         if (property in visited) return null
         statedEnds(property, end).firstOrNull()?.let { return it }
         val seen = visited + property
         hierarchy.parentsOf(property).firstNotNullOfOrNull { resolve(it, end, seen) }?.let { return it }
         return inverses[property].orEmpty().firstNotNullOfOrNull { resolve(it, end.opposite, seen) }
      }

      return objectProperties.mapNotNull { property ->
         End.entries.forEach { end ->
            val stated = statedEnds(property, end)
            if (stated.size > 1) {
               val code = if (end == End.DOMAIN) ReportCode.MULTIPLE_DOMAINS else ReportCode.MULTIPLE_RANGES
               report.add(code, (listOf(property) + stated).map { it.stringValue() }, detail = "${stated.first().localName} is used")
            }
         }
         val domain = resolve(property, End.DOMAIN, emptySet())
         val range = resolve(property, End.RANGE, emptySet())
         if (domain == null) {
            report.add(ReportCode.DOMAIN_MISSING, property.stringValue(), detail = whyMissing(property, End.DOMAIN))
         }
         if (range == null) {
            report.add(ReportCode.RANGE_MISSING, property.stringValue(), detail = whyMissing(property, End.RANGE))
         }
         if (domain == null || range == null) {
            return@mapNotNull null
         }
         referenceClass(domain, property)
         referenceClass(range, property)
         val cardinality = if (graph.hasType(property, OWL.FUNCTIONALPROPERTY)) Cardinality.ZeroOrOne else unstated
         property to RelationshipEnds(domain, range, cardinality)
      }.toMap()
   }

   /**
    * Pairs of object properties that are each other's inverse.  Both directions are imported, without the link between them.
    */
   private fun readInverses(): Map<IRI, List<IRI>> {
      val pairs = objectProperties.flatMap { property ->
         graph.iriObjects(property, OWL.INVERSEOF).filter { it != property }.mapNotNull { inverse ->
            if (inverse in objectProperties) {
               setOf(property, inverse)
            } else {
               reportUndeclared(inverse, "inverse of ${property.stringValue()}")
               null
            }
         }
      }.distinct()
      pairs.forEach { pair ->
         report.add(ReportCode.INVERSE_DROPPED, pair.map { it.stringValue() }.sorted())
      }
      return pairs.flatMap { pair -> pair.map { it to (pair - it).single() } }
         .groupBy({ it.first }, { it.second })
         .mapValues { (_, inverses) -> inverses.sortedBy { it.stringValue() } }
   }

   private fun statedEnds(property: IRI, end: End): List<IRI> =
      graph.iriObjects(property, end.predicate).filterNot { graph.isBuiltInClass(it) || graph.isDatatype(it) }

   private fun whyMissing(property: IRI, end: End): String {
      val stated = graph.objects(property, end.predicate)
      return when {
         stated.contains(OWL.THING) -> "its ${end.description} is owl:Thing, and there is no root concept"
         stated.any { it is BNode } -> "its ${end.description} is an anonymous class expression"
         stated.any { it is IRI && graph.isDatatype(it) } -> "its ${end.description} is a datatype"
         else -> "no ${end.description} is stated, by it, a parent property or an inverse"
      } + ", so no relationship was written"
   }
}
