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
   val functionalProperties: Set<IRI>,
   val valueFacts: Map<IRI, Map<MemberType, MemberFacts>>,
   val linkFacts: Map<IRI, Map<IRI, PropertyFacts>>,
   /**
    * The relationships to write, one for each object property that doesn't link to an enum or a collapsed class.
    */
   val relationshipEnds: Map<IRI, RelationshipEnds>,
   /**
    * Axioms kept on a concept's declaration, in OWL Manchester syntax: restrictions on properties that aren't
    * imported, such as the inverse of a property.
    */
   val classAxioms: Map<IRI, List<String>>,
   /**
    * Axioms kept on a relationship's or semantic type's declaration, eg: `Domain: <A> or <B>`.
    */
   val declarationAxioms: Map<IRI, List<String>>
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
   private enum class End(val predicate: IRI, val description: String, val keyword: String) {
      DOMAIN(RDFS.DOMAIN, "domain", "Domain"),
      RANGE(RDFS.RANGE, "range", "Range");

      val opposite: End
         get() = if (this == DOMAIN) RANGE else DOMAIN
   }

   /**
    * A domain or range: a named class, or a union of named classes.
    */
   private sealed class EndValue {
      data class Named(val iri: IRI) : EndValue()
      data class Union(val members: List<IRI>) : EndValue()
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

   /**
    * Restrictions on properties that aren't declared: the class, the property, and what the restriction says.
    * Another class's restriction may show the property is a datatype property, so these are only applied
    * once every class has been read.
    */
   private val restrictionsOnUndeclaredProperties = mutableListOf<Triple<IRI, IRI, PropertyFacts>>()

   private val valueFacts = mutableMapOf<IRI, MutableMap<MemberType, MemberFacts>>()
   private val linkFacts = mutableMapOf<IRI, MutableMap<IRI, PropertyFacts>>()
   private val classAxioms = mutableMapOf<IRI, MutableList<String>>()
   private val declarationAxioms = mutableMapOf<IRI, MutableList<String>>()
   private val manchester = ManchesterSyntax(graph)

   fun read(): OntologyTerms {
      checkProfileEntries()
      readDroppedAxioms()

      val statedClassParents = declaredClasses.associateWith { classIri -> readSuperclasses(classIri) }
      readRestrictionsOnUndeclaredProperties()
      val hierarchyOfDeclaredClasses = Hierarchy.build(
         declaredClasses + undeclaredClasses,
         statedClassParents,
         report,
         ReportCode.SUBCLASS_CYCLE
      )
      collapsedClasses = readCollapsedClasses(hierarchyOfDeclaredClasses)
      checkFallbacks()

      val (propertyHierarchy, baseTypes) = readDatatypeProperties()
      readDatatypePropertyDomains()
      val relationshipEnds = readObjectProperties()

      // Classes found while reading properties are referenced but not declared, so have no parents of their own
      val fullClassHierarchy = hierarchyOfDeclaredClasses.withTerms(undeclaredClasses)
      val conceptClasses = (declaredClasses + undeclaredClasses)
         .filterNot { it in enumClasses || it in collapsedClasses }
         .sortedWith(iriOrder)
      val conceptSet = conceptClasses.toSet()
      // Links between concepts are reported as redundant once the concept hierarchy is worked out
      val classHierarchy = fullClassHierarchy.withoutRedundantParents { child, parent ->
         if (child !in conceptSet || parent !in conceptSet) reportRedundantParent(child, parent)
      }
      val conceptHierarchy = conceptHierarchy(classHierarchy, fullClassHierarchy, conceptSet)

      val collapsed = collapsedTypes(classHierarchy, propertyHierarchy, baseTypes)
      val droppedValueProperties = valuePropertiesToDrop(collapsed.second, propertyHierarchy)
      val emittedDatatypeProperties = datatypeProperties.filterNot { it in droppedValueProperties }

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
         functionalProperties = functionalProperties,
         valueFacts = valueFacts.filterKeys { it in conceptSet },
         linkFacts = linkFacts.filterKeys { it in conceptSet },
         relationshipEnds = relationshipEnds,
         classAxioms = classAxioms.filterKeys { it in conceptSet }.mapValues { (_, axioms) -> axioms.distinct() },
         declarationAxioms = declarationAxioms.mapValues { (_, axioms) -> axioms.distinct() }
      )
   }

   /**
    * Every class the profile names in `enums` or `collapse` must be in the ontology.
    */
   private fun checkProfileEntries() {
      val stale = listOf("enums" to profile.enums, "collapse" to profile.collapse)
         .flatMap { (setting, iris) -> iris.filterNot { graph.mentions(iri(it)) }.map { "$setting: $it" } }
      val inBoth = profile.enums.intersect(profile.collapse.toSet()).map { "enums and collapse: $it" }
      val fallbacks = listOfNotNull(profile.missingDomain?.let { "missingDomain" to it }, profile.missingRange?.let { "missingRange" to it })
      val staleFallbacks = fallbacks.filterNot { (_, fallback) -> graph.mentions(iri(fallback)) }.map { (setting, fallback) -> "$setting: $fallback" }
      if (stale.isNotEmpty() || inBoth.isNotEmpty() || staleFallbacks.isNotEmpty()) {
         val problems = ((stale + staleFallbacks).map { "$it isn't in the ontology" } + inBoth.map { "$it is listed as both" })
         throw profileMismatch(problems)
      }
   }

   /**
    * The profile's `missingDomain` and `missingRange` must name a class that becomes a concept:
    * not an enum (listed in the profile, or defined with `owl:oneOf`), a collapsed class, a datatype or a built-in class such as owl:Thing.
    * Checked once the enums and collapsed classes are known.
    */
   private fun checkFallbacks() {
      val problems = listOfNotNull(profile.missingDomain?.let { "missingDomain" to it }, profile.missingRange?.let { "missingRange" to it })
         .mapNotNull { (setting, fallback) ->
            val fallbackIri = iri(fallback)
            when {
               isValueClass(fallbackIri) -> "$setting: $fallback is an enum or a collapsed class, so can't be the end of a relationship"
               graph.isBuiltInClass(fallbackIri) || graph.isDatatype(fallbackIri) ->
                  "$setting: $fallback is a built-in class or a datatype, so can't be the end of a relationship"
               else -> null
            }
         }
      if (problems.isNotEmpty()) {
         throw profileMismatch(problems)
      }
   }

   private fun profileMismatch(problems: List<String>) =
      RdfImportException("The import profile doesn't match the ontology:\n" + problems.joinToString("\n") { " - $it" })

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
      // Anonymous classes being read, so one that contains itself is noticed rather than read forever
      val reading = mutableSetOf<Resource>()
      fun visit(value: Value) {
         when (value) {
            is IRI -> if (value != classIri && referenceClass(value, classIri)) parents.add(value)
            is Resource -> when (val expression = graph.classExpression(value)) {
               is ClassExpression.Restriction -> readRestriction(classIri, expression.node)
               is ClassExpression.Intersection -> {
                  if (!reading.add(expression.node)) {
                     report.add(
                        ReportCode.SUBCLASS_CYCLE,
                        classIri.stringValue(),
                        detail = "an anonymous class among the parents of ${classIri.localName} contains itself, so it was read once"
                     )
                     return
                  }
                  expression.members.forEach { visit(it) }
                  reading.remove(expression.node)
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

   /**
    * Reads one restriction among a class's parents.  Any restriction on a property shows the class uses it.
    * Taxi acts on the parts that say something about every value (`owl:allValuesFrom`, and counts that limit every
    * value), and the restriction is kept as an `@OwlStatement` when it says anything else.
    */
   private fun readRestriction(classIri: IRI, restriction: Resource) {
      graph.markUsed(restriction)
      val written = manchester.restriction(restriction)
      val property = graph.objects(restriction, OWL.ONPROPERTY).singleOrNull() as? IRI
      val axiom = written?.takeIf { ManchesterSyntax.fitsInAnnotation(it) }
      if (axiom == null) {
         val why = if (written == null) "it can't be written in OWL Manchester syntax" else "$written names a literal value, which a Taxi annotation can't hold as written"
         report.add(
            ReportCode.UNSUPPORTED_RESTRICTION,
            listOfNotNull(classIri.stringValue(), property?.stringValue()),
            detail = "$why, so the restriction couldn't be kept"
         )
      }
      if (property == null) {
         // eg: a restriction on the inverse of a property
         axiom?.let { keepOnClass(classIri, it) }
         return
      }
      val facts = statedFacts(restriction, property, axiom)
      val namedFillers = listOf(OWL.ALLVALUESFROM, OWL.SOMEVALUESFROM, OWL.ONCLASS, OWL.ONDATARANGE)
         .flatMap { graph.objects(restriction, it) }
         .filterIsInstance<IRI>()
         .filterNot { graph.isBuiltInClass(it) }

      when {
         property in datatypeProperties -> addValueFacts(classIri, MemberType.OfProperty(property), facts, property)

         property in objectProperties -> {
            facts.only.filterNot { graph.isDatatype(it) }.forEach { referenceClass(it, classIri) }
            val classFacts = linkFacts.getOrPut(classIri) { mutableMapOf() }
            classFacts[property] = classFacts[property]?.combine(facts) ?: facts
         }

         namedFillers.isNotEmpty() && namedFillers.all { graph.isDatatype(it) } -> {
            datatypeProperties.add(property)
            inferredRanges[property] = namedFillers.first()
            reportUndeclared(property, "used in a restriction on ${classIri.stringValue()} with a datatype, so imported as a datatype property")
            addValueFacts(classIri, MemberType.OfProperty(property), facts, property)
         }

         else -> restrictionsOnUndeclaredProperties.add(Triple(classIri, property, facts))
      }
   }

   /**
    * What one restriction says, in the terms Taxi can act on.
    */
   private fun statedFacts(restriction: Resource, property: IRI, axiom: String?): PropertyFacts {
      val only = graph.objects(restriction, OWL.ALLVALUESFROM).singleOrNull()
         ?.let { it as? IRI }
         ?.takeUnless { graph.isBuiltInClass(it) }
      val qualified = listOf(OWL.QUALIFIEDCARDINALITY, OWL.MINQUALIFIEDCARDINALITY, OWL.MAXQUALIFIEDCARDINALITY)
         .any { graph.objects(restriction, it).isNotEmpty() }
      val exactly = listOfNotNull(graph.integer(restriction, OWL.CARDINALITY), graph.integer(restriction, OWL.QUALIFIEDCARDINALITY))
      // A minimum of 0 says nothing
      val min = (exactly + listOfNotNull(graph.integer(restriction, OWL.MINCARDINALITY), graph.integer(restriction, OWL.MINQUALIFIEDCARDINALITY)))
         .maxOrNull()?.takeIf { it > 0 }
      val max = (exactly + listOfNotNull(graph.integer(restriction, OWL.MAXCARDINALITY), graph.integer(restriction, OWL.MAXQUALIFIEDCARDINALITY))).minOrNull()
      // A qualified count only limits the values of one class, unless that class covers every value
      val counts = listOf(OWL.CARDINALITY, OWL.MINCARDINALITY, OWL.MAXCARDINALITY).any { graph.objects(restriction, it).isNotEmpty() } || qualified
      val limitsEveryValue = counts && (!qualified || qualifiesEveryValue(restriction, property))
      if (!limitsEveryValue) {
         return PropertyFacts(restrictions = listOf(StatedRestriction(axiom, only = only)))
      }
      val rounded = listOfNotNull(min, max).any { it > 1 }
      return PropertyFacts(min, max, listOf(StatedRestriction(axiom, only = only, cardinality = true, alsoKept = rounded)))
   }

   private fun keepOnClass(classIri: IRI, axiom: String) {
      classAxioms.getOrPut(classIri) { mutableListOf() }.add(axiom)
   }

   private fun keepOnDeclaration(iri: IRI, axiom: String) {
      declarationAxioms.getOrPut(iri) { mutableListOf() }.add(axiom)
   }

   /**
    * A restriction on a property that isn't declared is used when a restriction somewhere else showed the property
    * is a datatype property.  Otherwise it's left out, and the property reported.
    */
   private fun readRestrictionsOnUndeclaredProperties() {
      restrictionsOnUndeclaredProperties.forEach { (classIri, property, facts) ->
         if (property in datatypeProperties) {
            addValueFacts(classIri, MemberType.OfProperty(property), facts, property)
         } else {
            reportUndeclared(
               property,
               "used in a restriction on ${classIri.stringValue()}, but not declared as a datatype or object property, so the restriction is kept as an @OwlStatement on the class"
            )
            facts.allAxioms().forEach { keepOnClass(classIri, it) }
         }
      }
   }

   /**
    * True when a qualified restriction's class (`owl:onClass` or `owl:onDataRange`) covers every value the property
    * can have: it's missing, a built-in class such as owl:Thing, or the property's own range.
    * Then a limit on the values of that class is a limit on all the property's values.
    */
   private fun qualifiesEveryValue(restriction: Resource, property: IRI): Boolean {
      val qualifiers = graph.objects(restriction, OWL.ONCLASS) + graph.objects(restriction, OWL.ONDATARANGE)
      return qualifiers.all { qualifier -> qualifier is IRI && coversEveryValue(qualifier, property) }
   }

   /**
    * True when every value of the property is a [classOrDatatype]: it's a built-in class such as owl:Thing or
    * rdfs:Literal, or the property's own range.
    */
   private fun coversEveryValue(classOrDatatype: IRI, property: IRI): Boolean =
      graph.isBuiltInClass(classOrDatatype) || classOrDatatype in graph.iriObjects(property, RDFS.RANGE) ||
         classOrDatatype == inferredRanges[property]

   /**
    * A datatype property's values are always its semantic type, so an `owl:allValuesFrom` on it adds nothing,
    * unless it names a datatype other than the property's range.  Then it's kept as an `@OwlStatement`.
    */
   private fun addValueFacts(classIri: IRI, type: MemberType, facts: PropertyFacts, property: IRI) {
      val valueFacts = facts.copy(restrictions = facts.restrictions.map { restriction ->
         if (restriction.only != null && !coversEveryValue(restriction.only, property)) restriction.copy(only = null) else restriction
      })
      addMemberFacts(classIri, type, valueFacts, property)
   }

   private fun addMemberFacts(classIri: IRI, type: MemberType, facts: PropertyFacts, property: IRI) {
      val memberFacts = MemberFacts(facts, property in functionalProperties, property.stringValue())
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

   private fun reportRedundantParent(child: IRI, parent: IRI) {
      report.add(ReportCode.REDUNDANT_SUPERCLASS, listOf(child.stringValue(), parent.stringValue()))
   }

   /**
    * Keeps the links between concepts.  A link between a concept and an enum or collapsed class can't be expressed, so is reported.
    * A parent is only left out as redundant when it's still an ancestor through another concept, once enums and
    * collapsed classes are taken out.  [fullClassHierarchy] holds every stated link, so that can be worked out.
    */
   private fun conceptHierarchy(classHierarchy: Hierarchy, fullClassHierarchy: Hierarchy, concepts: Set<IRI>): Hierarchy {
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
      return fullClassHierarchy.restrictedTo(concepts).withoutRedundantParents(::reportRedundantParent)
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
            keepEnd(property, node, End.DOMAIN)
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
      val statedEnds = objectProperties.associateWith { property -> End.entries.associateWith { end -> statedEnd(property, end) } }

      /**
       * A property's own domain (or range).  Failing that, its parent property's, and failing that,
       * the range (or domain) of its inverse.
       */
      fun resolve(property: IRI, end: End, visited: Set<Pair<IRI, End>>): EndValue? {
         if (property to end in visited) return null
         statedEnds[property]?.get(end)?.let { return it }
         val seen = visited + (property to end)
         hierarchy.parentsOf(property).firstNotNullOfOrNull { resolve(it, end, seen) }?.let { return it }
         return inverses[property].orEmpty().firstNotNullOfOrNull { resolve(it, end.opposite, seen) }
      }

      val relationships = mutableListOf<RelationshipEnds>()
      val fallbackDomain = profile.missingDomain?.let { EndValue.Named(iri(it)) }
      val fallbackRange = profile.missingRange?.let { EndValue.Named(iri(it)) }
      objectProperties.forEach { property ->
         val resolvedDomain = resolve(property, End.DOMAIN, emptySet())
         val resolvedRange = resolve(property, End.RANGE, emptySet())
         val iris = listOf(property.stringValue())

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
         val domainClasses = when (domain) {
            is EndValue.Named -> listOf(domain.iri)
            is EndValue.Union -> domain.members
            null -> emptyList()
         }

         when {
            range is EndValue.Named && isValueClass(range.iri) && domain == null && linkFacts.values.none { property in it } -> {
               // No class to add the member to: no domain, and no class restricts the property
               valueLinkTargets[property] = range.iri
               referenceClass(range.iri, property)
               report.add(
                  ReportCode.DOMAIN_MISSING,
                  property.stringValue(),
                  detail = whyMissingPrefix(property, End.DOMAIN) + ", and no class restricts it, so no member was written"
               )
               graph.markUsed(property)
            }

            range is EndValue.Named && isValueClass(range.iri) -> {
               // A link to an enum or a collapsed class is a value, so it becomes a member of the domain, not a relationship
               valueLinkTargets[property] = range.iri
               referenceClass(range.iri, property)
               domainClasses.filter { referenceClass(it, property) && !isValueClass(it) }.forEach { source ->
                  addLinkAsMember(source, property, range.iri, PropertyFacts())
               }
               if (range.iri in collapsedClasses) {
                  report.add(ReportCode.COLLAPSED, property.stringValue(), detail = "links to ${range.iri.localName}, which is collapsed, so it becomes a member")
               } else {
                  report.add(ReportCode.LINK_AS_MEMBER, property.stringValue(), detail = "links to the enum ${range.iri.localName}")
               }
               graph.markUsed(property)
            }

            else -> {
               // Every other object property is one relationship.  A single named domain is its source.
               // The members of a union domain, and the classes whose restrictions use it, take part in it.
               val conceptDomain = domainClasses.filter { domainClass ->
                  referenceClass(domainClass, property)
                  if (isValueClass(domainClass)) {
                     report.add(
                        ReportCode.DOMAIN_NOT_A_CONCEPT,
                        listOf(property.stringValue(), domainClass.stringValue()),
                        detail = "${domainClass.localName} is an enum or a collapsed class, so can't take part in a relationship"
                     )
                  }
                  !isValueClass(domainClass)
               }
               val target = (range as? EndValue.Named)?.iri?.also { referenceClass(it, property) }
               val restrictedBy = linkFacts.any { (classIri, facts) -> property in facts && !isValueClass(classIri) }
               if (domain == null && !restrictedBy) {
                  report.add(
                     ReportCode.DOMAIN_MISSING,
                     iris,
                     detail = "${whyMissingPrefix(property, End.DOMAIN)}, and no class's restrictions use it, so no concept takes part in it"
                  )
               }
               val source = if (domain is EndValue.Named) conceptDomain.singleOrNull() else null
               val listedBy = if (domain is EndValue.Union) conceptDomain else emptyList()
               relationships.add(RelationshipEnds(property, source, target, cardinality, listedBy))
            }
         }
      }
      routeLinksToValueClasses()
      return relationships.sortedBy { it.property.stringValue() }.associateBy { it.property }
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
            val target = propertyFacts.only.firstOrNull { isValueClass(it) } ?: range
            // Any other class named in an owl:allValuesFrom can't be the member's type, so it's kept as an @OwlStatement
            val memberFacts = propertyFacts.copy(restrictions = propertyFacts.restrictions.map { restriction ->
               if (restriction.only != null && restriction.only != target && restriction.only != range) restriction.copy(only = null) else restriction
            })
            addLinkAsMember(classIri, property, target, memberFacts)
            facts.remove(property)
         }
      }
   }

   private fun valueLinkTargetOf(property: IRI): IRI? = valueLinkTargets[property]

   private fun addLinkAsMember(classIri: IRI, property: IRI, target: IRI, facts: PropertyFacts) {
      addMemberFacts(classIri, MemberType.OfClass(target), facts, property)
   }

   /**
    * A domain or range as the property states it.  A union is kept, and other anonymous classes are reported and ignored.
    * When several named classes are stated, the first in IRI order is used, and the rest reported.
    * Datatypes and built-in classes are left out of a union, and a union with no members left counts as not stated.
    */
   private fun statedEnd(property: IRI, end: End): EndValue? {
      val values = graph.objects(property, end.predicate)
      val named = values.filterIsInstance<IRI>().filterNot { graph.isBuiltInClass(it) || graph.isDatatype(it) }.sortedWith(iriOrder)
      if (named.size > 1) {
         val code = if (end == End.DOMAIN) ReportCode.MULTIPLE_DOMAINS else ReportCode.MULTIPLE_RANGES
         report.add(code, (listOf(property) + named).map { it.stringValue() }, detail = "${named.first().localName} is used")
      }
      val unions = values.filterIsInstance<Resource>().filterNot { it is IRI }.mapNotNull { node ->
         val expression = graph.classExpression(node)
         keepEnd(property, node, end)
         (expression as? ClassExpression.Union)?.members?.filterIsInstance<IRI>()
            ?.filterNot { graph.isBuiltInClass(it) || graph.isDatatype(it) }
            ?.sortedWith(iriOrder)
            ?.ifEmpty { null }
            ?.let { members -> EndValue.Union(members) }
      }
      return named.firstOrNull()?.let { EndValue.Named(it) } ?: unions.firstOrNull()
   }

   /**
    * A domain or range written as an anonymous class, such as a union, is kept as an `@OwlStatement` on the property's
    * declaration, eg: `Domain: <A> or <B>`.  One that can't be written is reported.
    */
   private fun keepEnd(property: IRI, node: Resource, end: End) {
      val text = manchester.classExpression(node)?.takeIf { ManchesterSyntax.fitsInAnnotation(it) }
      if (text == null) {
         dropClassExpression(graph.classExpression(node), listOf(property), "the ${end.description} of ${property.localName}")
         return
      }
      keepOnDeclaration(property, "${end.keyword}: $text")
      graph.markUsed(node)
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
    * Reports concepts shaped like a class that only wraps a value: exactly one datatype property, no restrictions on
    * object properties, the range of an object property, and the source of no relationship.  Adding one to `collapse` makes it a semantic type.
    */
   private fun reportCollapseCandidates(
      conceptClasses: List<IRI>,
      hierarchy: Hierarchy,
      relationships: Map<IRI, RelationshipEnds>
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
