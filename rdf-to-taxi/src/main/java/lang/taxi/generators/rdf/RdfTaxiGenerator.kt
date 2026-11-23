package lang.taxi.generators.rdf

import lang.taxi.TaxiDocument
import lang.taxi.generators.GeneratedTaxiCode
import lang.taxi.generators.Logger
import lang.taxi.generators.SchemaWriter
import lang.taxi.ontology.Cardinality
import lang.taxi.ontology.Relationship
import lang.taxi.ontology.RelationshipDefinition
import lang.taxi.types.ArrayType
import lang.taxi.types.CompilationUnit
import lang.taxi.types.Concept
import lang.taxi.types.ConceptDefinition
import lang.taxi.types.ConceptMember
import lang.taxi.types.ConceptRestriction
import lang.taxi.types.EnumDefinition
import lang.taxi.types.EnumType
import lang.taxi.types.EnumValue
import lang.taxi.types.ObjectType
import lang.taxi.types.ObjectTypeDefinition
import lang.taxi.types.PrimitiveType
import lang.taxi.types.QualifiedName
import lang.taxi.types.Type
import org.eclipse.rdf4j.model.IRI
import org.eclipse.rdf4j.model.Resource

/**
 * The result of importing an ontology: the generated Taxi, and the report saying where every term ended up.
 *
 * The generated Taxi uses the annotations declared in [RdfAnnotations.taxi], which must be compiled alongside it.
 */
data class RdfImportResult(
   val code: GeneratedTaxiCode,
   val report: ImportReport,
   val document: TaxiDocument,
   /**
    * The generated declarations, split into packages.
    */
   val packages: List<GeneratedPackage> = emptyList(),
   /**
    * The package holding the annotation declarations every generated package depends on.
    */
   val annotationsPackage: GeneratedPackage? = null,
   val ontologies: List<OntologyHeader> = emptyList()
) {
   /**
    * Every generated source, as one schema (one source per namespace).
    */
   val taxi: List<String>
      get() = code.taxi
}

/**
 * Imports an RDF / OWL ontology as Taxi:
 *
 * - each class becomes a concept, and `rdfs:subClassOf` between named classes becomes `inherits`
 * - each datatype property becomes a semantic type, and restrictions on it become concept members
 * - each object property with a domain and range becomes a relationship, and restrictions on it narrow the relationship
 * - classes the profile lists (or that list their members with `owl:oneOf`) become enums
 * - classes the profile lists as only wrapping a value become semantic types
 *
 * Anything with no Taxi equivalent is left out and counted in the [ImportReport].
 * The ontology is read as it is: no reasoning is done, so run it through a reasoner first if inferred
 * statements matter.
 *
 * Throws [RdfImportException] when the profile names terms the ontology doesn't contain.
 */
class RdfTaxiGenerator(
   private val profile: RdfImportProfile = RdfImportProfile(),
   private val schemaWriter: SchemaWriter = SchemaWriter()
) {
   /**
    * Imports the files listed in the profile.
    */
   fun generate(): RdfImportResult = generate(profile.sourcePaths.map { RdfSource.fromFile(it) })

   fun generate(sources: List<RdfSource>): RdfImportResult {
      val graph = OntologyGraph.load(sources)
      return OntologyImport(graph, profile).run(sources.map { it.name }, schemaWriter)
   }

   fun generate(turtle: String): RdfImportResult = generate(listOf(RdfSource("source.ttl", turtle)))
}

/**
 * One run of the importer over a loaded ontology.
 */
private class OntologyImport(private val graph: OntologyGraph, private val profile: RdfImportProfile) {
   private val report = ImportReportBuilder()
   private val text = TermText(graph, profile.source.language)
   private val names = TermNames(profile, text, report)
   private val unstated = profile.unstatedCardinality.cardinality

   fun run(sourceNames: List<String>, schemaWriter: SchemaWriter): RdfImportResult {
      val terms = OntologyReading(graph, profile, report, unstated).read()
      val packaging = Packaging(graph, text, profile, report)
      assignNames(terms)

      val conceptBodies = ConceptBodies(
         hierarchy = terms.conceptHierarchy,
         valueFacts = terms.valueFacts,
         linkFacts = terms.linkFacts,
         functionalProperties = terms.functionalProperties,
         relationships = terms.relationshipEnds,
         unstated = unstated
      ).compute(report)
      val document = buildDocument(terms, conceptBodies)
      val taxi = schemaWriter.generateSchemas(listOf(document))
      val packages = packaging.buildPackages(document, sourceIris, schemaWriter)
      reportUnusedStatements()

      val importReport = report.build(sourceNames)
      val logger = Logger()
      importReport.entries(ReportBucket.NEEDS_DECISION).forEach { entry ->
         logger.warn("${entry.code}: ${entry.iris.joinToString(", ")}${entry.detail?.let { " ($it)" } ?: ""}")
      }
      return RdfImportResult(
         GeneratedTaxiCode(taxi, logger.messages),
         importReport,
         document,
         packages,
         packaging.annotationsPackage(),
         packaging.headers
      )
   }

   /**
    * Classes are named first, so they keep their names when something else wants the same one.
    * Then datatype properties, the synthesized types (which are named after a class and a property), and relationships.
    */
   private fun assignNames(terms: OntologyTerms) {
      val classes = (terms.conceptClasses + terms.enums.map { it.iri } + terms.collapsed.map { it.iri }).sortedBy { it.stringValue() }
      names.assign(classes.map { names.requestFor(it, TermKind.CLASS) })
      names.assign(terms.datatypeProperties.map { names.requestFor(it, TermKind.DATATYPE_PROPERTY) })
      names.assign(terms.synthesizedTypes.map { synthesized ->
         NameRequest(
            key = synthesized.key,
            iris = listOf(synthesized.owner.stringValue(), synthesized.property.stringValue()),
            namespace = profile.namespaceFor(synthesized.owner.stringValue()),
            name = profile.names[synthesized.key]
               ?: (names.typeName(synthesized.owner.stringValue()) + names.typeName(synthesized.property.stringValue())),
            kind = TermKind.SYNTHESIZED,
            namespaceSuffix = names.namespaceSuffixFor(synthesized.owner)
         )
      })
      names.assign(terms.relationshipEnds.keys.map { key ->
         val member = key.unionMember
         if (member == null) {
            names.requestFor(key.property, TermKind.OBJECT_PROPERTY)
         } else {
            // A relationship for one member of a union domain, eg: hasObligorOfBond
            NameRequest(
               key = key.nameKey,
               iris = listOf(key.property.stringValue(), member.stringValue()),
               namespace = profile.namespaceFor(key.property.stringValue()),
               name = names.deriveName(key.property, TermKind.OBJECT_PROPERTY) + "Of" + names.typeName(member.stringValue()),
               kind = TermKind.OBJECT_PROPERTY,
               namespaceSuffix = names.namespaceSuffixFor(key.property)
            )
         }
      })
   }

   /**
    * The IRI each generated declaration was imported from, keyed by its qualified name.  Used to choose its package.
    */
   private val sourceIris = mutableMapOf<String, String>()

   private fun buildDocument(terms: OntologyTerms, conceptBodies: Map<IRI, ConceptBody>): TaxiDocument {
      // Concepts refer to each other, and to relationships that refer back to them, so they're created empty and defined last
      val concepts = terms.conceptClasses.associateWith { Concept.undefined(names.qualifiedName(it)) }
      val enums = terms.enums.associate { it.iri to buildEnum(it) }
      val collapsed = buildCollapsedTypes(terms.collapsed)
      val semanticTypes = buildSemanticTypes(terms)
      val synthesizedTypes = terms.synthesizedTypes.associate { synthesized ->
         val qualifiedName = names.qualifiedName(synthesized.key)
         report.add(
            ReportCode.SYNTHESIZED_TYPE,
            listOf(synthesized.owner.stringValue(), synthesized.property.stringValue()),
            taxiName = qualifiedName
         )
         (synthesized.owner to synthesized.property) to ObjectType(
            qualifiedName,
            ObjectTypeDefinition(
               inheritsFrom = listOf(semanticTypes.getValue(synthesized.property)),
               annotations = setOf(RdfAnnotations.synthesized()),
               compilationUnit = CompilationUnit.unspecified()
            )
         )
      }
      terms.genericSplits.forEach { (property, owners) ->
         report.addWithNames(
            ReportCode.GENERIC_PROPERTY_SPLIT,
            (listOf(property) + owners).map { it.stringValue() },
            owners.map { owner -> synthesizedTypes.getValue(owner to property).toQualifiedName().typeName },
            detail = "${property.localName} is used by ${owners.joinToString(", ") { it.localName }}, which don't inherit from each other"
         )
      }

      fun memberType(type: MemberType): Type = when (type) {
         is MemberType.OfProperty -> semanticTypes.getValue(type.property)
         is MemberType.OfClass -> enums[type.classIri] ?: collapsed.getValue(type.classIri)
         is MemberType.Synthesized -> synthesizedTypes.getValue(type.owner to type.property)
      }

      val relationships = terms.relationshipEnds.mapValues { (key, ends) ->
         report.add(ReportCode.RELATIONSHIP, key.property.stringValue(), taxiName = names.qualifiedName(key.nameKey))
         Relationship(
            names.qualifiedName(key.nameKey),
            RelationshipDefinition(
               source = concepts.getValue(ends.source),
               target = withCardinality(concepts.getValue(ends.target), ends.cardinality),
               targetNullable = ends.cardinality == Cardinality.ZeroOrOne,
               annotations = listOf(RdfAnnotations.iri(key.property.stringValue())),
               typeDoc = text.docFor(key.property),
               compilationUnit = CompilationUnit.unspecified()
            )
         )
      }
      terms.relationshipEnds.keys.groupBy { it.property }.filterValues { it.size > 1 }.forEach { (property, keys) ->
         report.addWithNames(
            ReportCode.IRI_DUPLICATE,
            listOf(property.stringValue()),
            keys.map { names.typeName(it.nameKey) },
            detail = "${keys.size} relationships carry @Iri(\"${property.stringValue()}\")"
         )
      }

      terms.conceptClasses.forEach { classIri ->
         val body = conceptBodies[classIri] ?: ConceptBody()
         val concept = concepts.getValue(classIri)
         concept.definition = ConceptDefinition(
            members = body.members.map { member ->
               report.add(ReportCode.CONCEPT_MEMBER, listOf(classIri.stringValue(), member.order))
               ConceptMember(
                  type = withCardinality(memberType(member.type), member.cardinality),
                  nullable = member.cardinality == Cardinality.ZeroOrOne
               )
            },
            restrictions = body.narrowings.map { narrowing ->
               report.add(
                  ReportCode.RELATIONSHIP_NARROWING,
                  listOf(classIri.stringValue(), narrowing.relationship.property.stringValue(), narrowing.target.stringValue())
               )
               ConceptRestriction(
                  relationship = relationships.getValue(narrowing.relationship),
                  targetType = withCardinality(concepts.getValue(narrowing.target), narrowing.cardinality),
                  nullable = narrowing.cardinality == Cardinality.ZeroOrOne
               )
            },
            inheritsFrom = terms.conceptHierarchy.parentsOf(classIri).map { concepts.getValue(it) },
            annotations = listOf(RdfAnnotations.iri(classIri.stringValue())),
            typeDoc = text.docFor(classIri),
            compilationUnit = CompilationUnit.unspecified()
         )
         report.add(ReportCode.CONCEPT, classIri.stringValue(), taxiName = concept.qualifiedName)
      }

      concepts.forEach { (iri, concept) -> sourceIris[concept.qualifiedName] = iri.stringValue() }
      enums.forEach { (iri, enum) -> sourceIris[enum.qualifiedName] = iri.stringValue() }
      collapsed.forEach { (iri, type) -> sourceIris[type.qualifiedName] = iri.stringValue() }
      semanticTypes.forEach { (iri, type) -> sourceIris[type.qualifiedName] = iri.stringValue() }
      // A synthesized type goes with the class it was made for
      synthesizedTypes.forEach { (owner, type) -> sourceIris[type.qualifiedName] = owner.first.stringValue() }
      relationships.forEach { (key, relationship) -> sourceIris[relationship.qualifiedName] = key.property.stringValue() }

      val types: Set<Type> = LinkedHashSet<Type>(
         concepts.values + enums.values + collapsed.values + semanticTypes.values.sortedBy { it.qualifiedName } + synthesizedTypes.values
      )
      return TaxiDocument(types, emptySet(), relationships = LinkedHashSet(relationships.values))
   }

   /**
    * An enum, with a constant for each named individual, named from the individual's local name.
    */
   private fun buildEnum(enumClass: EnumClass): EnumType {
      val qualifiedName = names.qualifiedName(enumClass.iri)
      val usedNames = mutableSetOf<String>()
      val values = enumClass.constants.map { constant ->
         val wanted = names.legalName(names.localName(constant))
         val name = if (usedNames.add(wanted)) {
            wanted
         } else {
            val numbered = generateSequence(2) { it + 1 }.map { "$wanted$it" }.first { it !in usedNames }
            usedNames.add(numbered)
            report.add(ReportCode.NAME_COLLISION, listOf(constant.stringValue()), detail = "another constant of ${enumClass.iri.localName} is called $wanted", taxiName = numbered)
            numbered
         }
         report.add(ReportCode.ENUM_CONSTANT, listOf(enumClass.iri.stringValue(), constant.stringValue()), taxiName = name)
         EnumValue(
            name = name,
            value = name,
            enumValueQualifiedName = EnumValue.enumValueQualifiedName(QualifiedName.from(qualifiedName), name),
            annotations = listOf(RdfAnnotations.iri(constant.stringValue())),
            typeDoc = text.docFor(constant)
         )
      }
      report.add(ReportCode.ENUM, enumClass.iri.stringValue(), taxiName = qualifiedName)
      return EnumType(
         qualifiedName,
         EnumDefinition(
            values = values,
            annotations = listOf(RdfAnnotations.iri(enumClass.iri.stringValue())),
            compilationUnit = CompilationUnit.unspecified(),
            valueType = PrimitiveType.STRING,
            typeDoc = text.docFor(enumClass.iri)
         )
      )
   }

   private fun buildCollapsedTypes(collapsed: List<CollapsedClass>): Map<IRI, ObjectType> {
      val types = mutableMapOf<IRI, ObjectType>()
      collapsed.forEach { collapsedClass ->
         val parent: Type = collapsedClass.parent?.let { types.getValue(it) } ?: collapsedClass.baseType
         val qualifiedName = names.qualifiedName(collapsedClass.iri)
         types[collapsedClass.iri] = ObjectType(
            qualifiedName,
            ObjectTypeDefinition(
               inheritsFrom = listOf(parent),
               annotations = setOf(RdfAnnotations.iri(collapsedClass.iri.stringValue())),
               typeDoc = text.docFor(collapsedClass.iri),
               compilationUnit = CompilationUnit.unspecified()
            )
         )
         report.add(ReportCode.COLLAPSED, collapsedClass.iri.stringValue(), detail = "written as a semantic type", taxiName = qualifiedName)
      }
      return types
   }

   private fun buildSemanticTypes(terms: OntologyTerms): Map<IRI, ObjectType> {
      val emitted = terms.datatypeProperties.toSet()
      val semanticTypes = mutableMapOf<IRI, ObjectType>()
      terms.propertyHierarchy.parentsFirst().filter { it in emitted }.forEach { property ->
         val parentType: Type = terms.propertyHierarchy.parentsOf(property).firstOrNull()
            ?.let { semanticTypes.getValue(it) }
            ?: terms.baseTypes[property]
            ?: PrimitiveType.STRING
         semanticTypes[property] = ObjectType(
            names.qualifiedName(property),
            ObjectTypeDefinition(
               inheritsFrom = listOf(parentType),
               annotations = setOf(RdfAnnotations.iri(property.stringValue())),
               typeDoc = text.docFor(property),
               compilationUnit = CompilationUnit.unspecified()
            )
         )
         report.add(ReportCode.SEMANTIC_TYPE, property.stringValue(), taxiName = names.qualifiedName(property))
      }
      return semanticTypes
   }

   /**
    * Counts the statements no rule used, so nothing is lost without a trace.
    */
   private fun reportUnusedStatements() {
      graph.unusedStatements().forEach { statement ->
         report.add(
            ReportCode.UNHANDLED_STATEMENT,
            listOf(describe(statement.subject), statement.predicate.stringValue()),
            detail = describe(statement.`object`)
         )
      }
   }

   private fun describe(value: org.eclipse.rdf4j.model.Value): String = when {
      value is IRI -> value.stringValue()
      value is Resource -> "(anonymous)"
      else -> value.stringValue()
   }

   private fun withCardinality(type: Type, cardinality: Cardinality): Type {
      return if (cardinality == Cardinality.Many) ArrayType(type, CompilationUnit.unspecified()) else type
   }
}
