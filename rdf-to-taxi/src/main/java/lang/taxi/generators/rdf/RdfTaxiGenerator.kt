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
import lang.taxi.types.ObjectType
import lang.taxi.types.ObjectTypeDefinition
import lang.taxi.types.PrimitiveType
import lang.taxi.types.Type
import org.eclipse.rdf4j.model.IRI

/**
 * The result of importing an ontology: the generated Taxi, and the report saying where every term ended up.
 *
 * The generated Taxi uses the annotations declared in [RdfAnnotations.taxi], which must be compiled alongside it.
 */
data class RdfImportResult(
   val code: GeneratedTaxiCode,
   val report: ImportReport,
   val document: TaxiDocument
) {
   val taxi: List<String>
      get() = code.taxi
}

/**
 * Imports an RDF / OWL ontology as Taxi:
 *
 * - each class becomes a concept, and `rdfs:subClassOf` between named classes becomes `inherits`
 * - each datatype property becomes a semantic type, and restrictions on it become concept members
 * - each object property with a domain and range becomes a relationship, and restrictions on it narrow the relationship
 *
 * Anything with no Taxi equivalent is left out and counted in the [ImportReport].
 * The ontology is read as it is: no reasoning is done, so run it through a reasoner first if inferred
 * statements matter.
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
      val terms = OntologyReading(graph, report, unstated).read()

      // Classes are named first, so they keep their names when a property wants the same one
      terms.allClasses.forEach { names.assign(it, TermKind.CLASS) }
      terms.datatypeProperties.forEach { names.assign(it, TermKind.DATATYPE_PROPERTY) }
      terms.relationshipEnds.keys.forEach { names.assign(it, TermKind.OBJECT_PROPERTY) }

      val conceptBodies = ConceptBodies(
         hierarchy = terms.classHierarchy,
         valueFacts = terms.valueFacts,
         linkFacts = terms.linkFacts,
         functionalProperties = terms.functionalProperties,
         relationships = terms.relationshipEnds,
         unstated = unstated
      ).compute(report)
      val document = buildDocument(terms, conceptBodies)
      val taxi = schemaWriter.generateSchemas(listOf(document))

      val importReport = report.build(sourceNames)
      val logger = Logger()
      importReport.entries(ReportBucket.NEEDS_DECISION).forEach { entry ->
         logger.warn("${entry.code}: ${entry.iris.joinToString(", ")}${entry.detail?.let { " ($it)" } ?: ""}")
      }
      return RdfImportResult(GeneratedTaxiCode(taxi, logger.messages), importReport, document)
   }

   private fun buildDocument(terms: OntologyTerms, conceptBodies: Map<IRI, ConceptBody>): TaxiDocument {
      // Concepts refer to each other, and to relationships that refer back to them, so they're created empty and defined last
      val concepts = terms.allClasses.associateWith { Concept.undefined(names.qualifiedName(it)) }

      val semanticTypes = mutableMapOf<IRI, ObjectType>()
      terms.propertyHierarchy.parentsFirst().forEach { property ->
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

      val relationships = terms.relationshipEnds.mapValues { (property, ends) ->
         report.add(ReportCode.RELATIONSHIP, property.stringValue(), taxiName = names.qualifiedName(property))
         Relationship(
            names.qualifiedName(property),
            RelationshipDefinition(
               source = concepts.getValue(ends.source),
               target = withCardinality(concepts.getValue(ends.target), ends.cardinality),
               targetNullable = ends.cardinality == Cardinality.ZeroOrOne,
               annotations = listOf(RdfAnnotations.iri(property.stringValue())),
               typeDoc = text.docFor(property),
               compilationUnit = CompilationUnit.unspecified()
            )
         )
      }

      terms.allClasses.forEach { classIri ->
         val body = conceptBodies[classIri] ?: ConceptBody()
         val concept = concepts.getValue(classIri)
         concept.definition = ConceptDefinition(
            members = body.members.map { member ->
               report.add(ReportCode.CONCEPT_MEMBER, listOf(classIri.stringValue(), member.property.stringValue()))
               ConceptMember(
                  type = withCardinality(semanticTypes.getValue(member.property), member.cardinality),
                  nullable = member.cardinality == Cardinality.ZeroOrOne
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
                  nullable = narrowing.cardinality == Cardinality.ZeroOrOne
               )
            },
            inheritsFrom = terms.classHierarchy.parentsOf(classIri).map { concepts.getValue(it) },
            annotations = listOf(RdfAnnotations.iri(classIri.stringValue())),
            typeDoc = text.docFor(classIri),
            compilationUnit = CompilationUnit.unspecified()
         )
         report.add(ReportCode.CONCEPT, classIri.stringValue(), taxiName = concept.qualifiedName)
      }

      val types: Set<Type> = LinkedHashSet<Type>(concepts.values + semanticTypes.values.sortedBy { it.qualifiedName })
      return TaxiDocument(types, emptySet(), relationships = LinkedHashSet(relationships.values))
   }

   private fun withCardinality(type: Type, cardinality: Cardinality): Type {
      return if (cardinality == Cardinality.Many) ArrayType(type, CompilationUnit.unspecified()) else type
   }
}
