package lang.taxi.generators.openApi.v3


import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.oas.models.media.*
import lang.taxi.generators.NamingUtils
import lang.taxi.generators.NamingUtils.escapeIfContainsIllegalCharacters
import lang.taxi.generators.NamingUtils.replaceIllegalCharacters
import lang.taxi.types.*

class OpenApiTypeMapper(private val api: OpenAPI, val defaultNamespace: String) {

   private val _generatedTypes = mutableMapOf<QualifiedName, Type>()

   val generatedTypes: Set<Type> get() = _generatedTypes.values.toSet()

   fun generateTypes() {
      api.components?.schemas
         ?.filter { it !is ArraySchema }
         ?.forEach { (name, schema) ->
            generateNamedTypeRecursively(schema, qualify(name), listOf(Modifier.CLOSED))
         }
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
      declaredSupertypes: List<String> = emptyList()
   ): Type {
      val taxiExtension = schema.taxiExtension
      return if (taxiExtension == null) {
         generate(name, schema, modifiers, declaredSupertypes)
      } else {
         val taxiExtName = qualify(taxiExtension.name)
         if (taxiExtension.shouldGenerateFor(schema)) {
            generate(taxiExtName, schema, modifiers, declaredSupertypes)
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
      declaredSupertypes: List<String>
   ): Type =
      when {
         schema.isModel() -> generateModel(name, schema, modifiers, declaredSupertypes)
         schema.isEnum() -> enumTypeFor(schema, name)!!
         schema is ArraySchema -> toType(schema, name.typeName, modifiers)!!
         else -> {
            val supertype = toType(schema, name.typeName, modifiers)
            generateType(name, supertype, declaredSupertypes)
         }
      }

   fun generateUnnamedTypeRecursively(
      schema: Schema<*>,
      context: String,
      modifiers: List<Modifier>
   ): Type =
      getTypeFromExtensions(schema, modifiers)
         ?: toType(schema, context, modifiers)
         ?: schema.`$ref`?.getTypeFromRef(modifiers)
         ?: generateModelIfAppropriate(schema, context, modifiers) ?: PrimitiveType.ANY

   private fun getTypeFromExtensions(schema: Schema<*>, modifiers: List<Modifier>): Type? {
      val explicitTaxiType = schema.taxiExtension
      return if (explicitTaxiType != null) {
         generateNamedTypeRecursively(
            schema,
            qualify(explicitTaxiType.name),
            modifiers = modifiers,
            declaredSupertypes = explicitTaxiType.inherits
         )
      } else {
         null
      }
   }

   private fun generateModelIfAppropriate(schema: Schema<*>, context: String, modifiers: List<Modifier>): Type? =
      if (schema.isModel()) {
         val name = anonymousModelName(context)
         generateModel(name, schema, modifiers)
      } else null

   private fun toType(schema: Schema<*>, context: String, modifiers: List<Modifier>): Type? =
      enumTypeFor(schema, qualify(context))
         ?: primitiveTypeFor(schema)
         ?: intermediateTypeFor(schema)
         ?: if (schema is ArraySchema) {
            makeArrayType(schema, context + "Element", modifiers)
         } else null

   private fun primitiveTypeFor(schema: Schema<*>) = when (schema) {
      is BooleanSchema -> PrimitiveType.BOOLEAN
      is DateSchema -> PrimitiveType.LOCAL_DATE
      is DateTimeSchema -> PrimitiveType.INSTANT
      is IntegerSchema -> PrimitiveType.INTEGER
      is NumberSchema -> PrimitiveType.DECIMAL
      is StringSchema -> PrimitiveType.STRING
      is JsonSchema -> {
         extractPrimitivesFromJsonSchema(schema)
      }

      else -> null
   }

   private fun enumTypeFor(schema: Schema<*>, enumName: QualifiedName): Type? {
      if (schema.enum.isNullOrEmpty()) {
         return null
      }
      return _generatedTypes.getOrPut(enumName) {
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
               compilationUnit = CompilationUnit.unspecified(),
               valueType = PrimitiveType.STRING
            )
         )
      }
   }

   private fun extractPrimitivesFromJsonSchema(schema: JsonSchema): PrimitiveType? {
      return when {
         schema.type != null -> primitiveTypeNameToTaxiPrimitive(schema.type)
         !schema.types.isNullOrEmpty() -> primitiveTypeNameToTaxiPrimitive(schema.types.first())
         else -> null
      }
   }

   private fun primitiveTypeNameToTaxiPrimitive(typeName: String): PrimitiveType? {
      return when (typeName) {
         "boolean" -> PrimitiveType.BOOLEAN
         "integer" -> PrimitiveType.INTEGER
         "number" -> PrimitiveType.DECIMAL
         "string" -> PrimitiveType.STRING
         else -> null
      }

   }

   private fun intermediateTypeFor(schema: Schema<*>): Type? = when (schema) {
      is BinarySchema,
      is FileSchema,
      is ByteArraySchema,
      is PasswordSchema,
      is UUIDSchema,
      is EmailSchema -> {
         val formatTypeQualifiedName = qualify(schema.format)
         generateType(formatTypeQualifiedName, PrimitiveType.STRING)
      }

      else -> null
   }

   private fun generateType(
      taxiExtName: QualifiedName,
      supertype: Type?,
      declaredSupertypes: List<String> = emptyList()
   ) = _generatedTypes.getOrPut(taxiExtName) {
      ObjectType(
         taxiExtName.toString(),
         ObjectTypeDefinition(
            inheritsFrom = listOfNotNull(supertype) + declaredSupertypes.map { UnresolvedImportedType(it) },
            compilationUnit = CompilationUnit.unspecified()
         )
      )
   }

   private fun makeArrayType(
      schema: ArraySchema, context: String,
      modifiers: List<Modifier>
   ): ArrayType {
      val innerType = generateUnnamedTypeRecursively(schema.items, context, modifiers)
      return ArrayType.of(innerType)
   }

   private fun generateModel(
      name: QualifiedName,
      schema: Schema<*>,
      modifiers: List<Modifier>,
      declaredSupertypes: List<String> = emptyList()
   ): Type {
      val type =  _generatedTypes.getOrPut(name) {
         // This allows us to support recursion - the undefined type will prevent us getting into an endless loop
         _generatedTypes[name] = ObjectType.undefined(name.fullyQualifiedName)
         if (schema is ComposedSchema) {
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
            val properties =
               allOf.flatMap { it.properties?.toList() ?: emptyList() }
                  .toMap()
            makeModel(
               name = name,
               inherits = inherits,
               properties = properties,
               requiredFields = requiredFields,
               description = schema.description,
               modifiers = modifiers
            )
         } else {
            makeModel(
               name = name,
               inherits = PrimitiveType.INHERITS_FROM_ANY,
               properties = schema.properties ?: emptyMap(),
               requiredFields = schema.required,
               description = schema.description,
               modifiers = modifiers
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
      properties: Map<String, Schema<Any>>,
      // Nullable, as the requiredFields concept is optional in OpenApi,
      // so we allow null to indicate "defer to the property schema".
      // See order of precedence discussed on generateField
      requiredFields: List<String>?,
      description: String?,
      modifiers: List<Modifier>
   ): ObjectType {
      val fields = properties.map { (propName, schema) ->
         generateField(
            name = propName,
            schema = schema,
            explicitlyRequired = requiredFields?.contains(propName),
            parent = name,
            modifiers = modifiers,
         )
      }
      val typeDef = ObjectTypeDefinition(
         inheritsFrom = inherits,
         fields = fields.toSet(),
         compilationUnit = CompilationUnit.unspecified(),
         typeDoc = description,
         modifiers = modifiers
      )
      return ObjectType(name.fullyQualifiedName, typeDef)
   }

   /**
    * explicitlyRequired indicates if the field was declared as "required" in the OpenApi spec.
    * It's nullable, as declaring required fields is optional.
    * For determining nullability, we consider the following order of precedence (highest to lowest):
    *  - is the field marked nullable?
    *  - were required fields declared, and - if so, was this field listed?
    *  - default to not nullable.
    *
    */
   private fun generateField(
      name: String,
      schema: Schema<*>,
      explicitlyRequired: Boolean?,
      parent: QualifiedName,
      // The modifiers of the enclosing model. These are propagated to nested
      // models so that, e.g., a nested model within a parameter type is also
      // generated as a parameter type. Fields are always CLOSED.
      modifiers: List<Modifier>
   ): Field {
      val legalName = name.replaceIllegalCharacters()
      val nullable = schema.nullable ?: explicitlyRequired?.not() ?: false

      return Field(
         name = legalName,
         type = generateUnnamedTypeRecursively(
            schema,
            context = parent.typeName + legalName.capitalize(),
            (modifiers + Modifier.CLOSED).distinct()
         ),
         nullable = nullable,
         compilationUnit = CompilationUnit.unspecified(),
         typeDoc = schema.description,
      )
   }

   private fun String.getTypeFromRef(modifiers: List<Modifier>): Type {
      val (name, schema) = RefEvaluator.navigate(this@OpenApiTypeMapper.api, this)
      return generateNamedTypeRecursively(schema, qualify(name), modifiers)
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

fun Schema<*>.isModel() = (this is ComposedSchema && oneOf == null && anyOf == null) || !properties.isNullOrEmpty()
fun Schema<*>.isType() = !isModel()
fun Schema<*>.isEnum() = (!this.enum.isNullOrEmpty())
