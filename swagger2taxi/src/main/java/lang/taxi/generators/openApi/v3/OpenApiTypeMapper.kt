package lang.taxi.generators.openApi.v3


import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.oas.models.media.*
import lang.taxi.generators.Logger
import lang.taxi.generators.MemberRef
import lang.taxi.generators.NamingUtils
import lang.taxi.generators.NamingUtils.escapeIfContainsIllegalCharacters
import lang.taxi.generators.NamingUtils.replaceIllegalCharacters
import lang.taxi.generators.SchemaMetadataAnnotations
import lang.taxi.generators.TypeCandidate
import lang.taxi.generators.TypeRecommendation
import lang.taxi.generators.TypeDefinitionHelper
import lang.taxi.generators.TypeRecommendationContext
import lang.taxi.generators.TypeRecommender
import lang.taxi.generators.UntypedScalarTyping
import lang.taxi.generators.memberName
import lang.taxi.generators.openApi.OpenApiSourceDocument
import lang.taxi.ontology.Relationship
import lang.taxi.types.*
import lang.taxi.types.Annotation

/**
 * Generates taxi types from a spec's schemas.
 *
 * Alongside the types, it records where each member came from ([locations]) and how each
 * scalar member was typed ([typeRecommendations]), for the generator to report, and asks
 * [typeRecommender] about every scalar property, parameter and response the spec doesn't
 * type with `x-taxi-type`. Schemas are addressed by JSON pointer ([OpenApiPointers]) while
 * generating; [sourceDocument] turns those into the [CompilationUnit]s the generated objects
 * carry.
 *
 * Annotations declared with `x-taxi-annotations` are added to the field (on a property) or
 * to the type (on a component schema). `x-taxi-satisfies` is read the same way: on a property
 * it binds the field, and on a component schema it lists what the model satisfies. Problems
 * reading either are reported to [logger].
 */
class OpenApiTypeMapper(
   private val api: OpenAPI,
   val defaultNamespace: String,
   private val sourceDocument: OpenApiSourceDocument,
   private val typeRecommender: TypeRecommender,
   private val untypedScalars: UntypedScalarTyping,
   private val logger: Logger
) {

   private val _generatedTypes = mutableMapOf<QualifiedName, Type>()
   private val _locations = mutableMapOf<MemberRef, CompilationUnit>()
   private val _typeRecommendations = mutableMapOf<MemberRef, TypeRecommendation>()

   /** Where each member - type, field, service, operation, parameter - came from in the spec */
   val locations: Map<MemberRef, CompilationUnit> get() = _locations.toMap()

   /** How each scalar member was typed; see [lang.taxi.generators.GeneratedTaxiCode.typeRecommendations] */
   val typeRecommendations: Map<MemberRef, TypeRecommendation> get() = _typeRecommendations.toMap()

   val generatedTypes: Set<Type> get() = _generatedTypes.values.toSet()

   fun generateTypes() {
      api.components?.schemas
         ?.filter { it !is ArraySchema }
         ?.forEach { (name, schema) ->
            warnIfSatisfiesIgnored(name, schema)
            generateNamedTypeRecursively(
               schema,
               qualify(name),
               listOf(Modifier.CLOSED),
               path = OpenApiPointers.componentSchema(name)
            )
         }
   }

   /**
    * Only a model can satisfy concepts and relationships. A component schema that declares
    * `x-taxi-satisfies` but doesn't become a model - a scalar type, an enum, an array, or a
    * schema whose `x-taxi-type` has `create: false` - has it ignored, and reported here, once.
    */
   private fun warnIfSatisfiesIgnored(name: String, schema: Schema<*>) {
      if (!schema.declaresTaxiSatisfies) return
      val taxiExtension = schema.taxiExtension
      val reason = when {
         schema.isModel() && taxiExtension != null && !taxiExtension.shouldGenerateFor(schema) ->
            "its ${TaxiExtension.extensionKey} has create: false, so no model is generated from it. Declare satisfies where ${taxiExtension.name} is declared"

         schema.isModel() -> return
         schema.isEnum() -> "it's an enum, and only a model can satisfy concepts and relationships"
         schema.isArray() -> "it's an array, and only a model can satisfy concepts and relationships"
         else -> "it's a scalar type, and only a model can satisfy concepts and relationships. " +
            "To bind a field of this type, put ${TaxiSatisfiesExtension.extensionKey} on the property instead"
      }
      logger.warn("The ${TaxiSatisfiesExtension.extensionKey} on schema $name (${OpenApiPointers.componentSchema(name)}) has been ignored: $reason")
   }

   private fun generateNamedTypeRecursively(
      schema: Schema<*>,
      name: QualifiedName,
      modifiers: List<Modifier>,
      /**
       * A list of names that are explicity inherited (eg., for mapping common
       * types from a main taxonomy)
       * These are not validated
       */
      declaredSupertypes: List<String> = emptyList(),
      path: String
   ): Type {
      val taxiExtension = schema.taxiExtension
      return if (taxiExtension == null) {
         generate(name, schema, modifiers, declaredSupertypes, path)
      } else {
         val taxiExtName = qualify(taxiExtension.name)
         if (taxiExtension.shouldGenerateFor(schema)) {
            generate(taxiExtName, schema, modifiers, declaredSupertypes, path)
         } else {
            _generatedTypes.getOrPut(taxiExtName) {
               UnresolvedImportedType(taxiExtName.fullyQualifiedName)
            }
         }
      }
   }

   private fun generate(
      name: QualifiedName,
      schema: Schema<*>,
      modifiers: List<Modifier>,
      declaredSupertypes: List<String>,
      path: String
   ): Type =
      when {
         schema.isModel() -> generateModel(name, schema, modifiers, declaredSupertypes, path)
         schema.isEnum() -> enumTypeFor(schema, name, path)!!
         schema.isArray() -> toType(schema, name.typeName, modifiers, path, member = null)!!
         else -> {
            // The supertype of a named type is what the schema's own type maps to - never
            // something a recommender chose, so no member is passed.
            val supertype = toType(schema, name.typeName, modifiers, path, member = null)
            generateType(name, supertype, declaredSupertypes, path) { typeAnnotations(schema, name, path) }
         }
      }

   /**
    * Types the schema at [path] - a property's, a parameter's, a response's - which needn't
    * be a named component. [member] is the member this schema belongs to when it's the
    * member's own schema (so a scalar can be put to the recommender, and the decision recorded
    * against the member); null for schemas that aren't a member's own - an array's items, the
    * supertype of a type declared with `x-taxi-type` - which get the generator's default.
    */
   fun generateUnnamedTypeRecursively(
      schema: Schema<*>,
      context: String,
      modifiers: List<Modifier>,
      path: String,
      member: MemberRef?
   ): Type =
      getTypeFromExtensions(schema, modifiers, path, member)
         ?: schema.refWrappedForExtensions()?.getTypeFromRef(modifiers)
         ?: toType(schema, context, modifiers, path, member)
         ?: schema.`$ref`?.getTypeFromRef(modifiers)
         ?: generateModelIfAppropriate(schema, context, modifiers, path) ?: PrimitiveType.ANY

   private fun getTypeFromExtensions(
      schema: Schema<*>,
      modifiers: List<Modifier>,
      path: String,
      member: MemberRef?
   ): Type? {
      val explicitTaxiType = schema.taxiExtension ?: return null
      val type = generateNamedTypeRecursively(
         schema,
         qualify(explicitTaxiType.name),
         modifiers = modifiers,
         declaredSupertypes = explicitTaxiType.inherits,
         path = path
      )
      // A declared type isn't up for recommendation, but is recorded so that every scalar
      // member has a provenance.
      val primitive = primitiveTypeFor(schema)
      if (member != null && primitive != null) {
         _typeRecommendations[member] =
            TypeRecommendation.declared(qualify(explicitTaxiType.name), create = explicitTaxiType.shouldGenerateFor(schema), baseType = primitive)
      }
      return type
   }

   private fun generateModelIfAppropriate(
      schema: Schema<*>,
      context: String,
      modifiers: List<Modifier>,
      path: String
   ): Type? =
      if (schema.isModel()) {
         val name = anonymousModelName(context)
         generateModel(name, schema, modifiers, path = path)
      } else null

   private fun toType(
      schema: Schema<*>,
      context: String,
      modifiers: List<Modifier>,
      path: String,
      member: MemberRef?
   ): Type? =
      enumTypeFor(schema, qualify(context), path)
         ?: primitiveTypeFor(schema)?.let { primitive -> typeForScalar(primitive, schema, path, member) }
         ?: intermediateTypeFor(schema, path)
         ?: if (schema.isArray()) {
            makeArrayType(schema, context + "Element", modifiers, path)
         } else null

   private fun primitiveTypeFor(schema: Schema<*>) = when (schema) {
      is BooleanSchema -> PrimitiveType.BOOLEAN
      is DateSchema -> PrimitiveType.LOCAL_DATE
      is DateTimeSchema -> PrimitiveType.INSTANT
      is IntegerSchema -> PrimitiveType.INTEGER
      is NumberSchema -> PrimitiveType.DECIMAL
      is StringSchema -> PrimitiveType.STRING
      is JsonSchema -> primitiveTypeForOpenApi31(schema)
      else -> null
   }

   private fun enumTypeFor(schema: Schema<*>, enumName: QualifiedName, path: String): Type? {
      if (schema.enum.isNullOrEmpty()) {
         return null
      }
      return _generatedTypes.getOrPut(enumName) {
         val compilationUnit = locate(MemberRef.TypeRef(enumName.fullyQualifiedName), path)
         val enumValues = schema.enum
            .filterNotNull()
            .map { value ->
               EnumValue(
                  value.toString().escapeIfContainsIllegalCharacters(),
                  value.toString().escapeIfContainsIllegalCharacters(),
                  EnumValue.enumValueQualifiedName(enumName, value.toString())
               )
            }
         EnumType(
            enumName.fullyQualifiedName,
            EnumDefinition(
               enumValues,
               annotations = typeAnnotations(schema, enumName, path),
               compilationUnit = compilationUnit,
               valueType = PrimitiveType.STRING
            )
         )
      }
   }

   /**
    * The primitive for an OpenAPI 3.1 schema. The parser reads a 3.0 schema into a class
    * for its type and format (a `DateSchema` for a `string` with format `date`), but every
    * 3.1 schema is a [JsonSchema], so the type and format are read here instead - mapped as
    * the classes above are. A string format with a type of its own ([intermediateTypeFor])
    * isn't a primitive.
    */
   private fun primitiveTypeForOpenApi31(schema: JsonSchema): PrimitiveType? = when (schema.declaredType) {
      "boolean" -> PrimitiveType.BOOLEAN
      "integer" -> PrimitiveType.INTEGER
      "number" -> PrimitiveType.DECIMAL
      "string" -> when (schema.format) {
         "date" -> PrimitiveType.LOCAL_DATE
         "date-time" -> PrimitiveType.INSTANT
         in formatsWithOwnType -> null
         else -> PrimitiveType.STRING
      }

      else -> null
   }

   /**
    * String formats that get a type of their own, named after the format (`type password
    * inherits String`), rather than mapping straight to a primitive.
    */
   private fun intermediateTypeFor(schema: Schema<*>, path: String): Type? {
      val hasOwnType = when (schema) {
         is BinarySchema,
         is FileSchema,
         is ByteArraySchema,
         is PasswordSchema,
         is UUIDSchema,
         is EmailSchema -> true
         // OpenAPI 3.1: the same formats, on a plain JsonSchema
         is JsonSchema -> schema.declaredType == "string" && schema.format in formatsWithOwnType
         else -> false
      }
      return if (hasOwnType) {
         val formatTypeQualifiedName = qualify(schema.format)
         generateType(formatTypeQualifiedName, PrimitiveType.STRING, path = path)
      } else null
   }

   /**
    * Types a primitive-valued schema. When it's a member's own schema, the recommender is
    * asked first, and what was decided is recorded against the member. Nothing recommended
    * means [UntypedScalarTyping]: a type named for the member, or the primitive itself.
    * A scalar that isn't a member's own schema (an array's items, a request body) is the
    * primitive.
    */
   private fun typeForScalar(primitive: PrimitiveType, schema: Schema<*>, path: String, member: MemberRef?): Type {
      if (member == null) return primitive
      val defaultName = TypeDefinitionHelper.forMember(member).suggestName()
      val recommendation = typeRecommender.recommend(
         TypeRecommendationContext(
            member = member,
            name = member.memberName,
            baseType = primitive,
            formatType = formatTypeOf(schema),
            documentation = schema.description,
            defaultName = defaultName,
            defaultNamespace = defaultNamespace
         )
      )
      val resolved = recommendation.resolve {
         when (untypedScalars) {
            UntypedScalarTyping.SemanticType -> TypeCandidate.generatorDefault(defaultName, declareNewType = true, baseType = primitive)
            UntypedScalarTyping.Primitive -> TypeCandidate.generatorDefault(primitive.toQualifiedName(), declareNewType = false, baseType = primitive)
         }
      }
      _typeRecommendations[member] = resolved
      return typeFor(checkNotNull(resolved.selected) { "A resolved recommendation always has a selection" }, path)
   }

   /** The spec's own description of a scalar's type: `string`, `string/date-time`, `integer/int64` */
   private fun formatTypeOf(schema: Schema<*>): String? {
      val type = schema.declaredType ?: return null
      return listOfNotNull(type, schema.format).joinToString("/")
   }

   /** The type a [candidate] stands for: a primitive, an import of an existing type, or a new type declared at [path] */
   private fun typeFor(candidate: TypeCandidate, path: String): Type {
      val name = candidate.type.fullyQualifiedName
      val inheritsFrom = candidate.inheritsFrom
      return when {
         inheritsFrom != null -> generateType(candidate.type, typeNamed(inheritsFrom), path = path)
         PrimitiveType.isPrimitiveType(name) -> PrimitiveType.fromDeclaration(name)
         // Registered like a type declared with x-taxi-type and create: false, so the
         // generated taxi imports it.
         else -> _generatedTypes.getOrPut(candidate.type) { UnresolvedImportedType(name) }
      }
   }

   /** A type a new type inherits from: a primitive, a type this spec generated, or else an import */
   private fun typeNamed(name: QualifiedName): Type {
      val qualifiedName = name.fullyQualifiedName
      return if (PrimitiveType.isPrimitiveType(qualifiedName)) {
         PrimitiveType.fromDeclaration(qualifiedName)
      } else {
         _generatedTypes[name] ?: UnresolvedImportedType(qualifiedName)
      }
   }

   private fun generateType(
      taxiExtName: QualifiedName,
      supertype: Type?,
      declaredSupertypes: List<String> = emptyList(),
      path: String,
      // Read only when the type is first generated, so a problem is reported once
      annotations: () -> List<Annotation> = { emptyList() }
   ) = _generatedTypes.getOrPut(taxiExtName) {
      ObjectType(
         taxiExtName.toString(),
         ObjectTypeDefinition(
            inheritsFrom = listOfNotNull(supertype) + declaredSupertypes.map { UnresolvedImportedType(it) },
            annotations = annotations().toSet(),
            compilationUnit = locate(MemberRef.TypeRef(taxiExtName.fullyQualifiedName), path)
         )
      )
   }

   /**
    * Records that [member] was generated from the element at [path], and returns the
    * compilation unit for the generated object to carry. Unspecified when the pointer doesn't
    * resolve in the document (a location the swagger parser resolved that isn't in the text).
    * The first location wins: a member is generated once, and meeting it again (a model
    * reused as a parameter type, a type declared on several properties) doesn't move it.
    */
   fun locate(member: MemberRef, path: String): CompilationUnit {
      val compilationUnit = sourceDocument.compilationUnitAt(path) ?: return CompilationUnit.unspecified()
      _locations.putIfAbsent(member, compilationUnit)
      return compilationUnit
   }

   private fun makeArrayType(
      schema: Schema<*>, context: String,
      modifiers: List<Modifier>,
      path: String
   ): ArrayType {
      // An array that doesn't say what it holds is an array of Any
      val innerType = schema.items?.let { items ->
         generateUnnamedTypeRecursively(
            items,
            context,
            modifiers,
            path = OpenApiPointers.items(path),
            member = null
         )
      } ?: PrimitiveType.ANY
      return ArrayType.of(innerType)
   }

   /** A property of a model, with the path of its schema in the spec */
   private data class PropertyDeclaration(val name: String, val schema: Schema<Any>, val path: String)

   private fun generateModel(
      name: QualifiedName,
      schema: Schema<*>,
      modifiers: List<Modifier>,
      declaredSupertypes: List<String> = emptyList(),
      path: String
   ): Type {
      val type = _generatedTypes.getOrPut(name) {
         // This allows us to support recursion - the undefined type will prevent us getting into an endless loop
         _generatedTypes[name] = ObjectType.undefined(name.fullyQualifiedName)
         val compilationUnit = locate(MemberRef.TypeRef(name.fullyQualifiedName), path)
         if (schema.isComposed()) {
            val allOf = schema.allOf ?: emptyList()
            val inherits = (allOf.mapNotNull { it.`$ref`?.getTypeFromRef(modifiers) } + declaredSupertypes.map {
               UnresolvedImportedType(it)
            }).distinct()
            // If requiredFields is present, it contributes to the definition of nullable.
            // However, if requiredFields is omitted we only consider the nullable attribute of fields
            val requiredFields = if (allOf.any { it.required != null }) {
               allOf.flatMap { it.required ?: emptyList() }
            } else {
               null
            }
            val properties = allOf.flatMapIndexed { index, part ->
               part.properties?.map { (propName, propSchema) ->
                  PropertyDeclaration(propName, propSchema, OpenApiPointers.allOfProperty(path, index, propName))
               } ?: emptyList()
            }
            makeModel(
               name = name,
               inherits = inherits,
               properties = properties,
               requiredFields = requiredFields,
               description = schema.description,
               modifiers = modifiers,
               compilationUnit = compilationUnit,
               annotations = typeAnnotations(schema, name, path),
               satisfies = modelSatisfies(schema, name, path)
            )
         } else {
            val properties = schema.properties?.map { (propName, propSchema) ->
               PropertyDeclaration(propName, propSchema, OpenApiPointers.property(path, propName))
            } ?: emptyList()
            makeModel(
               name = name,
               inherits = PrimitiveType.INHERITS_FROM_ANY,
               properties = properties,
               requiredFields = schema.required,
               description = schema.description,
               modifiers = modifiers,
               compilationUnit = compilationUnit,
               annotations = typeAnnotations(schema, name, path),
               satisfies = modelSatisfies(schema, name, path)
            )
         }
      }
      if (type is ObjectType) {
         // We can land here if a model is defined initially as one thing (eg.,
         // a return type, or schema type), and then needs to be used somewhere with other
         // modifiers (eg., the schema type is a parameter, so needs the parameter modifier added)
         addModifiersRecursively(type, modifiers)
      }
      return type
   }

   /**
    * Adds the provided modifiers to the type, and propagates them to any models
    * referenced by its fields (recursively).
    *
    * This is needed because a model may already have been generated (eg., as a
    * closed model from a response or component schema) before it - or a model it
    * references - is encountered again in a parameter context. In that case the
    * model's field types have already been resolved and won't be re-walked, so we
    * must explicitly push the additional modifier (eg., PARAMETER_TYPE) down into
    * the nested models.
    */
   private fun addModifiersRecursively(type: ObjectType, modifiers: List<Modifier>) {
      val definition = type.definition ?: return
      // Guard against re-processing (and against cycles in recursive models):
      // if the type already has all the modifiers, its children do too.
      if (type.modifiers.containsAll(modifiers)) return
      type.definition = definition.copy(
         modifiers = (modifiers + definition.modifiers).distinct()
      )
      type.definition!!.fields.forEach { field ->
         val fieldType = ArrayType.memberTypeIfArray(field.type)
         if (fieldType is ObjectType) {
            addModifiersRecursively(fieldType, modifiers)
         }
      }
   }

   private fun makeModel(
      name: QualifiedName,
      inherits: List<Type>,
      properties: List<PropertyDeclaration>,
      // Nullable, as the requiredFields concept is optional in OpenApi,
      // so we allow null to indicate "defer to the property schema".
      // See order of precedence discussed on generateField
      requiredFields: List<String>?,
      description: String?,
      modifiers: List<Modifier>,
      compilationUnit: CompilationUnit,
      annotations: List<Annotation>,
      satisfies: List<ImportableToken>
   ): ObjectType {
      // A property declared in several allOf parts is one field: the last declaration's
      // schema, in the position of the first.
      val fields = properties.associateBy { it.name }.values.map { property ->
         generateField(
            property = property,
            explicitlyRequired = requiredFields?.contains(property.name),
            parent = name,
            modifiers = modifiers,
         )
      }
      val typeDef = ObjectTypeDefinition(
         inheritsFrom = inherits,
         fields = fields.toSet(),
         annotations = annotations.toSet(),
         compilationUnit = compilationUnit,
         typeDoc = description,
         modifiers = modifiers,
         satisfies = satisfies
      )
      return ObjectType(name.fullyQualifiedName, typeDef)
   }

   /**
    * explicitlyRequired indicates if the field was declared as "required" in the OpenApi spec.
    * It's nullable, as declaring required fields is optional.
    * For determining nullability, we consider the following order of precedence (highest to lowest):
    *  - is the field marked nullable (or, in OpenAPI 3.1, is "null" one of its types)?
    *  - were required fields declared, and - if so, was this field listed?
    *  - default to not nullable.
    *
    */
   private fun generateField(
      property: PropertyDeclaration,
      explicitlyRequired: Boolean?,
      parent: QualifiedName,
      // The modifiers of the enclosing model. These are propagated to nested
      // models so that, e.g., a nested model within a parameter type is also
      // generated as a parameter type. Fields are always CLOSED.
      modifiers: List<Modifier>
   ): Field {
      val schema = property.schema
      val legalName = property.name.replaceIllegalCharacters()
      val nullable = schema.allowsNull ?: explicitlyRequired?.not() ?: false
      val fieldRef = MemberRef.FieldRef(parent.fullyQualifiedName, legalName)
      val compilationUnit = locate(fieldRef, property.path)
      val declaredOn = "property '${property.name}' of ${parent.typeName} (${property.path})"
      warnIfExtensionsDroppedNextToRef(schema, declaredOn, property.path)
      // The generator adds no annotations of its own to fields today; merged so that, if it
      // does, the ones declared in the spec win.
      val annotations = SchemaMetadataAnnotations.merge(
         generated = emptyList(),
         declared = schema.taxiAnnotations(declaredOn, logger)
      )

      return Field(
         name = legalName,
         type = generateUnnamedTypeRecursively(
            schema,
            context = parent.typeName + legalName.capitalize(),
            (modifiers + Modifier.CLOSED).distinct(),
            path = property.path,
            member = fieldRef
         ),
         nullable = nullable,
         annotations = annotations,
         compilationUnit = compilationUnit,
         typeDoc = schema.description,
         memberBindings = fieldBindings(schema, declaredOn, compilationUnit)
      )
   }

   /**
    * In OpenAPI 3.0, keys next to a `$ref` are ignored, and the swagger parser drops them: a
    * property that's a `$ref` arrives here without its `x-taxi-annotations` or
    * `x-taxi-satisfies`. Those are reported rather than lost silently, pointing at the `allOf`
    * form that keeps them.
    */
   private fun warnIfExtensionsDroppedNextToRef(schema: Schema<*>, declaredOn: String, path: String) {
      val ref = schema.`$ref` ?: return
      val node = sourceDocument.nodeAt(path) ?: return
      refWrappableExtensions
         .filter { key -> schema.extensions?.containsKey(key) != true && node.has(key) }
         .forEach { key ->
            logger.warn(
               "The $key on $declaredOn has been ignored: OpenAPI 3.0 ignores anything next to a \$ref. " +
                  "To keep it, write the reference as allOf: [{ \$ref: '$ref' }], with $key next to the allOf"
            )
         }
   }

   /**
    * What a property declares it satisfies with `x-taxi-satisfies`, as bindings for its field.
    * `Concept::MemberType` binds the field to a member of a concept; any other name binds it to
    * a relationship. eg: `fibo.isIssuedBy` generates `issuer: IssuerReference satisfies fibo.isIssuedBy`.
    */
   private fun fieldBindings(schema: Schema<*>, declaredOn: String, compilationUnit: CompilationUnit): List<MemberBinding> =
      schema.taxiSatisfies(declaredOn, logger).map { declared ->
         if (declared.contains("::")) {
            val concept = declared.substringBefore("::").trim()
            val memberType = declared.substringAfter("::").trim()
            ConceptMemberBinding(
               Concept.undefined(qualify(concept).fullyQualifiedName),
               UnresolvedImportedType(qualify(memberType).fullyQualifiedName),
               compilationUnit
            )
         } else {
            RelationshipBinding(Relationship.undefined(qualify(declared).fullyQualifiedName), compilationUnit)
         }
      }

   /**
    * The concepts and relationships a component schema declares with `x-taxi-satisfies`, for
    * the model generated from it. Only component schemas are read, as for [typeAnnotations]:
    * an inline schema's `x-taxi-satisfies` binds the property it's declared on.
    *
    * The generator can't tell a concept from a relationship by its name, so each is held as an
    * [UnresolvedImportedToken], and written into the generated Taxi as it was declared.
    */
   private fun modelSatisfies(schema: Schema<*>, name: QualifiedName, path: String): List<ImportableToken> =
      if (OpenApiPointers.isComponentSchema(path)) {
         schema.taxiSatisfies("schema ${name.typeName} ($path)", logger)
            .map { declared -> UnresolvedImportedToken(qualify(declared).fullyQualifiedName) }
      } else emptyList()

   /**
    * The annotations a component schema declares with `x-taxi-annotations`, for the type or
    * model generated from it. Only component schemas are read: an inline schema's
    * annotations belong to the property it's declared on.
    */
   private fun typeAnnotations(schema: Schema<*>, name: QualifiedName, path: String): List<Annotation> =
      if (OpenApiPointers.isComponentSchema(path)) {
         schema.taxiAnnotations("schema ${name.typeName} ($path)", logger)
      } else emptyList()

   /**
    * The component an `allOf` holding a single `$ref` refers to, when it's written that way to
    * carry `x-taxi-annotations` or `x-taxi-satisfies` - OpenAPI 3.0 ignores keys next to a
    * `$ref`, so the reference is wrapped in an `allOf` to keep them. The member is then typed
    * as the referenced component, as it would be for the `$ref` alone. Null for any other
    * schema, which is generated as before.
    */
   private fun Schema<*>.refWrappedForExtensions(): String? {
      if (refWrappableExtensions.none { key -> extensions?.containsKey(key) == true }) return null
      if (!properties.isNullOrEmpty() || !oneOf.isNullOrEmpty() || !anyOf.isNullOrEmpty()) return null
      return allOf?.singleOrNull()?.`$ref`
   }

   private fun String.getTypeFromRef(modifiers: List<Modifier>): Type {
      val (name, schema) = RefEvaluator.navigate(this@OpenApiTypeMapper.api, this)
      return generateNamedTypeRecursively(schema, qualify(name), modifiers, path = OpenApiPointers.componentSchema(name))
   }

   private fun anonymousModelName(context: String): QualifiedName {
      val typeName =
         if (context.startsWith("AnonymousType")) context
         else "AnonymousType${context.capitalize()}"
      return qualify(typeName)
   }

   private fun qualify(name: String): QualifiedName =
      NamingUtils.qualifyTypeNameIfRaw(name, defaultNamespace)
}

/**
 * The extensions a property can carry when its `$ref` is wrapped in an `allOf`; see
 * [OpenApiTypeMapper.refWrappedForExtensions]
 */
private val refWrappableExtensions = listOf(TaxiAnnotationsExtension.extensionKey, TaxiSatisfiesExtension.extensionKey)

/** String formats that get a type of their own, named after the format; see [OpenApiTypeMapper.intermediateTypeFor] */
private val formatsWithOwnType = setOf("binary", "byte", "password", "uuid", "email")

/**
 * The type a schema declares, leaving out "null". An OpenAPI 3.0 schema has a single `type`;
 * a 3.1 schema may list several, in `types` - `[string, "null"]` for a string that can be null.
 */
val Schema<*>.declaredType: String?
   get() = type ?: types?.firstOrNull { it != "null" }

/**
 * Whether the schema says its value can be null: `nullable: true` in OpenAPI 3.0, "null" among
 * its types in 3.1. Null when the schema doesn't say.
 */
val Schema<*>.allowsNull: Boolean?
   get() = nullable ?: if (types?.contains("null") == true) true else null

/**
 * Whether the schema is an array. The parser reads a 3.0 array into an [ArraySchema], but a 3.1
 * array is a plain [JsonSchema], with a type of `array` or with `items`.
 */
fun Schema<*>.isArray() = this is ArraySchema || (this is JsonSchema && (declaredType == "array" || items != null))

/**
 * Whether the schema is made of others, with allOf, oneOf or anyOf. The parser reads these into
 * a [ComposedSchema] in 3.0, but a 3.1 one is a plain [JsonSchema] that lists them.
 */
fun Schema<*>.isComposed() = this is ComposedSchema || allOf != null || oneOf != null || anyOf != null

fun Schema<*>.isModel() = (isComposed() && oneOf == null && anyOf == null) || !properties.isNullOrEmpty()
fun Schema<*>.isType() = !isModel()
fun Schema<*>.isEnum() = (!this.enum.isNullOrEmpty())
