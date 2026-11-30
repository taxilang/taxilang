package lang.taxi.generators.rdf

import lang.taxi.ontology.Cardinality
import lang.taxi.ontology.Relationship
import lang.taxi.types.Annotatable
import lang.taxi.types.ArrayType
import lang.taxi.types.Concept
import lang.taxi.types.EnumType
import lang.taxi.types.ObjectType
import lang.taxi.types.Type
import org.eclipse.rdf4j.model.IRI
import org.eclipse.rdf4j.model.Model
import org.eclipse.rdf4j.model.Resource
import org.eclipse.rdf4j.model.Value
import org.eclipse.rdf4j.model.vocabulary.OWL
import org.eclipse.rdf4j.model.vocabulary.RDF
import org.eclipse.rdf4j.model.vocabulary.RDFS

/**
 * Checks an import against the ontology it came from, reading the RDF directly rather than through the importer.
 *
 * [nothingInvented] (M-01): every declaration carries an `@Iri` naming a term in the ontology, and every inheritance,
 * relationship end, narrowing, cardinality and member is something the ontology states.  A narrowing's target must come
 * from an `rdfs:range` or an `owl:allValuesFrom`, and a cardinality other than `[]` from `owl:FunctionalProperty` or a
 * count that limits every value.
 *
 * [nothingBlocked] (M-02): every class becomes a declaration, and every object property a relationship, unless the report
 * gives a reason that's about the term itself.
 *
 * Each returns the problems found, one line each.
 */
internal class OntologyFidelity(private val model: Model, private val result: RdfImportResult) {

   fun nothingInvented(): List<String> {
      val problems = mutableListOf<String>()
      val document = result.document
      document.types.forEach { type ->
         val iri = iriOf(type)
         if (iri == null || !mentioned(iri)) {
            problems.add("${type.qualifiedName} has no @Iri naming a term in the ontology")
            return@forEach
         }
         when (type) {
            is Concept -> problems.addAll(checkConcept(type, iri))
            is EnumType -> type.values.forEach { value ->
               val valueIri = iriOf(value)
               if (valueIri == null || !mentioned(valueIri)) problems.add("${type.qualifiedName}.${value.name} has no @Iri naming a term in the ontology")
            }

            is ObjectType -> type.inheritsFrom.filterIsInstance<ObjectType>().forEach { parent ->
               val parentIri = iriOf(parent) ?: return@forEach
               if (parentIri !in superProperties(iri) && parentIri !in ancestors(iri)) {
                  problems.add("${type.qualifiedName} inherits ${parent.qualifiedName}, which the ontology doesn't make a parent of $iri")
               }
            }
         }
         problems.addAll(checkAxioms(type.qualifiedName, type))
      }
      document.relationships.forEach { relationship -> problems.addAll(checkRelationship(relationship)) }
      return problems
   }

   fun nothingBlocked(): List<String> {
      val declared = (result.document.types + result.document.relationships).mapNotNull { iriOf(it) }.toSet()
      val reasonsAboutTheTerm = setOf(
         // A term that is declared as both a class and an object property is imported as the class
         ReportCode.RELATIONSHIP_NAME_TAKEN,
         // Links to an enum or a collapsed class are imported as members of the classes that use them
         ReportCode.LINK_AS_MEMBER,
         ReportCode.COLLAPSED
      )
      val explained = result.report.entries.filter { it.code in reasonsAboutTheTerm }.map { it.iris.first() }.toSet()
      // A link to an enum that no class uses has nowhere to go: a relationship can only point to a concept
      val unusedEnumLinks = unusedEnumLinks().toSet()
      // A datatype declared as a class, such as qudt:LatexString, is a kind of value, not a class of things
      val classes = subjectsOfType(OWL.CLASS).filterNot { it.namespace == OWL.NAMESPACE || model.contains(it, RDF.TYPE, RDFS.DATATYPE) }
      val objectProperties = subjectsOfType(OWL.OBJECTPROPERTY) - subjectsOfType(OWL.DATATYPEPROPERTY).toSet()
      return classes.filterNot { it.stringValue() in declared }.map { "class $it isn't imported" } +
         objectProperties.filterNot { it.stringValue() in declared || it.stringValue() in explained || it.stringValue() in unusedEnumLinks }
            .map { "object property $it isn't imported" }
   }

   /**
    * Object properties that link to an enum and that nothing uses, so aren't imported at all.
    */
   fun unusedEnumLinks(): List<String> = result.report.entries(ReportCode.DOMAIN_MISSING)
      .filter { it.detail?.contains("no member was written") == true }
      .map { it.iris.first() }

   private fun checkConcept(concept: Concept, conceptIri: String): List<String> {
      val problems = mutableListOf<String>()
      val classIri = iri(conceptIri)
      val lineage = ancestors(conceptIri) + conceptIri
      concept.inheritsFrom.forEach { parent ->
         val parentIri = iriOf(parent)
         if (parentIri == null || parentIri !in ancestors(conceptIri)) {
            problems.add("${concept.qualifiedName} inherits ${parent.qualifiedName}, which the ontology doesn't make an ancestor of it")
         }
      }
      concept.restrictions.forEach { restriction ->
         val property = iriOf(restriction.relationship)!!
         val target = iriOf(elementOf(restriction.targetType))!!
         val narrowedBy = lineage.flatMap { restrictionsOn(it, property) }.mapNotNull { allValuesFrom(it) }
         if (target !in narrowedBy && target !in ranges(property)) {
            problems.add("${concept.qualifiedName} narrows ${restriction.relationship.qualifiedName} to $target, which no rdfs:range or owl:allValuesFrom says")
         }
         checkCardinality(Cardinality.of(restriction.targetType, restriction.nullable), listOf(property), lineage)?.let {
            problems.add("${concept.qualifiedName} narrows ${restriction.relationship.qualifiedName} to ${Cardinality.of(restriction.targetType, restriction.nullable).description}, but $it")
         }
         problems.addAll(checkAxioms("${concept.qualifiedName} ${restriction.relationship.qualifiedName}", restriction))
      }
      concept.participations.forEach { participation ->
         val property = iriOf(participation.relationship)!!
         val restricts = lineage.any { restrictionsOn(it, property).isNotEmpty() }
         val inDomain = lineage.any { it in domainClasses(property) }
         if (!restricts && !inDomain) {
            problems.add("${concept.qualifiedName} takes part in ${participation.relationship.qualifiedName}, but neither restricts it nor is in its domain")
         }
         problems.addAll(checkAxioms("${concept.qualifiedName} ${participation.relationship.qualifiedName}", participation))
      }
      concept.members.forEach { member ->
         val memberType = elementOf(member.type)
         val memberIri = iriOf(memberType)!!
         // A datatype property, or a class an object property links to
         val properties = if (isProperty(memberIri)) {
            listOf(memberIri)
         } else {
            (objectPropertiesUsedBy(lineage)).filter { property ->
               memberIri in ranges(property) || lineage.any { holder -> restrictionsOn(holder, property).any { allValuesFrom(it) == memberIri } }
            }
         }
         val used = properties.filter { property -> lineage.any { restrictionsOn(it, property).isNotEmpty() || it in domainClasses(property) } }
         if (used.isEmpty()) {
            problems.add("${concept.qualifiedName} has member ${memberType.qualifiedName}, but the ontology doesn't say ${classIri.localName} uses it")
         }
         checkCardinality(Cardinality.of(member.type, member.nullable), used, lineage)?.let {
            problems.add("${concept.qualifiedName} has member ${memberType.qualifiedName} as ${Cardinality.of(member.type, member.nullable).description}, but $it")
         }
         problems.addAll(checkAxioms("${concept.qualifiedName} ${memberType.qualifiedName}", member))
      }
      return problems
   }

   private fun checkRelationship(relationship: Relationship): List<String> {
      val problems = mutableListOf<String>()
      val property = iriOf(relationship)
      if (property == null || !mentioned(property)) {
         return listOf("${relationship.qualifiedName} has no @Iri naming a term in the ontology")
      }
      relationship.source?.let { source ->
         if (iriOf(source) !in domains(property)) problems.add("${relationship.qualifiedName} starts from ${source.qualifiedName}, which isn't its domain")
      }
      relationship.target?.let { target ->
         if (iriOf(elementOf(target)) !in ranges(property)) problems.add("${relationship.qualifiedName} points to ${target.qualifiedName}, which isn't its range")
         val cardinality = Cardinality.of(target, relationship.targetNullable)
         if (cardinality != Cardinality.Many && !functional(property)) {
            problems.add("${relationship.qualifiedName} points to ${cardinality.description}, but $property isn't functional")
         }
      }
      problems.addAll(checkAxioms(relationship.qualifiedName, relationship))
      return problems
   }

   /**
    * Why the ontology doesn't support [cardinality] for these properties on these classes, or null if it does.
    */
   private fun checkCardinality(cardinality: Cardinality, properties: List<String>, lineage: Set<String>): String? {
      if (cardinality == Cardinality.Many) return null
      val counts = properties.flatMap { property -> lineage.flatMap { restrictionsOn(it, property).filter { node -> limitsEveryValue(node, property) } } }
      val atMostOne = properties.any { functional(it) } || counts.any { node -> (upperBound(node) ?: Int.MAX_VALUE) <= 1 }
      val atLeastOne = counts.any { node -> (lowerBound(node) ?: 0) >= 1 }
      return when {
         !atMostOne -> "nothing says there's at most one"
         cardinality == Cardinality.One && !atLeastOne -> "nothing says there's at least one"
         else -> null
      }
   }

   /**
    * Every IRI an `@OwlStatement` names must be in the ontology.
    */
   private fun checkAxioms(where: String, annotated: Annotatable): List<String> {
      return annotated.annotations.filter { it.qualifiedName == RdfAnnotations.OWL_STATEMENT }.flatMap { axiom ->
         val text = axiom.parameters["value"].toString()
         Regex("<([^>]+)>").findAll(text).map { it.groupValues[1] }.filterNot { mentioned(it) }
            .map { "$where has @OwlStatement($text), which names $it, a term not in the ontology" }
            .toList()
      }
   }

   private fun iriOf(annotated: Any): String? =
      (annotated as? Annotatable)?.annotations?.firstOrNull { it.qualifiedName == RdfAnnotations.IRI }?.parameters?.get("value")?.toString()

   private fun elementOf(type: Type): Type = (type as? ArrayType)?.type ?: type

   private fun iri(value: String): IRI = org.eclipse.rdf4j.model.impl.SimpleValueFactory.getInstance().createIRI(value)

   private fun mentioned(value: String): Boolean {
      val term = iri(value)
      return model.contains(term, null, null) || model.contains(null, null, term) || model.contains(null, term, null)
   }

   private fun subjectsOfType(type: IRI): List<IRI> = model.filter(null, RDF.TYPE, type).subjects().filterIsInstance<IRI>().distinct()

   private fun objects(subject: Resource, predicate: IRI): List<Value> = model.filter(subject, predicate, null).objects().toList()

   private fun list(head: Value): List<Value> {
      val items = mutableListOf<Value>()
      var current: Value = head
      val visited = mutableSetOf<Value>()
      while (current is Resource && current != RDF.NIL && visited.add(current)) {
         objects(current, RDF.FIRST).firstOrNull()?.let { items.add(it) }
         current = objects(current, RDF.REST).firstOrNull() ?: break
      }
      return items
   }

   /**
    * What a class is stated to be a sub-class of: its `rdfs:subClassOf` objects, and the parts of an intersection
    * it's equivalent to.
    */
   private fun superClassExpressions(classIri: String): List<Value> {
      val term = iri(classIri)
      fun expand(value: Value): List<Value> {
         val intersection = (value as? Resource)?.takeIf { it !is IRI }?.let { objects(it, OWL.INTERSECTIONOF).firstOrNull() }
         return if (intersection != null) list(intersection).flatMap { expand(it) } else listOf(value)
      }
      return (objects(term, RDFS.SUBCLASSOF) + objects(term, OWL.EQUIVALENTCLASS).filterNot { it is IRI }).flatMap { expand(it) }
   }

   private val ancestorCache = mutableMapOf<String, Set<String>>()

   private fun ancestors(classIri: String): Set<String> = ancestorCache.getOrPut(classIri) {
      ancestorCache[classIri] = emptySet()
      superClassExpressions(classIri).filterIsInstance<IRI>().map { it.stringValue() }
         .flatMap { parent -> listOf(parent) + ancestors(parent) }
         .toSet() - classIri
   }

   private fun restrictionsOn(classIri: String, property: String): List<Resource> =
      superClassExpressions(classIri).filterIsInstance<Resource>().filterNot { it is IRI }
         .filter { node -> objects(node, OWL.ONPROPERTY).any { it.stringValue() == property } }

   private fun allValuesFrom(node: Resource): String? = (objects(node, OWL.ALLVALUESFROM).singleOrNull() as? IRI)?.stringValue()

   private fun integer(node: Resource, predicate: IRI): Int? = objects(node, predicate).firstOrNull()?.stringValue()?.trim()?.toBigIntegerOrNull()
      ?.min(Int.MAX_VALUE.toBigInteger())?.toInt()

   private fun upperBound(node: Resource): Int? =
      listOf(OWL.CARDINALITY, OWL.MAXCARDINALITY, OWL.QUALIFIEDCARDINALITY, OWL.MAXQUALIFIEDCARDINALITY).mapNotNull { integer(node, it) }.minOrNull()

   private fun lowerBound(node: Resource): Int? =
      listOf(OWL.CARDINALITY, OWL.MINCARDINALITY, OWL.QUALIFIEDCARDINALITY, OWL.MINQUALIFIEDCARDINALITY).mapNotNull { integer(node, it) }.maxOrNull()

   /**
    * True for an unqualified count, or a qualified one whose class is owl:Thing, rdfs:Literal or the property's own range.
    */
   private fun limitsEveryValue(node: Resource, property: String): Boolean {
      val qualifiers = objects(node, OWL.ONCLASS) + objects(node, OWL.ONDATARANGE)
      val statedRanges = objects(iri(property), RDFS.RANGE).map { it.stringValue() }
      return qualifiers.all { it == OWL.THING || it == RDFS.LITERAL || it.stringValue() in statedRanges }
   }

   private fun functional(property: String): Boolean = model.contains(iri(property), RDF.TYPE, OWL.FUNCTIONALPROPERTY)

   private fun isProperty(term: String): Boolean =
      model.contains(iri(term), RDF.TYPE, OWL.DATATYPEPROPERTY) || model.contains(null, OWL.ONPROPERTY, iri(term)) && !model.contains(iri(term), RDF.TYPE, OWL.CLASS)

   private fun objectPropertiesUsedBy(lineage: Set<String>): List<String> {
      val restricted = lineage.flatMap { holder ->
         superClassExpressions(holder).filterIsInstance<Resource>().filterNot { it is IRI }.flatMap { objects(it, OWL.ONPROPERTY) }
      }
      val withDomain = lineage.flatMap { holder -> model.filter(null, RDFS.DOMAIN, iri(holder)).subjects() }
      return (restricted + withDomain).filterIsInstance<IRI>().map { it.stringValue() }.distinct()
   }

   private fun superProperties(property: String, visited: Set<String> = emptySet()): Set<String> {
      if (property in visited) return emptySet()
      return objects(iri(property), RDFS.SUBPROPERTYOF).filterIsInstance<IRI>().map { it.stringValue() }
         .flatMap { parent -> listOf(parent) + superProperties(parent, visited + property) }
         .toSet()
   }

   private fun inverses(property: String): Set<String> =
      (objects(iri(property), OWL.INVERSEOF) + model.filter(null, OWL.INVERSEOF, iri(property)).subjects()).filterIsInstance<IRI>()
         .map { it.stringValue() }.toSet() - property

   /**
    * The named classes the ontology says are a property's domain (or range): its own, a parent property's, or the
    * other end of an inverse.  With [unionMembers], the members of a union are included too.
    */
   private fun ends(property: String, predicate: IRI, unionMembers: Boolean, visited: Set<Pair<String, IRI>> = emptySet()): Set<String> {
      if (property to predicate in visited) return emptySet()
      val seen = visited + (property to predicate)
      val opposite = if (predicate == RDFS.DOMAIN) RDFS.RANGE else RDFS.DOMAIN
      val own = objects(iri(property), predicate).flatMap { value ->
         when {
            value is IRI -> listOf(value)
            unionMembers -> (value as? Resource)?.let { node -> objects(node, OWL.UNIONOF).firstOrNull()?.let { list(it) } }.orEmpty()
            else -> emptyList()
         }
      }.filterIsInstance<IRI>().map { it.stringValue() }
      return (own + objects(iri(property), RDFS.SUBPROPERTYOF).filterIsInstance<IRI>().flatMap { ends(it.stringValue(), predicate, unionMembers, seen) } +
         inverses(property).flatMap { ends(it, opposite, unionMembers, seen) }).toSet()
   }

   private fun domains(property: String): Set<String> = ends(property, RDFS.DOMAIN, unionMembers = false)
   private fun ranges(property: String): Set<String> = ends(property, RDFS.RANGE, unionMembers = false)

   /**
    * The classes that take part in a property because of its domain: a named domain, or the members of a union domain.
    */
   private fun domainClasses(property: String): Set<String> = ends(property, RDFS.DOMAIN, unionMembers = true)
}
