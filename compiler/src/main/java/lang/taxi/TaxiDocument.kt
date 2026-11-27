package lang.taxi

import com.google.common.collect.Multimaps
import lang.taxi.expressions.Expression
import lang.taxi.functions.Function
import lang.taxi.ontology.Intent
import lang.taxi.ontology.Relationship
import lang.taxi.ontology.Satisfaction
import lang.taxi.policies.Policy
import lang.taxi.query.TaxiQlQuery
import lang.taxi.services.Service
import lang.taxi.types.Annotatable
import lang.taxi.types.Annotation
import lang.taxi.types.AnnotationType
import lang.taxi.types.ArrayType
import lang.taxi.types.Arrays
import lang.taxi.types.AttributePath
import lang.taxi.types.CompilationUnit
import lang.taxi.types.Compiled
import lang.taxi.types.Concept
import lang.taxi.types.EnumType
import lang.taxi.types.ImportableToken
import lang.taxi.types.IntersectionType
import lang.taxi.types.MapType
import lang.taxi.types.Named
import lang.taxi.types.ObjectType
import lang.taxi.types.PrimitiveType
import lang.taxi.types.QualifiedName
import lang.taxi.types.StreamType
import lang.taxi.types.Type
import lang.taxi.types.TypeAlias
import lang.taxi.types.TypeReference
import lang.taxi.types.UnionType
import lang.taxi.types.View
import lang.taxi.types.annotationOrInheritedAnnotation
import lang.taxi.utils.log


fun TaxiParser.QualifiedNameContext.toAttributePath(): AttributePath {
   return AttributePath(this.identifier().map { it.text })
}

class NamespacedTaxiDocument(
   val namespace: String,
   types: Set<Type>,
   services: Set<Service>,
   policies: Set<Policy>,
   functions: Set<Function>,
   intents: Set<Intent> = emptySet(),
   relationships: Set<Relationship> = emptySet()
) : TaxiDocument(types, services, policies, functions, intents = intents, relationships = relationships)

// Note:  Changed types & services from List<> to Set<>
// as ordering shouldn't matter, only content.
// However, I suspect there was a reason these were Lists, so leaving this note here to remind me
open class TaxiDocument(
   val types: Set<Type>,
   val services: Set<Service>,
   val policies: Set<Policy> = emptySet(),
   val functions: Set<Function> = emptySet(),
   val annotations: Set<Annotation> = emptySet(),
   val views: Set<View> = emptySet(),
   val queries: Set<TaxiQlQuery> = emptySet(),
   val expressions: Set<Expression> = emptySet(),
   val intents: Set<Intent> = emptySet(),
   val relationships: Set<Relationship> = emptySet(),
   /**
    * The compiler passes the resolver it used to check the schema, so the work isn't done twice.
    * Leave it out and one is created for this document when it's first used.
    */
   sharedSatisfaction: Satisfaction? = null
) {
   /**
    * Decides which models satisfy which concepts, and which operations satisfy which intents.  See [Satisfaction].
    */
   val satisfaction: Satisfaction by lazy { sharedSatisfaction ?: Satisfaction(types, services, relationships) }

   private val equality = ImmutableEquality(this, TaxiDocument::types, TaxiDocument::services)
   private val typeMap = types.associateBy { it.qualifiedName }
   private val servicesMap = services.associateBy { it.qualifiedName }
   private val policiesMap = policies.associateBy { it.qualifiedName }
   private val functionsMap = functions.associateBy { it.qualifiedName }
   private val viewMap = views.associateBy { it.qualifiedName }
   private val queriesMap = queries.associateBy { it.qualifiedName }
   private val intentsMap = intents.associateBy { it.qualifiedName }
   private val relationshipsMap = relationships.associateBy { it.qualifiedName }

   val annotationTypes = types.filterIsInstance<AnnotationType>()

   /**
    * The symbols another source can import from this document, indexed for lookup.
    *
    * Prepared the first time something imports this document, then shared by every
    * compilation that imports it, so the same set of types is only indexed once.
    */
   internal val importedSymbols: ImportedSymbols by lazy {
      val importableTokens: Set<ImportableToken> = types.plus(functions).plus(services).plus(intents).plus(relationships)
      ImportedSymbols(importableTokens)
   }

   /**
    * Collects a list of annotations that were used throughout, but have not been declared.
    * We return annotation qualified names only, not full annotation instances, as the
    * contract for annotations is undefined, so the set of parameters being used is not likely
    * to be consistent.
    */
   val undeclaredAnnotationNames by lazy {
      val annotationsOnTypes = this.types
         .filterIsInstance<ObjectType>()
         .flatMap { type ->
            type.annotations + type.fields.flatMap { it.annotations }
         }
      val annotationsOnServices = this.services
         .flatMap { service ->
            service.annotations + service.operations.flatMap { it.annotations }
         }
      (annotationsOnServices + annotationsOnTypes)
         // find the annotations that don't have types
         .filter { annotation -> annotation.type == null }
         .map { QualifiedName.from(it.qualifiedName) }
         .distinct()
   }

   companion object {

      fun empty(): TaxiDocument {
         return TaxiDocument(emptySet(), emptySet())
      }
      val EMPTY: TaxiDocument = empty()
   }

   fun namedSymbolOrNull(qualifiedName: String): Named? {
      return when {
         containsType(qualifiedName) -> type(qualifiedName)
         containsFunction(qualifiedName) -> function(qualifiedName)
         containsService(qualifiedName) -> service(qualifiedName)
         containsPolicy(qualifiedName) -> policy(qualifiedName)
         containsQuery(qualifiedName) -> query(qualifiedName)
         containsIntent(qualifiedName) -> intent(qualifiedName)
         containsRelationship(qualifiedName) -> relationship(qualifiedName)
         else -> null
      }
   }

   fun importableToken(qualifiedName: String): ImportableToken {
      return when {
         containsType(qualifiedName) -> type(qualifiedName)
         containsFunction(qualifiedName) -> function(qualifiedName)
         containsService(qualifiedName) -> service(qualifiedName)
         containsIntent(qualifiedName) -> intent(qualifiedName)
         containsRelationship(qualifiedName) -> relationship(qualifiedName)
         else -> error("Importable token $qualifiedName is not defined")
      }
   }

   fun containsQuery(qualifiedName: String): Boolean {
      return queriesMap.containsKey(qualifiedName)
   }
   fun query(qualifiedName: String): TaxiQlQuery {
      return query(QualifiedName.from(qualifiedName))
   }

   fun query(qualifiedName: QualifiedName): TaxiQlQuery {
      return queries.singleOrNull { it.name == qualifiedName }
         ?: error("No query named ${qualifiedName.fullyQualifiedName} is present")
   }

   fun type(qualifiedName: String): Type {
      return type(QualifiedName.from(qualifiedName))
   }

   fun type(qualifiedName: QualifiedName): Type {
      if (Arrays.isArray(qualifiedName)) {
         return when {
            qualifiedName.parameters.isEmpty() -> {
               log().warn("Requested raw array.  This is strongly discouraged.  Tsk Tsk Tsk.")
               ArrayType.untyped()
            }

            qualifiedName.parameters.size == 1 -> {
               val innerType = type(qualifiedName.parameters.first())
               ArrayType(innerType, CompilationUnit.unspecified())
            }

            else -> error("Cannot construct an array with multiple type parameters")
         }
      }
      if (StreamType.isStreamTypeName(qualifiedName)) {
         return when {
            qualifiedName.parameters.isEmpty() -> {
               log().warn("Requested raw stream.  This is strongly discouraged.  Tsk Tsk Tsk.")
               StreamType.untyped()
            }

            qualifiedName.parameters.size == 1 -> {
               val innerType = type(qualifiedName.parameters.first())
               StreamType(innerType, CompilationUnit.unspecified())
            }

            else -> error("Cannot construct an array with multiple type parameters")
         }
      }
      if (TypeReference.isTypeReferenceTypeName(qualifiedName)) {
         return when {
            qualifiedName.parameters.isEmpty() -> {
               log().warn("Requested raw TypeReference.  This is doesn't really make any sense, but whatevs")
               TypeReference.untyped()
            }

            qualifiedName.parameters.size == 1 -> {
               val innerType = type(qualifiedName.parameters.first())
               TypeReference(innerType, CompilationUnit.unspecified())
            }

            else -> error("Cannot construct an array with multiple type parameters")
         }
      }

      if (MapType.isMapTypeName(qualifiedName)) {
         return when {
            qualifiedName.parameters.isEmpty() -> MapType.untyped()
            qualifiedName.parameters.size == 2 -> {
               MapType(
                  keyType = type(qualifiedName.parameters[0]),
                  valueType = type(qualifiedName.parameters[1]),
                  source = CompilationUnit.unspecified()
               )
            }

            else -> error("A map expects either 0 or 2 parameters")
         }
      }

      if (UnionType.isUnionType(qualifiedName)) {
         val types = UnionType.getTypeNames(qualifiedName).map {
            type(it)
         }
         return UnionType(types, emptyList(), CompilationUnit.unspecified())
      }
      if (IntersectionType.isIntersectionType(qualifiedName)) {
         val types = IntersectionType.getTypeNames(qualifiedName).map {
            type(it)
         }
         return IntersectionType(types, emptyList(), CompilationUnit.unspecified())
      }

      if (PrimitiveType.isPrimitiveType(qualifiedName.toString())) {
         return PrimitiveType.fromDeclaration(qualifiedName.toString())
      }

      return typeMap[qualifiedName.toString()] ?:
         error("No type named $qualifiedName defined")

   }

   // This is a placeholder for when we start to seperate models and types
   fun model(name: String) = objectType(name)

   fun view(name: String) = viewMap[name]

   fun containsImportable(tokenName: String): Boolean {
      return typeMap.containsKey(tokenName) || functionsMap.containsKey(tokenName) || servicesMap.containsKey(tokenName)
         || intentsMap.containsKey(tokenName) || relationshipsMap.containsKey(tokenName)
   }

   fun containsType(typeName: String) = typeMap.containsKey(typeName)
   fun containsService(serviceName: String) = servicesMap.containsKey(serviceName)
   fun containsFunction(functionName: String) = functionsMap.containsKey(functionName)
   fun containsIntent(intentName: String) = intentsMap.containsKey(intentName)
   fun containsRelationship(relationshipName: String) = relationshipsMap.containsKey(relationshipName)

   override fun hashCode() = equality.hash()
   override fun equals(other: Any?) = equality.isEqualTo(other)

   fun toNamespacedDocs(): List<NamespacedTaxiDocument> {
      val typesByNamespace = Multimaps.index(types) { it!!.toQualifiedName().namespace }
      val servicesByNamespace = Multimaps.index(services) { it!!.toQualifiedName().namespace }
      val policiesByNamespace = Multimaps.index(policies) { it!!.toQualifiedName().namespace }
      val functionsByNamespace = Multimaps.index(functions) { it!!.toQualifiedName().namespace }
      val intentsByNamespace = Multimaps.index(intents) { it!!.toQualifiedName().namespace }
      val relationshipsByNamespace = Multimaps.index(relationships) { it!!.toQualifiedName().namespace }
      val namespaces = typesByNamespace.keySet() + servicesByNamespace.keySet() +
         intentsByNamespace.keySet() + relationshipsByNamespace.keySet()

      return namespaces.map { namespace ->
         NamespacedTaxiDocument(
            namespace,
            types = typesByNamespace.get(namespace)?.toSet() ?: emptySet(),
            services = servicesByNamespace.get(namespace)?.toSet() ?: emptySet(),
            policies = policiesByNamespace.get(namespace)?.toSet() ?: emptySet(),
            functions = functionsByNamespace.get(namespace)?.toSet() ?: emptySet(),
            intents = intentsByNamespace.get(namespace)?.toSet() ?: emptySet(),
            relationships = relationshipsByNamespace.get(namespace)?.toSet() ?: emptySet()
         )
      }
   }

   fun objectType(name: String): ObjectType {
      return type(name) as ObjectType
   }

   fun typeAlias(name: String): TypeAlias {
      return type(name) as TypeAlias
   }

   fun enumType(qualifiedName: String): EnumType {
      return type(qualifiedName) as EnumType
   }

   fun concept(qualifiedName: String): Concept {
      return type(qualifiedName) as Concept
   }

   fun service(qualifiedName: String): Service {
      return servicesMap[qualifiedName] ?: error("Service $qualifiedName is not defined")
   }

   fun function(qualifiedName: String): Function {
      return functionsMap[qualifiedName] ?: error("Function $qualifiedName is not defined")
   }

   fun intent(qualifiedName: String): Intent {
      return intentsMap[qualifiedName] ?: error("Intent $qualifiedName is not defined")
   }

   fun relationship(qualifiedName: String): Relationship {
      return relationshipsMap[qualifiedName] ?: error("Relationship $qualifiedName is not defined")
   }

   fun annotation(qualifiedName: String): AnnotationType {
      return type(qualifiedName) as AnnotationType
   }

   /**
    * Returns all schema members where they (or one of their inherited types)
    * has an annotation with the provided annotation type.
    *
    * If the annotation is a subtype of the requested annotationType, it is also included
    */
   fun membersWithAnnotation(annotationType: AnnotationType):List<Annotatable> {
      return types.filter {
         it.annotationOrInheritedAnnotation(annotationType).isNotEmpty()
      }

   }

   fun policy(qualifiedName: String): Policy {
      return policiesMap[qualifiedName] ?: error("Policy $qualifiedName is not defined")
   }

   fun containsPolicy(qualifiedName: String): Boolean {
      return policiesMap.containsKey(qualifiedName)
   }


   private fun Iterable<CompilationUnit>.declarationSites(): String {
      return this.joinToString { it.source.sourceName }
   }

   fun merge(other: TaxiDocument): TaxiDocument {
      val conflicts: List<Named> = collectConflictingTypes(other) + collectDuplicateServices(other) +
         collectConflicting(this.intents, other.intentsMap) +
         collectConflicting(this.relationships, other.relationshipsMap)
      val errors = conflicts.map {
         val site1 = (it as Compiled).compilationUnits.declarationSites()
         val site2 = (other.namedSymbolOrNull(it.qualifiedName) as Compiled).compilationUnits.declarationSites()
         DocumentStrucutreError("Attempted to redefine types with conflicting definition - ${it.qualifiedName} is defined in the following locations: $site1 which conflicts with the definition at $site2")
      }
      if (errors.isNotEmpty()) {
         throw DocumentMalformedException(errors)
      }

      // TODO : We should be merging where there are extensions in otherwise
      // equal type definitions.
      val duplicateNames = this.types.filter { other.containsType(it.qualifiedName) }.map { it.qualifiedName }

      return TaxiDocument(
         this.types + other.types.filterNot { duplicateNames.contains(it.qualifiedName) },
         this.services + other.services,
         this.policies + other.policies,
         this.functions + other.functions,
         this.annotations + other.annotations,
         this.views + other.views,
         this.queries + other.queries,
         intents = this.intents + other.intents,
         relationships = this.relationships + other.relationships
      )
   }

   /**
    * Returns the members of [mine] which are declared in [theirs] with a different definition
    */
   private fun <T : Named> collectConflicting(mine: Set<T>, theirs: Map<String, T>): List<T> {
      return mine.filter { member ->
         val otherMember = theirs[member.qualifiedName]
         otherMember != null && otherMember != member
      }
   }

   private fun collectDuplicateServices(other: TaxiDocument): List<Service> {
      val duplicateServices = this.services.filter { other.containsService(it.qualifiedName) }
      return duplicateServices.filter { it != other.service(it.qualifiedName) }

   }

   private fun collectConflictingTypes(other: TaxiDocument): List<Type> {
      val duplicateTypes = this.types.filter { other.containsType(it.qualifiedName) }
      // TODO : This should consider extensions.
      // If the underlying type definitions are the same, but one adds extensions,
      // that's valid.
      return duplicateTypes.filter { it != other.type(it.qualifiedName) }

   }
}
