package lang.taxi.generators.avro

import lang.taxi.generators.DefaultTypeDeclaration
import lang.taxi.generators.FieldName
import lang.taxi.generators.JsonSourceDocument
import lang.taxi.generators.Logger
import lang.taxi.generators.MemberRef
import lang.taxi.generators.SchemaMetadataTaxiDefinition
import lang.taxi.generators.NamespacedType
import lang.taxi.generators.SchemaTypeDeclaration
import lang.taxi.generators.TypeDefinitionHelper
import lang.taxi.generators.avro.AvroTypeMapper.Companion.TAXI_TYPENAME
import lang.taxi.sources.SourceCode
import lang.taxi.sources.SourceCodeLanguages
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
 */
class AvroTypeMapper(
   private val avroSchema: Schema,
   private val logger: Logger,
   private val path: String?,
   private val sourceDocument: JsonSourceDocument?
) {

   companion object {
      const val TAXI_TYPENAME = "taxi.dataType"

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

   /** Where each named record is declared, by its Avro full name, so references to it can be followed */
   private val recordDeclarations = mutableMapOf<String, String>()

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
         Schema.Type.ENUM -> getEnumType(schema, nameHelper)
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

   private fun getEnumType(schema: Schema, nameHelper: TypeDefinitionHelper): Type {
      val name = nameHelper
         .appendNotNull(SchemaMetadataTaxiDefinition.ifPresent(schema.getProp(TAXI_TYPENAME)))
         .suggestName()

      return _generatedTypes.getOrPut(name) {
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
      val declaration = recordDeclaration(schema, pointer)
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
               annotations = listOf(AvroFieldAnnotation.annotation(index)),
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
               annotations = setOf(AvroMessageAnnotation.annotation())
            )
         )
      }

   }

   /**
    * Where the record [schema] is declared. [pointer] is where this use of it is written: the
    * declaration itself the first time it's met (Avro requires a named type to be declared
    * before it's referenced), and a reference by name after that. Falls back to [pointer]
    * when the declaration wasn't met (it was inside a record that was imported rather than
    * generated); that's a name, not an object, so the record's fields aren't located.
    */
   private fun recordDeclaration(schema: Schema, pointer: String): String {
      if (sourceDocument?.nodeAt(pointer)?.isObject == true) {
         recordDeclarations.putIfAbsent(schema.fullName, pointer)
      }
      return recordDeclarations[schema.fullName] ?: pointer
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
