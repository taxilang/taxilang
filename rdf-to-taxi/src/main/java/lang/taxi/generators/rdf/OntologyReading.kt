package lang.taxi.generators.rdf

import lang.taxi.ontology.Cardinality
import lang.taxi.types.PrimitiveType
import org.eclipse.rdf4j.model.BNode
import org.eclipse.rdf4j.model.IRI
import org.eclipse.rdf4j.model.Resource
import org.eclipse.rdf4j.model.Value
import org.eclipse.rdf4j.model.impl.SimpleValueFactory
import org.eclipse.rdf4j.model.vocabulary.OWL
import org.eclipse.rdf4j.model.vocabulary.RDF
import org.eclipse.rdf4j.model.vocabulary.RDFS
import org.eclipse.rdf4j.model.vocabulary.XSD

/**
 * A class imported as an enum, and its named individuals (the enum's constants), in IRI order.
 */
internal data class EnumClass(val iri: IRI, val constants: List<IRI>)

/**
 * A class imported as a semantic type, because it only wraps a value.
 * [parent] is the collapsed class it inherits from.  When there's none, it inherits [baseType],
 * taken from the range of its value-carrying property.
 */
internal data class CollapsedClass(val iri: IRI, val parent: IRI?, val baseType: PrimitiveType)

/**
 * A subtype of a datatype property's type, made for one class, because unrelated classes use the property.
 * eg: `PersonName` for `fi:Person` and `fi:hasName`.
 */
internal data class SynthesizedType(val owner: IRI, val property: IRI) {
   /**
    * The key a profile uses to rename it: the class IRI and the property IRI, separated by a space.
    */
   val key: String
      get() = "${owner.stringValue()} ${property.stringValue()}"
}

/**
 * The parts of an ontology the importer uses, read out of the RDF statements and keyed by IRI.
 * Everything is in IRI order.
 */
internal class OntologyTerms(
   /**
    * Classes that become concepts: declared classes, and classes that are referenced but not declared,
    * other than those imported as enums or collapsed into semantic types.
    */
   val conceptClasses: List<IRI>,
   /**
    * Parent links between concepts.
    */
   val conceptHierarchy: Hierarchy,
   val enums: List<EnumClass>,
   /**
    * Collapsed classes, with parents ahead of their children.
    */
   val collapsed: List<CollapsedClass>,
   /**
    * The datatype properties that become semantic types.
    */
   val datatypeProperties: List<IRI>,
   /**
    * Each datatype property's parent property (at most one).
    */
   val propertyHierarchy: Hierarchy,
   /**
    * The Taxi base type of each datatype property that has no parent property and a range Taxi can represent.
    */
   val baseTypes: Map<IRI, PrimitiveType>,
   val synthesizedTypes: List<SynthesizedType>,
   /**
    * Datatype properties split into synthesized types, and the classes each was split across.
    */
   val genericSplits: Map<IRI, List<IRI>>,
   val functionalProperties: Set<IRI>,
   val valueFacts: Map<IRI, Map<MemberType, MemberFacts>>,
   val linkFacts: Map<IRI, Map<IRI, PropertyFacts>>,
   /**
    * The relationships to write.  An object property whose domain is a union has one for each member of the union.
    */
   val relationshipEnds: Map<RelationshipKey, RelationshipEnds>
)

/**
 * Reads the classes, properties and restrictions out of an ontology, reporting anything it can't use.
 */
internal class OntologyReading(
   private val graph: OntologyGraph,
   private val profile: RdfImportProfile,
   private val report: ImportReportBuilder,
   private val unstated: Cardinality
) {
   private enum class End(val predicate: IRI, val description: String) {
      DOMAIN(RDFS.DOMAIN, "domain"),
      RANGE(RDFS.RANGE, "range");

      val opposite: End
         get() = if (this == DOMAIN) RANGE else DOMAIN
   }

   /**
    * A domain or range: a named class, or a union of named classes.
    */
   private sealed class EndValue {
      data class Named(val iri: IRI) : EndValue()
      data class Union(val members: List<IRI>) : EndValue()

      /**
       * A range worked out separately for each class whose restrictions use the property.
       * Used when the property is split into one relationship per class, and the classes point at unrelated targets.
       */
      data class PerSource(val targets: Map<IRI, IRI>) : EndValue()
   }

   private val iriOrder = compareBy<IRI> { it.stringValue() }

   private fun iri(value: String): IRI = SimpleValueFactory.getInstance().createIRI(value)

   private val declaredClasses: Set<IRI> = (
      graph.subjectsOfType(OWL.CLASS) + graph.subjectsOfType(RDFS.CLASS) +
         graph.subjectsWith(RDFS.SUBCLASSOF) + graph.subjectsWith(OWL.EQUIVALENTCLASS) + graph.subjectsWith(OWL.ONEOF)
      ).filterNot { graph.isBuiltInClass(it) || graph.isDatatype(it) }
      .toSortedSet(iriOrder)
   private val undeclaredClasses = sortedSetOf(iriOrder)
   private val reportedUndeclared = mutableSetOf<IRI>()

   private val datatypeProperties = graph.subjectsOfType(OWL.DATATYPEPROPERTY).toSortedSet(iriOrder)
   private val objectProperties = graph.subjectsOfType(OWL.OBJECTPROPERTY)
      .filterNot { it in datatypeProperties }
      .toSortedSet(iriOrder)
   private val functionalProperties = (datatypeProperties + objectProperties).filter { graph.hasType(it, OWL.FUNCTIONALPROPERTY) }.toSet()
   private val inferredRanges = mutableMapOf<IRI, IRI>()

   private val enumClasses: Map<IRI, EnumClass> = readEnums()
   private lateinit var collapsedClasses: Set<IRI>

   /**
    * Object properties that link to an enum or a collapsed class, and the class they link to.
    */
   private val valueLinkTargets = mutableMapOf<IRI, IRI>()

   private val valueFacts = mutableMapOf<IRI, MutableMap<MemberType, MemberFacts>>()
   private val linkFacts = mutableMapOf<IRI, MutableMap<IRI, PropertyFacts>>()

   fun read(): OntologyTerms {
      checkProfileEntries()
      readDroppedAxioms()

      val statedClassParents = declaredClasses.associateWith { classIri -> readSuperclasses(classIri) }
      val hierarchyOfDeclaredClasses = Hierarchy.build(
         declaredClasses + undeclaredClasses,
         statedClassParents,
         report,
         ReportCode.SUBCLASS_CYCLE,
         removeRedundantParents = true
      )
      collapsedClasses = readCollapsedClasses(hierarchyOfDeclaredClasses)

      val (propertyHierarchy, baseTypes) = readDatatypeProperties()
      readDatatypePropertyDomains()
      val relationshipEnds = readObjectProperties(hierarchyOfDeclaredClasses)

      // Classes found while reading properties are referenced but not declared, so have no parents of their own
      val classHierarchy = hierarchyOfDeclaredClasses.withTerms(undeclaredClasses)
      val conceptClasses = (declaredClasses + undeclaredClasses)
         .filterNot { it in enumClasses || it in collapsedClasses }
         .sortedWith(iriOrder)
      val conceptHierarchy = conceptHierarchy(classHierarchy, conceptClasses.toSet())

      val collapsed = collapsedTypes(classHierarchy, propertyHierarchy, baseTypes)
      val droppedValueProperties = valuePropertiesToDrop(collapsed.second, propertyHierarchy)
      val emittedDatatypeProperties = datatypeProperties.filterNot { it in droppedValueProperties }

      val genericSplits = splitGenericProperties(emittedDatatypeProperties, conceptClasses, conceptHierarchy)
      reportCollapseCandidates(conceptClasses, conceptHierarchy, relationshipEnds)
      reportDroppedIndividuals()

      return OntologyTerms(
         conceptClasses = conceptClasses,
         conceptHierarchy = conceptHierarchy,
         enums = enumClasses.values.sortedWith(compareBy(iriOrder) { it.iri }),
         collapsed = collapsed.first,
         datatypeProperties = emittedDatatypeProperties,
         propertyHierarchy = propertyHierarchy,
         baseTypes = baseTypes,
         synthesizedTypes = genericSplits.flatMap { (property, owners) -> owners.map { SynthesizedType(it, property) } },
         genericSplits = genericSplits,
         functionalProperties = functionalProperties,
         valueFacts = valueFacts.filterKeys { it in conceptClasses },
         linkFacts = linkFacts.filterKeys { it in conceptClasses },
         relationshipEnds = relationshipEnds
      )
   }

   /**
    * Every class, property or individual the profile names in `enums`, `collapse` or `keepGeneric` must be in the ontology.
    */
   private fun checkProfileEntries() {
      val stale = listOf("enums" to profile.enums, "collapse" to profile.collapse, "keepGeneric" to profile.keepGeneric)
         .flatMap { (setting, iris) -> iris.filterNot { graph.mentions(iri(it)) }.map { "$setting: $it" } }
      val inBoth = profile.enums.intersect(profile.collapse.toSet()).map { "enums and collapse: $it" }
      val fallbacks = listOfNotNull(profile.missingDomain?.let { "missingDomain" to it }, profile.missingRange?.let { "missingRange" to it })
      val staleFallbacks = fallbacks.filterNot { (_, fallback) -> graph.mentions(iri(fallback)) }.map { (setting, fallback) -> "$setting: $fallback" }
      val fallbacksNotConcepts = fallbacks.filter { (_, fallback) -> fallback in profile.enums || fallback in profile.collapse }
         .map { (setting, fallback) -> "$setting: $fallback is an enum or a collapsed class, so can't be the end of a relationship" }
      if (stale.isNotEmpty() || inBoth.isNotEmpty() || staleFallbacks.isNotEmpty() || fallbacksNotConcepts.isNotEmpty()) {
         val problems = ((stale + staleFallbacks).map { "$it isn't in the ontology" } + inBoth.map { "$it is listed as both" } + fallbacksNotConcepts)
         throw RdfImportException("The import profile doesn't match the ontology:\n" + problems.joinToString("\n") { " - $it" })
      }
   }

   /**
    * Records that a class is used.  A class that isn't declared in the loaded files is still emitted (as an empty concept),
    * and reported.  Returns false for terms that never become a declaration, such as `owl:Thing` and XSD datatypes.
    */
   private fun referenceClass(iri: IRI, referencedBy: IRI): Boolean {
      if (graph.isBuiltInClass(iri) || graph.isDatatype(iri)) {
         return false
      }
      if (iri !in declaredClasses && iri !in enumClasses && undeclaredClasses.add(iri)) {
         reportUndeclared(iri, "referenced by ${referencedBy.stringValue()}, emitted as an empty concept")
      }
      return true
   }

   private fun reportUndeclared(iri: IRI, detail: String) {
      if (reportedUndeclared.add(iri)) {
         report.add(ReportCode.UNDECLARED_TERM, iri.stringValue(), detail = detail)
      }
   }

   private fun isValueClass(iri: IRI) = iri in enumClasses || iri in collapsedClasses

   /**
    * Axioms that only a reasoner can use.  Taxi has no equivalent, so they're counted, one count per kind of axiom.
    */
   private fun readDroppedAxioms() {
      graph.statementsWith(OWL.DISJOINTWITH).forEach { statement ->
         report.add(ReportCode.DISJOINT_WITH_DROPPED, listOf(statement.subject.stringValue(), statement.`object`.stringValue()))
      }
      graph.statementsWith(OWL.PROPERTYDISJOINTWITH).forEach { statement ->
         report.add(ReportCode.DISJOINT_WITH_DROPPED, listOf(statement.subject.stringValue(), statement.`object`.stringValue()))
      }
      graph.model.filter(null, RDF.TYPE, OWL.ALLDISJOINTCLASSES).subjects().toList().forEach { node ->
         val members = graph.objects(node, OWL.MEMBERS).flatMap { graph.list(it) }
         report.add(ReportCode.DISJOINT_WITH_DROPPED, members.map { it.stringValue() }, detail = "owl:AllDisjointClasses")
         graph.markUsed(node)
      }
      graph.statementsWith(OWL.PROPERTYCHAINAXIOM).forEach { statement ->
         val chain = graph.list(statement.`object`)
         report.add(ReportCode.PROPERTY_CHAIN_DROPPED, (listOf(statement.subject) + chain).map { it.stringValue() })
         graph.markUsed(statement)
      }
      graph.statementsWith(OWL.SAMEAS).forEach { statement ->
         report.add(ReportCode.SAME_AS_DROPPED, listOf(statement.subject.stringValue(), statement.`object`.stringValue()))
      }
      listOf(
         OWL.TRANSITIVEPROPERTY to ReportCode.TRANSITIVE_PROPERTY_DROPPED,
         OWL.SYMMETRICPROPERTY to ReportCode.SYMMETRIC_PROPERTY_DROPPED,
         OWL.REFLEXIVEPROPERTY to ReportCode.REFLEXIVE_PROPERTY_DROPPED,
         OWL.IRREFLEXIVEPROPERTY to ReportCode.OTHER_PROPERTY_CHARACTERISTIC_DROPPED,
         OWL.ASYMMETRICPROPERTY to ReportCode.OTHER_PROPERTY_CHARACTERISTIC_DROPPED,
         OWL.INVERSEFUNCTIONALPROPERTY to ReportCode.OTHER_PROPERTY_CHARACTERISTIC_DROPPED
      ).forEach { (characteristic, code) ->
         graph.subjectsOfType(characteristic).forEach { property ->
            report.add(code, property.stringValue(), detail = characteristic.localName)
         }
      }
   }

   /**
    * Classes the profile lists as enums, and classes defined by listing their members (`owl:oneOf`).
    */
   private fun readEnums(): Map<IRI, EnumClass> {
      val oneOfLists = (graph.subjectsWith(OWL.ONEOF) + graph.subjectsWith(OWL.EQUIVALENTCLASS))
         .distinct()
         .associateWith { classIri ->
            val direct = graph.model.filter(classIri, OWL.ONEOF, null).objects()
            val viaEquivalent = graph.model.filter(classIri, OWL.EQUIVALENTCLASS, null).objects()
               .filterIsInstance<BNode>()
               .flatMap { node -> graph.model.filter(node, OWL.ONEOF, null).objects() }
            (direct + viaEquivalent).toList()
         }
         .filterValues { it.isNotEmpty() }
      val pinned = profile.enums.map { iri(it) }
      return (pinned + oneOfLists.keys).distinct().sortedWith(iriOrder).associateWith { classIri ->
         val listed = oneOfLists[classIri].orEmpty().flatMap { graph.list(it) }
         val typed = if (classIri in pinned) graph.subjectsOfType(classIri) else emptyList()
         val constants = (listed.filterIsInstance<IRI>() + typed).distinct().sortedWith(iriOrder)
         constants.forEach { constant ->
            graph.hasType(constant, OWL.NAMEDINDIVIDUAL)
            graph.hasType(constant, classIri)
         }
         EnumClass(classIri, constants)
      }
   }

   /**
    * A class's named parents.  Restrictions among its superclasses are read into the class's facts.
    * A defined class (`owl:equivalentClass` with an intersection) is read as if its parts were written as superclasses.
    */
   private fun readSuperclasses(classIri: IRI): List<IRI> {
      val parents = mutableListOf<IRI>()
      fun visit(value: Value) {
         when (value) {
            is IRI -> if (value != classIri && referenceClass(value, classIri)) parents.add(value)
            is Resource -> when (val expression = graph.classExpression(value)) {
               is ClassExpression.Restriction -> readRestriction(classIri, expression.node)
               is ClassExpression.Intersection -> {
                  expression.members.forEach { visit(it) }
                  graph.markUsed(expression.node)
               }
               else -> dropClassExpression(expression, listOf(classIri), "a parent of ${classIri.localName}")
            }
            else -> Unit
         }
      }
      graph.objects(classIri, RDFS.SUBCLASSOF).forEach { visit(it) }
      graph.objects(classIri, OWL.EQUIVALENTCLASS).forEach { equivalent ->
         when {
            equivalent is IRI -> if (equivalent != classIri) {
               report.add(ReportCode.EQUIVALENT_CLASS_DROPPED, listOf(classIri.stringValue(), equivalent.stringValue()))
            }
            equivalent is Resource -> when (val expression = graph.classExpression(equivalent)) {
               // Read as an enum
               is ClassExpression.OneOf -> graph.markUsed(expression.node)
               is ClassExpression.Union, is ClassExpression.Complement, is ClassExpression.Other ->
                  dropClassExpression(expression, listOf(classIri), "the definition of ${classIri.localName}")
               else -> visit(equivalent)
            }
         }
      }
      // A class defined by listing its members is read as an enum
      graph.objects(classIri, OWL.ONEOF)
      return parents
   }

   /**
    * Reports an anonymous class that can't be used, and marks its statements as used.
    */
   private fun dropClassExpression(expression: ClassExpression, iris: List<IRI>, where: String) {
      val iriStrings = iris.map { it.stringValue() }
      when (expression) {
         is ClassExpression.Complement -> report.add(ReportCode.COMPLEMENT_OF_DROPPED, iriStrings, detail = "in $where")
         is ClassExpression.Union -> report.add(ReportCode.UNSUPPORTED_CLASS_EXPRESSION, iriStrings, detail = "a union in $where")
         is ClassExpression.Intersection -> report.add(ReportCode.UNSUPPORTED_CLASS_EXPRESSION, iriStrings, detail = "an intersection in $where")
         is ClassExpression.OneOf -> report.add(ReportCode.UNSUPPORTED_CLASS_EXPRESSION, iriStrings, detail = "a list of individuals in $where")
         is ClassExpression.Restriction -> report.add(ReportCode.UNSUPPORTED_CLASS_EXPRESSION, iriStrings, detail = "a restriction in $where")
         is ClassExpression.Other -> report.add(ReportCode.UNSUPPORTED_CLASS_EXPRESSION, iriStrings, detail = "an anonymous class in $where")
      }
      graph.markUsed(expression.node)
   }

   private fun readRestriction(classIri: IRI, restriction: Resource) {
      graph.markUsed(restriction)
      val property = graph.iriObjects(restriction, OWL.ONPROPERTY).firstOrNull()
      if (property == null) {
         report.add(ReportCode.UNSUPPORTED_RESTRICTION, classIri.stringValue(), detail = "a restriction on an anonymous property")
         return
      }
      val iris = listOf(classIri.stringValue(), property.stringValue())
      if (graph.objects(restriction, OWL.HASVALUE).isNotEmpty()) {
         report.add(ReportCode.HAS_VALUE_DROPPED, iris)
         return
      }
      val fillerValues = listOf(OWL.ALLVALUESFROM, OWL.SOMEVALUESFROM, OWL.ONCLASS, OWL.ONDATARANGE)
         .flatMap { graph.objects(restriction, it) }
      fillerValues.filterIsInstance<Resource>().filterNot { it is IRI }.forEach { node ->
         dropClassExpression(graph.classExpression(node), listOf(classIri, property), "a restriction's values")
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
         fillers = fillers.sortedWith(iriOrder)
      )

      when {
         property in datatypeProperties -> addValueFacts(classIri, MemberType.OfProperty(property), facts, property)

         property in objectProperties -> {
            val classFillers = fillers.filter { referenceClass(it, classIri) }
            val classFacts = linkFacts.getOrPut(classIri) { mutableMapOf() }
            val withFillers = facts.copy(fillers = classFillers)
            classFacts[property] = classFacts[property]?.combine(withFillers) ?: withFillers
         }

         fillers.isNotEmpty() && fillers.all { graph.isDatatype(it) } -> {
            datatypeProperties.add(property)
            inferredRanges[property] = fillers.first()
            reportUndeclared(property, "used in a restriction on ${classIri.stringValue()} with a datatype, so imported as a datatype property")
            addValueFacts(classIri, MemberType.OfProperty(property), facts, property)
         }

         else -> reportUndeclared(
            property,
            "used in a restriction on ${classIri.stringValue()}, but not declared as a datatype or object property, so the restriction was left out"
         )
      }
   }

   private fun addValueFacts(classIri: IRI, type: MemberType, facts: PropertyFacts, property: IRI) {
      val memberFacts = MemberFacts(facts.copy(fillers = emptyList()), property in functionalProperties, property.stringValue())
      val classFacts = valueFacts.getOrPut(classIri) { mutableMapOf() }
      classFacts[type] = classFacts[type]?.combine(memberFacts) ?: memberFacts
   }

   /**
    * The classes the profile lists in `collapse`, and every class that inherits from one of them.
    */
   private fun readCollapsedClasses(hierarchy: Hierarchy): Set<IRI> {
      val pinned = profile.collapse.map { iri(it) }.toSet()
      return (declaredClasses + undeclaredClasses)
         .filter { classIri -> classIri in pinned || hierarchy.ancestors(classIri).any { it in pinned } }
         .toSortedSet(iriOrder)
   }

   /**
    * Keeps the links between concepts.  A link between a concept and an enum or collapsed class can't be expressed, so is reported.
    */
   private fun conceptHierarchy(classHierarchy: Hierarchy, concepts: Set<IRI>): Hierarchy {
      classHierarchy.parents.forEach { (child, parents) ->
         parents.forEach { parent ->
            val bothCollapsed = child in collapsedClasses && parent in collapsedClasses
            if (!bothCollapsed && (child in concepts) != (parent in concepts) || (child in enumClasses || parent in enumClasses)) {
               report.add(
                  ReportCode.PARENT_NOT_A_CONCEPT,
                  listOf(child.stringValue(), parent.stringValue()),
                  detail = "${child.localName} can't inherit ${parent.localName}, as only one of them is a concept"
               )
            }
         }
      }
      return classHierarchy.restrictedTo(concepts)
   }

   /**
    * The semantic type each collapsed class becomes.  A collapsed class inherits from its collapsed parent.
    * One with no collapsed parent inherits the base type of its one value-carrying datatype property.
    * Returns the collapsed classes, parents first, and the value-carrying property of each.
    */
   private fun collapsedTypes(
      classHierarchy: Hierarchy,
      propertyHierarchy: Hierarchy,
      baseTypes: Map<IRI, PrimitiveType>
   ): Pair<List<CollapsedClass>, Map<IRI, IRI>> {
      val valueProperties = mutableMapOf<IRI, IRI>()
      val collapsed = classHierarchy.parentsFirst().filter { it in collapsedClasses }.map { classIri ->
         val parent = classHierarchy.parentsOf(classIri).firstOrNull { it in collapsedClasses }
         if (parent != null) {
            CollapsedClass(classIri, parent, PrimitiveType.STRING)
         } else {
            val candidates = valueFacts[classIri].orEmpty().keys.filterIsInstance<MemberType.OfProperty>().map { it.property }
               .sortedWith(iriOrder)
            if (candidates.size != 1) {
               report.add(
                  ReportCode.COLLAPSE_SHAPE_MISMATCH,
                  (listOf(classIri) + candidates).map { it.stringValue() },
                  detail = if (candidates.isEmpty()) {
                     "${classIri.localName} has no datatype property to take its value from, so it inherits String"
                  } else {
                     "${classIri.localName} has several datatype properties, so its value is taken from ${candidates.first().localName}"
                  }
               )
            }
            val valueProperty = candidates.firstOrNull()
            valueProperty?.let { valueProperties[classIri] = it }
            val baseType = valueProperty?.let { property ->
               val root = (listOf(property) + propertyHierarchy.ancestors(property)).last()
               baseTypes[root]
            } ?: PrimitiveType.STRING
            CollapsedClass(classIri, null, baseType)
         }
      }
      return collapsed to valueProperties
   }

   /**
    * A collapsed class's value-carrying property produces no declaration of its own, unless something
    * other than a collapsed class uses it, or another property inherits from it.
    */
   private fun valuePropertiesToDrop(valueProperties: Map<IRI, IRI>, propertyHierarchy: Hierarchy): Set<IRI> {
      return valueProperties.values.distinct().filter { property ->
         val users = valueFacts.filterValues { facts -> MemberType.OfProperty(property) in facts }.keys
         val usedOnlyByCollapsed = users.all { it in collapsedClasses }
         val hasChildren = propertyHierarchy.parents.any { (_, parents) -> property in parents }
         usedOnlyByCollapsed && !hasChildren
      }.onEach { property ->
         report.add(ReportCode.COLLAPSED, property.stringValue(), detail = "the value of a collapsed class, so has no declaration of its own")
         graph.markUsed(property)
      }.toSet()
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
         .sortedWith(iriOrder)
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
         graph.objects(property, RDFS.DOMAIN).filterIsInstance<Resource>().filterNot { it is IRI }.forEach { node ->
            dropClassExpression(graph.classExpression(node), listOf(property), "the domain of ${property.localName}")
         }
         val domains = graph.iriObjects(property, RDFS.DOMAIN).filter { referenceClass(it, property) }
         if (domains.size > 1) {
            report.add(
               ReportCode.MULTIPLE_DOMAINS,
               (listOf(property) + domains).map { it.stringValue() },
               detail = "a member of ${domains.first().localName} only"
            )
         }
         domains.firstOrNull()?.let { domain -> addValueFacts(domain, MemberType.OfProperty(property), PropertyFacts(), property) }
      }
   }

   private fun readObjectProperties(classHierarchy: Hierarchy): Map<RelationshipKey, RelationshipEnds> {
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
      val statedEnds = objectProperties.associateWith { property -> End.entries.associateWith { end -> statedEnd(property, end) } }

      /**
       * A property's own domain (or range).  Failing that, its parent property's, and failing that,
       * the range (or domain) of its inverse.
       */
      fun resolve(property: IRI, end: End, visited: Set<IRI>): EndValue? {
         if (property in visited) return null
         statedEnds[property]?.get(end)?.let { return it }
         val seen = visited + property
         hierarchy.parentsOf(property).firstNotNullOfOrNull { resolve(it, end, seen) }?.let { return it }
         return inverses[property].orEmpty().firstNotNullOfOrNull { resolve(it, end.opposite, seen) }
      }

      val relationships = mutableListOf<RelationshipEnds>()
      val fallbackDomain = profile.missingDomain?.let { EndValue.Named(iri(it)) }
      val fallbackRange = profile.missingRange?.let { EndValue.Named(iri(it)) }
      objectProperties.forEach { property ->
         val stated = resolve(property, End.DOMAIN, emptySet())
         val statedRange = resolve(property, End.RANGE, emptySet())
         val iris = listOf(property.stringValue())

         // Many ontologies (eg: FIBO, QUDT) leave the domain or range off a property, and only use it in restrictions.
         // Then the classes whose restrictions use it say where it starts, and what it points at.
         // A link to an enum or a collapsed class is a member, not a relationship, so needs neither.
         val linksToValue = statedRange is EndValue.Named && isValueClass(statedRange.iri)
         val restrictedBy = if (linksToValue) emptyList() else restrictingClasses(property)
         val inferredDomain = if (stated == null && restrictedBy.isNotEmpty()) inferDomain(property, restrictedBy, classHierarchy) else null
         val resolvedDomain = stated ?: inferredDomain
         val resolvedRange = statedRange
            ?: if (restrictedBy.isNotEmpty()) inferRange(property, resolvedDomain, restrictedBy, classHierarchy) else null

         // The profile can name a class to use when the ontology doesn't give a usable domain or range
         val domain = resolvedDomain ?: fallbackDomain?.also { fallback ->
            report.add(ReportCode.DOMAIN_MISSING, iris, detail = "${whyMissingPrefix(property, End.DOMAIN)}, so the profile's missingDomain (${fallback.iri.localName}) was used")
         }
         val range = when {
            resolvedRange is EndValue.Union && fallbackRange != null -> fallbackRange.also { fallback ->
               report.add(
                  ReportCode.UNION_RANGE_DROPPED,
                  (listOf(property) + resolvedRange.members).map { it.stringValue() },
                  detail = "its range is a union, so the profile's missingRange (${fallback.iri.localName}) was used"
               )
            }
            resolvedRange == null && fallbackRange != null -> fallbackRange.also { fallback ->
               report.add(ReportCode.RANGE_MISSING, iris, detail = "${whyMissingPrefix(property, End.RANGE)}, so the profile's missingRange (${fallback.iri.localName}) was used")
            }
            else -> resolvedRange
         }
         val functional = property in functionalProperties
         val cardinality = if (functional) Cardinality.ZeroOrOne else unstated
         val sources = when (domain) {
            is EndValue.Named -> listOf(domain.iri)
            is EndValue.Union -> domain.members
            // Only a range is worked out per class
            is EndValue.PerSource, null -> emptyList()
         }

         when {
            range is EndValue.Union -> {
               report.add(
                  ReportCode.UNION_RANGE_DROPPED,
                  (listOf(property) + range.members).map { it.stringValue() },
                  detail = "its range is a union, and there is no root concept to point to, so no relationship was written"
               )
               graph.markUsed(property)
            }

            range is EndValue.Named && isValueClass(range.iri) -> {
               // A link to an enum or a collapsed class is a value, so it becomes a member of the domain, not a relationship
               valueLinkTargets[property] = range.iri
               referenceClass(range.iri, property)
               sources.filter { referenceClass(it, property) && !isValueClass(it) }.forEach { source ->
                  addLinkAsMember(source, property, range.iri, PropertyFacts())
               }
               if (range.iri in collapsedClasses) {
                  report.add(ReportCode.COLLAPSED, property.stringValue(), detail = "links to ${range.iri.localName}, which is collapsed, so it becomes a member")
               } else {
                  report.add(ReportCode.LINK_AS_MEMBER, property.stringValue(), detail = "links to the enum ${range.iri.localName}")
               }
               graph.markUsed(property)
            }

            range == null || domain == null -> {
               if (domain == null) {
                  report.add(ReportCode.DOMAIN_MISSING, property.stringValue(), detail = whyMissing(property, End.DOMAIN))
               }
               if (range == null) {
                  report.add(ReportCode.RANGE_MISSING, property.stringValue(), detail = whyMissing(property, End.RANGE))
               }
               graph.markUsed(property)
            }

            else -> {
               fun targetFor(source: IRI): IRI? = when (range) {
                  is EndValue.Named -> range.iri
                  is EndValue.PerSource -> range.targets[source]
                  is EndValue.Union, null -> null
               }
               val conceptSources = sources.filter { source ->
                  referenceClass(source, property)
                  if (isValueClass(source)) {
                     report.add(
                        ReportCode.DOMAIN_NOT_A_CONCEPT,
                        listOf(property.stringValue(), source.stringValue()),
                        detail = "${source.localName} is an enum or a collapsed class, so can't be the source of a relationship"
                     )
                  }
                  !isValueClass(source)
               }.filter { source ->
                  // Only possible when each class's target was worked out from its own restrictions
                  (targetFor(source) != null).also { found ->
                     if (!found) {
                        report.add(
                           ReportCode.RANGE_MISSING,
                           listOf(property.stringValue(), source.stringValue()),
                           detail = "${source.localName}'s restrictions on ${property.localName} don't name a class, so no relationship was written from it"
                        )
                     }
                  }
               }
               conceptSources.mapNotNull(::targetFor).distinct().forEach { referenceClass(it, property) }
               if (conceptSources.size > 1 && stated != null) {
                  report.add(
                     ReportCode.UNION_DOMAIN_SPLIT,
                     (listOf(property) + conceptSources).map { it.stringValue() },
                     detail = "one relationship for each member of the union"
                  )
               }
               conceptSources.forEach { source ->
                  val key = RelationshipKey(property, if (conceptSources.size > 1) source else null)
                  relationships.add(RelationshipEnds(key, source, targetFor(source)!!, cardinality))
               }
               if (conceptSources.isEmpty()) {
                  graph.markUsed(property)
               }
            }
         }
      }
      routeLinksToValueClasses()
      return relationships.sortedWith(compareBy({ it.key.property.stringValue() }, { it.key.unionMember?.stringValue() ?: "" }))
         .associateBy { it.key }
   }

   /**
    * Restrictions on an object property that links to an enum or a collapsed class become members, rather than narrowings.
    * The member's type is the restriction's class (eg: `owl:onClass fi:Isin`) when that is an enum or collapsed class,
    * otherwise the property's range.
    */
   private fun routeLinksToValueClasses() {
      linkFacts.forEach { (classIri, facts) ->
         val valueLinks = facts.keys.filter { property -> valueLinkTargetOf(property) != null }
         valueLinks.forEach { property ->
            val propertyFacts = facts.getValue(property)
            val range = valueLinkTargetOf(property)!!
            val target = propertyFacts.fillers.firstOrNull { isValueClass(it) } ?: range
            addLinkAsMember(classIri, property, target, propertyFacts)
            facts.remove(property)
         }
      }
   }

   private fun valueLinkTargetOf(property: IRI): IRI? = valueLinkTargets[property]

   private fun addLinkAsMember(classIri: IRI, property: IRI, target: IRI, facts: PropertyFacts) {
      addValueFacts(classIri, MemberType.OfClass(target), facts, property)
   }

   /**
    * A domain or range as the property states it.  A union is kept, and other anonymous classes are reported and ignored.
    * When several named classes are stated, the first in IRI order is used, and the rest reported.
    */
   private fun statedEnd(property: IRI, end: End): EndValue? {
      val values = graph.objects(property, end.predicate)
      val named = values.filterIsInstance<IRI>().filterNot { graph.isBuiltInClass(it) || graph.isDatatype(it) }.sortedWith(iriOrder)
      if (named.size > 1) {
         val code = if (end == End.DOMAIN) ReportCode.MULTIPLE_DOMAINS else ReportCode.MULTIPLE_RANGES
         report.add(code, (listOf(property) + named).map { it.stringValue() }, detail = "${named.first().localName} is used")
      }
      val unions = values.filterIsInstance<Resource>().filterNot { it is IRI }.mapNotNull { node ->
         when (val expression = graph.classExpression(node)) {
            is ClassExpression.Union -> {
               graph.markUsed(node)
               EndValue.Union(
                  expression.members.filterIsInstance<IRI>().filterNot { graph.isBuiltInClass(it) }.sortedWith(iriOrder)
               )
            }
            else -> {
               dropClassExpression(expression, listOf(property), "the ${end.description} of ${property.localName}")
               null
            }
         }
      }
      return named.firstOrNull()?.let { EndValue.Named(it) } ?: unions.firstOrNull()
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
         .mapValues { (_, inverses) -> inverses.sortedWith(iriOrder) }
   }

   /**
    * The concepts whose own restrictions use an object property, in IRI order.
    */
   private fun restrictingClasses(property: IRI): List<IRI> =
      linkFacts.filterValues { facts -> property in facts }.keys
         .filterNot { isValueClass(it) }
         .sortedWith(iriOrder)

   /**
    * The classes at the top of each line of inheritance: those with no ancestor among [classes].
    * The others inherit the relationship from one of these, and narrow it.
    */
   private fun topmost(classes: List<IRI>, hierarchy: Hierarchy): List<IRI> =
      classes.filter { candidate -> classes.none { other -> other != candidate && other in hierarchy.ancestors(candidate) } }

   /**
    * The most specific class that each of [classes] is, or inherits from.  Null when they share none.
    * A class can have several parents, so several classes can be equally specific: the first in IRI order is used.
    */
   private fun commonParent(classes: Collection<IRI>, hierarchy: Hierarchy): IRI? {
      if (classes.isEmpty()) return null
      val shared = classes
         .map { setOf(it) + hierarchy.ancestors(it) }
         .reduce { common, next -> common intersect next }
         .filterNot { isValueClass(it) }
      return shared
         .filter { candidate -> shared.none { other -> other != candidate && candidate in hierarchy.ancestors(other) } }
         .minWithOrNull(iriOrder)
   }

   /**
    * Where a property with no stated domain starts, worked out from the classes whose restrictions use it.
    * That's the most specific class they all inherit from.  When they share no class, the property becomes one
    * relationship for each class at the top of a line of inheritance, as if its domain were a union of them.
    * Their subclasses' restrictions narrow those relationships.
    *
    * This is reported among what was emitted, not as needing a decision: in ontologies like FIBO, hundreds of properties
    * are written this way, and listing each as a decision would hide the lines that really need one.
    * The rule itself is a judgement call, and may change.
    */
   private fun inferDomain(property: IRI, restrictedBy: List<IRI>, hierarchy: Hierarchy): EndValue {
      val iris = (listOf(property) + restrictedBy).map { it.stringValue() }
      val parent = commonParent(restrictedBy, hierarchy)
      return if (parent != null) {
         report.add(
            ReportCode.DOMAIN_INFERRED,
            iris,
            detail = "starts from ${parent.localName}, the most specific class shared by the classes whose restrictions use it"
         )
         EndValue.Named(parent)
      } else {
         val tops = topmost(restrictedBy, hierarchy)
         report.add(
            ReportCode.DOMAIN_INFERRED,
            iris,
            detail = "the classes whose restrictions use it share no class, so one relationship from each of " +
               tops.joinToString(", ") { it.localName }
         )
         EndValue.Union(tops)
      }
   }

   /**
    * What a property with no stated range points at, worked out from the classes its restrictions name.
    * That's the most specific class they all inherit from.  When the property was split (see [inferDomain]),
    * and the classes named share no class, each relationship points at the most specific class named by the
    * restrictions of its source and the source's subclasses.  Null when the restrictions name no class at all.
    */
   private fun inferRange(property: IRI, domain: EndValue?, restrictedBy: List<IRI>, hierarchy: Hierarchy): EndValue? {
      fun fillersOf(classIri: IRI) = linkFacts[classIri]?.get(property)?.fillers.orEmpty().filterNot { isValueClass(it) }
      val allFillers = restrictedBy.flatMap(::fillersOf).distinct()
      val iris = (listOf(property) + allFillers).map { it.stringValue() }
      commonParent(allFillers, hierarchy)?.let { target ->
         report.add(
            ReportCode.RANGE_INFERRED,
            iris,
            detail = "points at ${target.localName}, the most specific class shared by the classes its restrictions name"
         )
         return EndValue.Named(target)
      }
      if (domain !is EndValue.Union || domain.members != topmost(restrictedBy, hierarchy)) return null
      val targets = domain.members.mapNotNull { source ->
         val line = restrictedBy.filter { hierarchy.isSameOrDescendant(it, source) }
         commonParent(line.flatMap(::fillersOf).distinct(), hierarchy)?.let { source to it }
      }.toMap()
      if (targets.isEmpty()) return null
      report.add(
         ReportCode.RANGE_INFERRED,
         iris,
         detail = "the classes its restrictions name share no class, so each relationship points at the class its own restrictions name"
      )
      return EndValue.PerSource(targets)
   }

   private fun whyMissing(property: IRI, end: End): String = whyMissingPrefix(property, end) + ", so no relationship was written"

   private fun whyMissingPrefix(property: IRI, end: End): String {
      val stated = graph.objects(property, end.predicate)
      return when {
         stated.contains(OWL.THING) -> "its ${end.description} is owl:Thing, and there is no root concept"
         stated.any { it is Resource && it !is IRI } -> "its ${end.description} is an anonymous class expression"
         stated.any { it is IRI && graph.isDatatype(it) } -> "its ${end.description} is a datatype"
         else -> "no ${end.description} is stated, by it, a parent property or an inverse"
      }
   }

   /**
    * A datatype property is generic when unrelated classes use it: none of them inherits from another.
    * Each of those classes gets a synthesized subtype of the property's type (eg: `PersonName` and `LegalEntityName`),
    * and its descendants use the same subtype.  The profile's `keepGeneric` turns this off for a property.
    *
    * Returns each property that was split, and the classes it was split across.
    */
   private fun splitGenericProperties(
      properties: List<IRI>,
      conceptClasses: List<IRI>,
      hierarchy: Hierarchy
   ): Map<IRI, List<IRI>> {
      val keepGeneric = profile.keepGeneric.toSet()
      return properties.filterNot { it.stringValue() in keepGeneric }.mapNotNull { property ->
         val memberType = MemberType.OfProperty(property)
         val users = conceptClasses.filter { valueFacts[it]?.containsKey(memberType) == true }
         val roots = users.filter { user -> users.none { other -> other != user && hierarchy.isSameOrDescendant(user, other) } }
         if (roots.size < 2) return@mapNotNull null
         users.forEach { user ->
            val userRoots = roots.filter { hierarchy.isSameOrDescendant(user, it) }
            if (userRoots.size > 1) {
               report.add(
                  ReportCode.GENERIC_PROPERTY_AMBIGUOUS,
                  (listOf(user, property) + userRoots).map { it.stringValue() },
                  detail = "${user.localName} inherits from ${userRoots.joinToString(" and ") { it.localName }}, which each have their own subtype of ${property.localName}. " +
                     "${user.localName}'s own restriction uses ${userRoots.first().localName}'s"
               )
            }
            val root = userRoots.first()
            val classFacts = valueFacts.getValue(user)
            classFacts[MemberType.Synthesized(root, property)] = classFacts.remove(memberType)!!
         }
         property to roots
      }.toMap()
   }

   /**
    * Reports concepts shaped like a class that only wraps a value: exactly one datatype property, no restrictions on
    * object properties, the range of an object property, and the source of no relationship.  Adding one to `collapse` makes it a semantic type.
    */
   private fun reportCollapseCandidates(
      conceptClasses: List<IRI>,
      hierarchy: Hierarchy,
      relationships: Map<RelationshipKey, RelationshipEnds>
   ) {
      val candidates = conceptClasses.filter { classIri ->
         val members = valueFacts[classIri].orEmpty().keys
         classIri in declaredClasses &&
            members.size == 1 && members.single() is MemberType.OfProperty &&
            linkFacts[classIri].isNullOrEmpty() &&
            objectProperties.any { property -> classIri in graph.iriObjects(property, RDFS.RANGE) } &&
            relationships.values.none { it.source == classIri }
      }.toSet()
      candidates.filter { candidate -> hierarchy.ancestors(candidate).none { it in candidates } }.forEach { candidate ->
         val property = (valueFacts.getValue(candidate).keys.single() as MemberType.OfProperty).property
         report.add(
            ReportCode.COLLAPSE_CANDIDATE,
            listOf(candidate.stringValue(), property.stringValue()),
            detail = "${candidate.localName} only holds ${property.localName}"
         )
      }
   }

   /**
    * Named individuals are instance data, unless they're the constants of an enum.  They're counted per class.
    * Only individuals and classes with an IRI are counted.  Anonymous individuals, and individuals typed with a
    * class expression, are left for the count of unhandled statements.
    */
   private fun reportDroppedIndividuals() {
      val vocabularies = setOf(OWL.NAMESPACE, RDF.NAMESPACE, RDFS.NAMESPACE, XSD.NAMESPACE)
      val knownTerms = declaredClasses + undeclaredClasses + datatypeProperties + objectProperties + enumClasses.keys
      val constants = enumClasses.values.flatMap { it.constants }.toSet()
      val individuals = graph.typeStatements()
         .filter { statement -> statement.subject is IRI && statement.`object` is IRI }
         .filter { statement -> statement.subject !in knownTerms && statement.subject !in constants }
         .filter { statement -> (statement.`object` as? IRI)?.namespace !in vocabularies || statement.`object` == OWL.NAMEDINDIVIDUAL }
         .groupBy({ it.subject as IRI }, { it.`object` as IRI })
         .filterKeys { individual -> graph.model.filter(individual, RDF.TYPE, null).objects().none { it == OWL.ONTOLOGY } }
      val byClass = individuals.flatMap { (individual, types) ->
         val classes = types.filter { it != OWL.NAMEDINDIVIDUAL }.ifEmpty { listOf(OWL.NAMEDINDIVIDUAL) }
         classes.map { it to individual }
      }.groupBy({ it.first }, { it.second })
      byClass.keys.sortedWith(iriOrder).forEach { classIri ->
         val classIndividuals = byClass.getValue(classIri).distinct().sortedWith(iriOrder)
         report.add(
            ReportCode.INDIVIDUALS_DROPPED,
            (listOf(classIri) + classIndividuals).map { it.stringValue() },
            detail = "${classIndividuals.size} individuals"
         )
      }
      individuals.keys.forEach { graph.markUsed(it) }
   }
}
