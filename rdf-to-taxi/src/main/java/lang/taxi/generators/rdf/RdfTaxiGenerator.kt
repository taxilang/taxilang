package lang.taxi.generators.rdf

import lang.taxi.TaxiDocument
import lang.taxi.generators.GeneratedTaxiCode
import lang.taxi.generators.Logger
import lang.taxi.generators.SchemaWriter
import lang.taxi.ontology.Cardinality
import lang.taxi.ontology.Relationship
import lang.taxi.ontology.RelationshipDefinition
import lang.taxi.types.Annotation
import lang.taxi.types.ArrayType
import lang.taxi.types.CompilationUnit
import lang.taxi.types.Concept
import lang.taxi.types.ConceptDefinition
import lang.taxi.types.ConceptMember
import lang.taxi.types.ConceptParticipation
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
   val ontologies: List<OntologyHeader> = emptyList(),
   /**
    * The names given in this import, to be kept by the next one.
    */
   val lock: NameLock = NameLock(),
   /**
    * What changed since the import that wrote the lock file this one was given.  Null when there was no lock file.
    */
   val changes: ChangeSummary? = null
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
 * - each datatype property becomes one semantic type, a member of every concept whose restrictions use it
 * - each object property becomes one relationship.  A single named domain is its source, and a single named range
 *   its target.  Each class whose restrictions use it takes part in it, listing it in its body, and narrowing it
 *   when an `owl:allValuesFrom` says what every value is
 * - classes the profile lists (or that list their members with `owl:oneOf`) become enums
 * - classes the profile lists as only wrapping a value become semantic types
 *
 * The importer never writes something the ontology doesn't say.  An axiom Taxi can't act on (such as
 * `owl:someValuesFrom`) is kept as an `@OwlStatement` on the declaration it belongs to.  Anything else with no Taxi
 * equivalent is left out and counted in the [ImportReport].
 * The ontology is read as it is: no reasoning is done, so run it through a reasoner first if inferred
 * statements matter.
 *
 * Throws [RdfImportException] when the profile names terms the ontology doesn't contain.
 */
class RdfTaxiGenerator(
   private val profile: RdfImportProfile = RdfImportProfile(),
   private val schemaWriter: SchemaWriter = SchemaWriter(),
   /**
    * The lock file written by the previous import, if there was one.  Terms keep the names it records.
    */
   private val previousLock: NameLock? = null,
   /**
    * The name of the package the import is written into (eg: `taxonomies/qudt`).  Terms whose IRI the profile's
    * `namespaces` doesn't map are written under a namespace named after it (eg: `qudt.dcterms`), unless the profile
    * sets `defaultNamespace`.  When not given, the profile's `defaultPackage` is used, or the import's only package.
    */
   private val packageName: String? = null
) {
   /**
    * Imports the files listed in the profile.
    */
   fun generate(): RdfImportResult = generate(profile.sourcePaths.map { RdfSource.fromFile(it) })

   fun generate(sources: List<RdfSource>): RdfImportResult {
      val graph = OntologyGraph.load(sources)
      return OntologyImport(graph, profile, previousLock, packageName).run(sources.map { it.name }, schemaWriter)
   }

   fun generate(turtle: String): RdfImportResult = generate(listOf(RdfSource("source.ttl", turtle)))
}

/**
 * One run of the importer over a loaded ontology.
 */
private class OntologyImport(
   private val graph: OntologyGraph,
   private val profile: RdfImportProfile,
   private val previousLock: NameLock?,
   private val packageName: String?
) {
   companion object {
      private val valueFactory = org.eclipse.rdf4j.model.impl.SimpleValueFactory.getInstance()

      /**
       * Properties ontologies use to name the term that replaces a deprecated one.
       */
      private val replacedByProperties = listOf(
         valueFactory.createIRI("http://purl.org/dc/terms/isReplacedBy"),
         valueFactory.createIRI("http://purl.obolibrary.org/obo/IAO_0100001")
      )
   }

   private val report = ImportReportBuilder()
   private val text = TermText(graph, profile.source.language)
   private val namespaces = TermNamespaces(profile, graph, report, previousLock)
   private val names = TermNames(profile, text, report, namespaces, previousLock)
   private val unstated = profile.unstatedCardinality.cardinality

   fun run(sourceNames: List<String>, schemaWriter: SchemaWriter): RdfImportResult {
      val terms = OntologyReading(graph, profile, report, unstated).read()
      val packaging = Packaging(graph, text, profile, report)
      val relationshipEnds = assignNames(terms, packageName ?: packaging.onlyPackageName)

      val conceptBodies = ConceptBodies(
         hierarchy = terms.conceptHierarchy,
         valueFacts = terms.valueFacts,
         linkFacts = terms.linkFacts,
         functionalProperties = terms.functionalProperties,
         relationships = relationshipEnds,
         classAxioms = terms.classAxioms,
         unstated = unstated
      ).compute(report)
      val document = buildDocument(terms, relationshipEnds, conceptBodies)
      val taxi = schemaWriter.generateSchemas(listOf(document), SchemaWriter.ImportLocation.WriteImportsInline)
      val packages = packaging.buildPackages(document, sourceIris, schemaWriter)
      val lock = buildLock(packages, packaging)
      val changes = previousLock?.let { ChangeSummary.between(it, lock) }
      reportUnusedStatements()

      val importReport = report.build(sourceNames, changes)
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
         packaging.headers,
         lock,
         changes
      )
   }

   private fun buildLock(packages: List<GeneratedPackage>, packaging: Packaging): NameLock {
      return NameLock(
         packages = packages.associate { it.name to it.version }.toSortedMap(),
         namespaces = namespaces.derivedNamespaces,
         names = names.assigned.map { (request, qualifiedName) ->
            val iri = request.iris.singleOrNull()?.let { valueFactory.createIRI(it) }
            LockedName(
               key = request.key,
               kind = request.declarationKind,
               name = qualifiedName,
               packageName = packaging.packageOf(qualifiedName),
               label = iri?.let { text.label(it) },
               deprecated = iri?.let { deprecation(it) != null } ?: false
            )
         }.sortedBy { it.key }
      )
   }

   /**
    * A term marked `owl:deprecated true` is still written, with `@Deprecated` and a line in its docs.
    * [replacedBy] is the term that replaces it, when the ontology says (`dcterms:isReplacedBy`, or OBO's "term replaced by").
    */
   private data class Deprecation(val replacedBy: String?)

   private val deprecations = mutableMapOf<IRI, Deprecation?>()

   private fun deprecation(iri: IRI): Deprecation? = deprecations.getOrPut(iri) {
      if (!graph.isTrue(iri, org.eclipse.rdf4j.model.vocabulary.OWL.DEPRECATED)) {
         null
      } else {
         val replacedBy = replacedByProperties.flatMap { graph.objects(iri, it) }.map { it.stringValue() }.sorted().firstOrNull()
         report.add(ReportCode.DEPRECATED, listOfNotNull(iri.stringValue(), replacedBy))
         Deprecation(replacedBy)
      }
   }

   private fun annotationsFor(iri: IRI, axioms: List<String> = emptyList()): List<Annotation> =
      listOfNotNull(RdfAnnotations.iri(iri.stringValue()), deprecation(iri)?.let { RdfAnnotations.deprecated(it.replacedBy) }) +
         axiomAnnotations(listOf(iri.stringValue()), axioms)

   /**
    * The `@OwlStatement` annotations for axioms kept on a declaration (or a line in a concept's body), each counted in the report.
    * [iris] are the terms the declaration or line comes from.
    */
   private fun axiomAnnotations(iris: List<String>, axioms: List<String>): List<Annotation> = axioms.map { axiom ->
      report.add(ReportCode.OWL_STATEMENT_PRESERVED, iris, detail = axiom)
      RdfAnnotations.owlStatement(axiom)
   }

   private fun docFor(iri: IRI): String? {
      val deprecated = deprecation(iri)?.let { deprecation ->
         if (deprecation.replacedBy == null) "Deprecated." else "Deprecated. Replaced by ${deprecation.replacedBy}."
      }
      return listOfNotNull(text.docFor(iri), deprecated).joinToString("\n\n").ifEmpty { null }
   }

   /**
    * Classes are named first, so they keep their names when something else wants the same one.
    * Then datatype properties, and relationships.
    *
    * Returns the relationships to write: an object property that is also a class or a datatype property is
    * imported as that, and reported, as a relationship can't share its name.
    * [packageName] is the package the import is written into, which terms the profile doesn't map are named after.
    */
   private fun assignNames(terms: OntologyTerms, packageName: String?): Map<IRI, RelationshipEnds> {
      val classes = (terms.conceptClasses + terms.enums.map { it.iri } + terms.collapsed.map { it.iri }).sortedBy { it.stringValue() }
      val enums = terms.enums.map { it.iri }.toSet()
      val collapsed = terms.collapsed.map { it.iri }.toSet()
      fun classKind(classIri: IRI) = when (classIri) {
         in enums -> DeclarationKind.ENUM
         in collapsed -> DeclarationKind.SEMANTIC_TYPE
         else -> DeclarationKind.CONCEPT
      }
      namespaces.choose(classes + terms.datatypeProperties + terms.relationshipEnds.keys, packageName)
      // Later batches go first here, so a key that is also named in an earlier batch is held for that one
      names.reserveLockedNames(
         terms.relationshipEnds.keys.associate { it.stringValue() to DeclarationKind.RELATIONSHIP } +
            terms.datatypeProperties.associate { it.stringValue() to DeclarationKind.SEMANTIC_TYPE } +
            classes.associate { it.stringValue() to classKind(it) }
      )
      names.assign(classes.map { classIri -> names.requestFor(classIri, TermKind.CLASS, classKind(classIri)) })
      names.assign(terms.datatypeProperties.map { names.requestFor(it, TermKind.DATATYPE_PROPERTY, DeclarationKind.SEMANTIC_TYPE) })
      val (alreadyNamed, relationshipEnds) = terms.relationshipEnds.entries.partition { (property, _) -> names.isNamed(property.stringValue()) }
      alreadyNamed.forEach { (property, _) ->
         report.add(
            ReportCode.RELATIONSHIP_NAME_TAKEN,
            property.stringValue(),
            detail = "${property.localName} is also declared as a class or a datatype property, and imported as that, so no relationship was written",
            taxiName = names.qualifiedName(property)
         )
      }
      names.assign(relationshipEnds.map { (property, _) -> names.requestFor(property, TermKind.OBJECT_PROPERTY, DeclarationKind.RELATIONSHIP) })
      return relationshipEnds.associate { it.key to it.value }
   }

   /**
    * The IRI each generated declaration was imported from, keyed by its qualified name.  Used to choose its package.
    */
   private val sourceIris = mutableMapOf<String, String>()

   private fun buildDocument(
      terms: OntologyTerms,
      relationshipEnds: Map<IRI, RelationshipEnds>,
      conceptBodies: Map<IRI, ConceptBody>
   ): TaxiDocument {
      // Concepts refer to each other, and to relationships that refer back to them, so they're created empty and defined last
      val concepts = terms.conceptClasses.associateWith { Concept.undefined(names.qualifiedName(it)) }
      val enums = terms.enums.associate { it.iri to buildEnum(it) }
      val collapsed = buildCollapsedTypes(terms.collapsed)
      val semanticTypes = buildSemanticTypes(terms)

      fun memberType(type: MemberType): Type = when (type) {
         is MemberType.OfProperty -> semanticTypes.getValue(type.property)
         is MemberType.OfClass -> enums[type.classIri] ?: collapsed.getValue(type.classIri)
      }

      val relationships = relationshipEnds.mapValues { (property, ends) ->
         val qualifiedName = names.qualifiedName(property)
         report.add(ReportCode.RELATIONSHIP, property.stringValue(), taxiName = qualifiedName)
         Relationship(
            qualifiedName,
            RelationshipDefinition(
               source = ends.source?.let { concepts.getValue(it) },
               target = ends.target?.let { withCardinality(concepts.getValue(it), ends.cardinality) },
               targetNullable = ends.target != null && ends.cardinality == Cardinality.ZeroOrOne,
               annotations = annotationsFor(property, terms.declarationAxioms[property].orEmpty()),
               typeDoc = docFor(property),
               compilationUnit = CompilationUnit.unspecified()
            )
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
                  nullable = member.cardinality == Cardinality.ZeroOrOne,
                  annotations = axiomAnnotations(listOf(classIri.stringValue(), member.order), member.axioms)
               )
            },
            restrictions = body.narrowings.map { narrowing ->
               report.add(
                  ReportCode.RELATIONSHIP_NARROWING,
                  listOf(classIri.stringValue(), narrowing.property.stringValue(), narrowing.target.stringValue())
               )
               ConceptRestriction(
                  relationship = relationships.getValue(narrowing.property),
                  targetType = withCardinality(concepts.getValue(narrowing.target), narrowing.cardinality),
                  nullable = narrowing.cardinality == Cardinality.ZeroOrOne,
                  annotations = axiomAnnotations(listOf(classIri.stringValue(), narrowing.property.stringValue()), narrowing.axioms)
               )
            },
            participations = body.participations.map { participation ->
               ConceptParticipation(
                  relationship = relationships.getValue(participation.property),
                  annotations = axiomAnnotations(listOf(classIri.stringValue(), participation.property.stringValue()), participation.axioms)
               )
            },
            inheritsFrom = terms.conceptHierarchy.parentsOf(classIri).map { concepts.getValue(it) },
            annotations = annotationsFor(classIri, body.axioms),
            typeDoc = docFor(classIri),
            compilationUnit = CompilationUnit.unspecified()
         )
         report.add(ReportCode.CONCEPT, classIri.stringValue(), taxiName = concept.qualifiedName)
      }
      reportAxiomsWithNoDeclaration(terms, relationshipEnds.keys + semanticTypes.keys)

      concepts.forEach { (iri, concept) -> sourceIris[concept.qualifiedName] = iri.stringValue() }
      enums.forEach { (iri, enum) -> sourceIris[enum.qualifiedName] = iri.stringValue() }
      collapsed.forEach { (iri, type) -> sourceIris[type.qualifiedName] = iri.stringValue() }
      semanticTypes.forEach { (iri, type) -> sourceIris[type.qualifiedName] = iri.stringValue() }
      relationships.forEach { (property, relationship) -> sourceIris[relationship.qualifiedName] = property.stringValue() }

      val types: Set<Type> = LinkedHashSet<Type>(
         concepts.values + enums.values + collapsed.values + semanticTypes.values.sortedBy { it.qualifiedName }
      )
      return TaxiDocument(types, emptySet(), relationships = LinkedHashSet(relationships.values))
   }

   /**
    * A domain or range kept for a property that isn't written as a relationship or semantic type (eg: it links to
    * an enum, so became a member) has nowhere to go, so it's reported.
    */
   private fun reportAxiomsWithNoDeclaration(terms: OntologyTerms, declared: Set<IRI>) {
      terms.declarationAxioms.filterKeys { it !in declared }.forEach { (property, axioms) ->
         axioms.forEach { axiom ->
            report.add(
               ReportCode.UNSUPPORTED_CLASS_EXPRESSION,
               property.stringValue(),
               detail = "$axiom, on ${property.localName}, which isn't written as a relationship or semantic type"
            )
         }
      }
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
            annotations = annotationsFor(constant),
            typeDoc = docFor(constant)
         )
      }
      report.add(ReportCode.ENUM, enumClass.iri.stringValue(), taxiName = qualifiedName)
      return EnumType(
         qualifiedName,
         EnumDefinition(
            values = values,
            annotations = annotationsFor(enumClass.iri),
            compilationUnit = CompilationUnit.unspecified(),
            valueType = PrimitiveType.STRING,
            typeDoc = docFor(enumClass.iri)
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
               annotations = annotationsFor(collapsedClass.iri).toSet(),
               typeDoc = docFor(collapsedClass.iri),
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
               annotations = annotationsFor(property, terms.declarationAxioms[property].orEmpty()).toSet(),
               typeDoc = docFor(property),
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
