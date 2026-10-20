package lang.taxi.generators.avro

import lang.taxi.generators.DefaultTypeDeclaration
import lang.taxi.generators.FieldName
import lang.taxi.generators.JsonSourceDocument
import lang.taxi.generators.Logger
import lang.taxi.generators.MemberRef
import lang.taxi.generators.SchemaMetadataAnnotations
import lang.taxi.generators.SchemaMetadataTaxiDefinition
import lang.taxi.generators.NamespacedType
import lang.taxi.generators.SchemaTypeDeclaration
import lang.taxi.generators.TypeDefinitionHelper
import lang.taxi.generators.avro.AvroTypeMapper.Companion.TAXI_TYPENAME
import lang.taxi.sources.SourceCode
import lang.taxi.sources.SourceCodeLanguages
import lang.taxi.types.Annotation
import lang.taxi.types.ArrayType
import lang.taxi.types.CompilationUnit
import lang.taxi.types.EnumDefinition
import lang.taxi.types.EnumType
import lang.taxi.types.EnumValue
import lang.taxi.types.Field
import lang.taxi.types.MapType
import lang.taxi.types.Modifier
import lang.taxi.types.ObjectType
import lang.taxi.types.ObjectTypeDefinition
import lang.taxi.types.PrimitiveType
import lang.taxi.types.QualifiedName
import lang.taxi.types.Type
import lang.taxi.types.UnresolvedImportedType
import lang.taxi.utils.log
import org.apache.avro.Schema
import java.nio.file.Paths

/**
 * Generates taxi types from [avroSchema].
 *
 * When the schema's text is known ([sourceDocument]), every generated field is located in it
 * ([locations]), so a [lang.taxi.generators.SourceAnnotator] can write metadata back to it.
 * It's null when generating from an already-parsed [Schema], whose text - and so where
 * anything is in it - isn't known; nothing is located then.
 *
 * Annotations declared with `taxi.annotations` are added to the field (on a field) or to the
 * model or enum (on a record or enum schema); problems reading them are reported to [logger].
 * The generator's own `@AvroField` and `@AvroMessage` say how a message is read, so a
 * declared annotation can't replace them: it's left out, with a warning.
 */
class AvroTypeMapper(
   private val avroSchema: Schema,
   private val logger: Logger,
   private val path: String?,
   private val sourceDocument: JsonSourceDocument?
) {

   companion object {
      const val TAXI_TYPENAME = "taxi.dataType"

      /**
       * Annotations for the member generated from a field, record or enum, as a list of
       * strings in Taxi annotation syntax: `"taxi.annotations": ["@Id", "@Cache(ttl = 30)"]`.
       * A single string is accepted too. Read with [SchemaMetadataAnnotations].
       */
      const val TAXI_ANNOTATIONS = "taxi.annotations"

      val primitives = mapOf(
         Schema.Type.STRING to PrimitiveType.STRING,
         Schema.Type.INT to PrimitiveType.INTEGER,
         Schema.Type.BOOLEAN to PrimitiveType.BOOLEAN,
         Schema.Type.DOUBLE to PrimitiveType.DOUBLE,
         Schema.Type.FLOAT to PrimitiveType.DECIMAL,
         Schema.Type.FIXED to PrimitiveType.DECIMAL,
         Schema.Type.LONG to PrimitiveType.LONG
      )

   }

   private val _generatedTypes = mutableMapOf<QualifiedName, Type>()
   private val generatedTypes: Set<Type> get() = _generatedTypes.values.toSet()

   private val _locations = mutableMapOf<MemberRef, CompilationUnit>()

   /** Where each generated field is declared in the source: the field object, as written */
   val locations: Map<MemberRef, CompilationUnit> get() = _locations.toMap()

   /** Where each named record or enum is declared, by its Avro full name, so references to it can be followed */
   private val namedDeclarations = mutableMapOf<String, String>()

   /**
    * The annotations declared on each record, enum and field, by where they're declared. A
    * record used by several fields is generated as several models, so this keeps a problem
    * with its annotations from being reported once per model.
    */
   private val declaredAnnotations = mutableMapOf<String, List<Annotation>>()

   fun generateTypes(): Set<Type> {
      if (avroSchema.type == Schema.Type.ARRAY) {
         val elementType = avroSchema.elementType
         getOrCreateType(
            avroSchema.elementType,
            TypeDefinitionHelper.forHint(NamespacedType(elementType.namespace, elementType.name)),
            AvroPointers.items(AvroPointers.ROOT)
         )
      } else {
         getOrCreateType(
            avroSchema,
            TypeDefinitionHelper.forHint(NamespacedType(avroSchema.namespace, avroSchema.name)),
            AvroPointers.ROOT
         )
      }

      return generatedTypes
   }


   /**
    * [pointer] is where [schema] is written in the source ([AvroPointers]): its declaration,
    * or a reference to it by name.
    */
   private fun getOrCreateType(schema: Schema, nameHelper: TypeDefinitionHelper, pointer: String): Type {
      return when (schema.type) {
         Schema.Type.ARRAY -> getArrayType(schema, nameHelper, pointer)
         Schema.Type.RECORD -> getRecordType(schema, nameHelper, pointer)
         Schema.Type.ENUM -> getEnumType(schema, nameHelper, pointer)
         Schema.Type.MAP -> getMapType(schema, nameHelper, pointer)
         else -> getOrCreateScalarType(schema, nameHelper)
      }
   }

   private fun getMapType(schema: Schema, nameHelper: TypeDefinitionHelper, pointer: String): Type {
      val valueType = getOrCreateType(
         schema.valueType, nameHelper
            .append(FieldName("MapEntryValue"))
            .appendNotNull(SchemaMetadataTaxiDefinition.ifPresent(schema.getProp(TAXI_TYPENAME))),
         AvroPointers.values(pointer)
      )
      return MapType(PrimitiveType.STRING, valueType, CompilationUnit.unspecified())
   }

   private fun getEnumType(schema: Schema, nameHelper: TypeDefinitionHelper, pointer: String): Type {
      val declaration = namedDeclaration(schema, pointer)
      val name = nameHelper
         .appendNotNull(SchemaMetadataTaxiDefinition.ifPresent(schema.getProp(TAXI_TYPENAME)))
         .suggestName()

      return _generatedTypes.getOrPut(name) {
         locateDeclaration(MemberRef.TypeRef(name.parameterizedName), declaration)
         val defaultValue = schema.enumDefault
         val symbols = schema.enumSymbols.mapIndexed { index, symbol ->
            val valueName = EnumValue.enumValueQualifiedName(name, symbol)
            EnumValue(name = symbol, value = index, valueName, isDefault = symbol == defaultValue)
         }
         EnumType(
            name.parameterizedName,
            EnumDefinition(
               symbols,
               typeDoc = schema.doc,
               // The generator writes no annotations of its own on enums
               annotations = typeAnnotations(schema, generated = emptyList()),
               compilationUnit = CompilationUnit.unspecified(),
               // This might need to be string?
               valueType = PrimitiveType.INTEGER
            )
         )
      }
   }

   private fun getOrCreateScalarType(schema: Schema, nameHelper: TypeDefinitionHelper): Type {
      val typeName = nameHelper.appendNotNull(SchemaMetadataTaxiDefinition.ifPresent(schema.getProp(TAXI_TYPENAME)))
         .suggestName()
      val declareNewType = nameHelper.declaresNewType(SchemaTypeDeclaration.DeclarationLocation.Field)
      if (!declareNewType) {
         return UnresolvedImportedType(typeName.parameterizedName)
      }


      return this._generatedTypes.getOrPut(typeName) {
         val baseType = getPrimitiveType(schema.type)
         ObjectType(
            typeName.parameterizedName,
            ObjectTypeDefinition(
               inheritsFrom = listOf(baseType),
               compilationUnit = CompilationUnit.unspecified()
            )
         )
      }


   }

   private fun getPrimitiveType(type: Schema.Type): PrimitiveType {
      return primitives.getOrElse(type) {
         error("type $type does not have a defined Primitive in Taxi")
      }
   }

   private fun getRecordType(schema: Schema, nameHelper: TypeDefinitionHelper, pointer: String): Type {
      val declaration = namedDeclaration(schema, pointer)
      val thisNameHelper =
         nameHelper.appendNotNull(SchemaMetadataTaxiDefinition.ifPresent(schema.getProp(TAXI_TYPENAME)))
      val typeName = thisNameHelper.suggestName()
      return _generatedTypes.getOrPut(typeName) {
         if (!thisNameHelper.declaresNewType(SchemaTypeDeclaration.DeclarationLocation.Model)) {
            return UnresolvedImportedType(typeName.parameterizedName)
         }


         // This allows us to support recursion - the undefined type will prevent us getting into an endless loop
         val undefined = ObjectType.undefined(typeName.fullyQualifiedName)
         _generatedTypes[typeName] = undefined
         // Only the source map is told where the record is: the model's own compilation unit
         // holds the record's schema, which is what reads and writes its messages.
         locateDeclaration(MemberRef.TypeRef(typeName.parameterizedName), declaration)

         val fields = schema.fields.mapIndexed { index, avroField: Schema.Field ->

            val taxiTypeDefinition = avroField.getTaxiMetadata(SchemaTypeDeclaration.DeclarationLocation.Field)
            val fieldNameHelper = thisNameHelper
               // Here's the logic (for legacy / backwards compatability, plus also usability):
               // If the user has not defined taxi metadata, then a type gets created, using default naming.
               // If the user HAS defined taxi metadata, (name only, not creation behaviour), then we use the default creation behaviour
               // If the user has defined taxi metadata (name + defineNewType), then use the logic they have declared.
               // So, as a fallback, set to declareNewType = true, which gets overridden if they have added other metadata
               .append(DefaultTypeDeclaration(declareNewType = true))
               .append(FieldName(avroField.name()))
               .appendNotNull(SchemaMetadataTaxiDefinition.ifPresent(taxiTypeDefinition))

            val fieldPointer = AvroPointers.field(declaration, index)
            val (fieldSchema, nullable, unionBranch) = unwrapUnionType(avroField.schema())
            val fieldTypePointer = AvroPointers.fieldType(fieldPointer).let { typePointer ->
               unionBranch?.let { AvroPointers.unionBranch(typePointer, it) } ?: typePointer
            }

            val typeRef = getOrCreateType(fieldSchema, fieldNameHelper, fieldTypePointer)
            Field(
               name = avroField.name(),
               typeDoc = avroField.doc(),
               type = typeRef,
               nullable = nullable,
               annotations = fieldAnnotations(schema, avroField, index, fieldSchema),
               compilationUnit = locate(MemberRef.FieldRef(typeName.parameterizedName, avroField.name()), fieldPointer)
                  ?: CompilationUnit.unspecified()
            )
         }
         ObjectType(
            typeName.parameterizedName,
            ObjectTypeDefinition(
               fields = fields.toSet(),
               modifiers = listOf(Modifier.CLOSED),
               typeDoc = schema.doc,
               compilationUnit = avroCompilationUnit(schema, typeName, path),
               annotations = typeAnnotations(schema, generated = listOf(AvroMessageAnnotation.annotation())).toSet()
            )
         )
      }

   }

   /**
    * Where the record or enum [schema] is declared. [pointer] is where this use of it is
    * written: the declaration itself the first time it's met (Avro requires a named type to
    * be declared before it's referenced), and a reference by name after that. Falls back to
    * [pointer] when the declaration wasn't met (it was inside a record that was imported
    * rather than generated); that's a name, not an object, so neither the type nor a
    * record's fields are located.
    */
   private fun namedDeclaration(schema: Schema, pointer: String): String {
      if (sourceDocument?.nodeAt(pointer)?.isObject == true) {
         namedDeclarations.putIfAbsent(schema.fullName, pointer)
      }
      return namedDeclarations[schema.fullName] ?: pointer
   }

   /**
    * Records that the type [member] was generated from the record or enum declared at
    * [declaration]. Every model generated from one record is located at that record, as
    * that's where its annotations are written. Nothing is recorded when the declaration is
    * only a reference by name ([namedDeclaration]).
    */
   private fun locateDeclaration(member: MemberRef.TypeRef, declaration: String) {
      if (sourceDocument?.nodeAt(declaration)?.isObject == true) {
         locate(member, declaration)
      }
   }

   /**
    * [generated], followed by the annotations the record or enum [schema] declares with
    * `taxi.annotations` - less any that would replace a generated one, which are reported.
    */
   private fun typeAnnotations(schema: Schema, generated: List<Annotation>): List<Annotation> {
      val kind = if (schema.type == Schema.Type.ENUM) "enum" else "record"
      val declaredOn = "$kind ${schema.fullName}"
      val declared = declaredAnnotations.getOrPut(declaredOn) {
         SchemaMetadataAnnotations.withoutReplacementsOf(
            kept = generated,
            declared = SchemaMetadataAnnotations.read(schema.getObjectProp(TAXI_ANNOTATIONS), declaredOn, logger),
            declaredOn = declaredOn,
            logger = logger
         )
      }
      return SchemaMetadataAnnotations.merge(generated, declared)
   }

   /**
    * The generator's `@AvroField`, followed by the annotations [field] (the [index]th of
    * [record]) declares with `taxi.annotations` - less any that would replace `@AvroField`,
    * which are reported. [fieldSchema] is the field's type, with a nullable union unwrapped.
    */
   private fun fieldAnnotations(record: Schema, field: Schema.Field, index: Int, fieldSchema: Schema): List<Annotation> {
      val generated = listOf(AvroFieldAnnotation.annotation(index))
      val declaredOn = "field '${field.name()}' of record ${record.fullName}"
      val declared = declaredAnnotations.getOrPut(declaredOn) {
         warnIfAnnotationsOnFieldType(fieldSchema, declaredOn)
         SchemaMetadataAnnotations.withoutReplacementsOf(
            kept = generated,
            declared = SchemaMetadataAnnotations.read(field.getObjectProp(TAXI_ANNOTATIONS), declaredOn, logger),
            declaredOn = declaredOn,
            logger = logger
         )
      }
      return SchemaMetadataAnnotations.merge(generated, declared)
   }

   /**
    * A field's annotations are declared on the field, not on a type schema written inline as
    * its type (`"type": { "type": "string", ... }`), which describes only its type. Ones
    * there would otherwise be ignored silently. A record or enum declared inline is
    * different: its annotations are its own, and annotate the model or enum.
    */
   private fun warnIfAnnotationsOnFieldType(fieldSchema: Schema, declaredOn: String) {
      val isNamedType = fieldSchema.type == Schema.Type.RECORD || fieldSchema.type == Schema.Type.ENUM
      if (!isNamedType && fieldSchema.getObjectProp(TAXI_ANNOTATIONS) != null) {
         logger.warn(
            "The $TAXI_ANNOTATIONS on the type of $declaredOn has been ignored: " +
               "a field's annotations are declared on the field, next to its name and type"
         )
      }
   }

   /**
    * Records that [member] was generated from the element at [pointer], and returns the
    * compilation unit for the generated object to carry. Null when the text isn't known, or
    * nothing is at the pointer. The first location wins: a record referenced by several
    * fields is generated as several models, and each of their fields is the one field object.
    */
   private fun locate(member: MemberRef, pointer: String): CompilationUnit? {
      val compilationUnit = sourceDocument?.compilationUnitAt(pointer) ?: return null
      _locations.putIfAbsent(member, compilationUnit)
      return compilationUnit
   }

   /**
    * A field's schema, with a nullable union (`["null", T]`) unwrapped to `T`, and the index
    * of `T` within the union when it was unwrapped.
    */
   private data class UnwrappedSchema(val schema: Schema, val nullable: Boolean, val unionBranch: Int?)

   private fun unwrapUnionType(schema: Schema): UnwrappedSchema {
      if (schema.type != Schema.Type.UNION) {
         return UnwrappedSchema(schema, false, null)
      }
      val types = schema.types
      if (types.size == 1) {
         return UnwrappedSchema(types[0], false, 0)
      }

      return if (types.size == 2 && types.any { it.type == Schema.Type.NULL }) {
         val index = types.indexOfFirst { it.type != Schema.Type.NULL }
         UnwrappedSchema(types[index], true, index)
      } else {
         UnwrappedSchema(schema, false, null)
      }
   }

   private fun getArrayType(schema: Schema, nameHelper: TypeDefinitionHelper, pointer: String): Type {
      val memberType = getOrCreateType(schema.elementType, nameHelper, AvroPointers.items(pointer))
      return ArrayType(memberType, CompilationUnit.unspecified())
   }
}

private fun avroCompilationUnit(schema: Schema, typeName: QualifiedName, fileName: String?): CompilationUnit {
   val sourceName = fileName ?: "Generated for ${typeName.parameterizedName}"
   val path = fileName?.let {
      try {
         Paths.get(it)
      } catch (e: Exception) {
         // Do nothing
         null
      }
   }
   return CompilationUnit(
      SourceCode(
         sourceName,
         schema.toString(true),
         path = path,
         language = SourceCodeLanguages.AVRO
      )
   )
}

fun Schema.Field.getTaxiMetadata(declarationLocation: SchemaTypeDeclaration.DeclarationLocation): SchemaTypeDeclaration? {
   this.getObjectProp(TAXI_TYPENAME)?.let { value ->
      when (value) {
         is Map<*, *> -> return SchemaTypeDeclaration.fromMap(value, declarationLocation)
         is String -> return SchemaTypeDeclaration.forName(value, declarationLocation)
         else -> {
            log().warn("Expected to find a Map<> when calling getObjectProp(), but got ${value::class.simpleName} - $value")
            return null
         }
      }
   }
   return this.getProp(TAXI_TYPENAME)?.let { typeName -> SchemaTypeDeclaration.forName(typeName, declarationLocation) }
}
