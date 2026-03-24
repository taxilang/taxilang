package lang.taxi.generators.java

import com.palantir.javapoet.AnnotationSpec
import com.palantir.javapoet.ClassName
import com.palantir.javapoet.JavaFile
import com.palantir.javapoet.MethodSpec
import com.palantir.javapoet.ParameterSpec
import com.palantir.javapoet.ParameterizedTypeName
import com.palantir.javapoet.TypeName
import com.palantir.javapoet.TypeSpec
import lang.taxi.TaxiDocument
import lang.taxi.annotations.DataType
import lang.taxi.generators.ModelGenerator
import lang.taxi.generators.Processor
import lang.taxi.generators.TaxiProjectEnvironment
import lang.taxi.generators.WritableSource
import lang.taxi.jvm.common.PrimitiveTypes
import lang.taxi.types.AnnotationType
import lang.taxi.types.ArrayType
import lang.taxi.types.EnumType
import lang.taxi.types.IntersectionType
import lang.taxi.types.ObjectType
import lang.taxi.types.PrimitiveType
import lang.taxi.types.QualifiedName
import lang.taxi.types.Type
import lang.taxi.types.TypeAlias
import java.nio.file.Path
import java.nio.file.Paths
import javax.lang.model.element.Modifier

/**
 * Generates Java 17 record classes, interfaces, and enums from a Taxi schema.
 *
 * Type mapping:
 * - ObjectType with fields → Java record; scalar field types are represented as their underlying
 *   Java type (e.g. String, BigDecimal) with a @DataType annotation on the parameter.
 * - ObjectType without fields, inherits from primitive (scalar) → no file generated;
 *   represented inline via @DataType annotations on record parameters.
 * - ObjectType without fields, does NOT inherit from primitive → Java interface.
 * - EnumType (base) → Java enum.
 * - EnumType (inherited) → no file generated (Java doesn't support enum inheritance).
 * - TypeAlias → no file generated; represented inline via @DataType annotations on record parameters.
 * - AnnotationType → Java annotation.
 *
 * All generated types and annotated parameters carry @DataType.
 */
class JavaGenerator(
   private val typesOrNamespaces: List<String> = emptyList(),
   /**
    * Overrides the generated Java class name for specific Taxi types.
    * Key: the type's fully-qualified Taxi name; Value: the desired target [QualifiedName].
    *
    * Useful for anonymous query-result types (which have no stable Taxi name) and for
    * types whose natural name would clash with a Java reserved word.
    */
   private val nameOverrides: Map<String, QualifiedName> = emptyMap(),
   /**
    * When true, anonymous types are included in generation (subject to [typesOrNamespaces] filtering
    * and [nameOverrides] for renaming). Defaults to false to preserve the standard behaviour of
    * skipping anonymous types.
    */
   private val includeAnonymousTypes: Boolean = false
) : ModelGenerator {

   private val ignoredNamespaces = listOf(
      "com.orbitalhq",
      "taxi.stdlib",
      "taxi.http",
      "vyne",
      "lang.taxi"
   )

   companion object {
      /**
       * Checks if a type name matches any of the provided namespaces or type names.
       * If the list is empty, returns true (generate all).
       */
      fun matchesTypeFilter(typeName: String, typesOrNamespaces: List<String>): Boolean {
         return if (typesOrNamespaces.isEmpty()) {
            true
         } else {
            typesOrNamespaces.any { filter -> typeName.startsWith(filter) }
         }
      }
   }

   override fun generate(
      taxi: TaxiDocument,
      processors: List<Processor>,
      environment: TaxiProjectEnvironment
   ): List<WritableSource> {
      return taxi.types
         .filter { type ->
            val namespace = type.toQualifiedName().namespace
            ignoredNamespaces.none { ignoredNamespace -> namespace.startsWith(ignoredNamespace) }
         }
         .filter { type -> !type.anonymous || includeAnonymousTypes }
         .filter { type -> matchesTypeFilter(type.qualifiedName, typesOrNamespaces) }
         .flatMap { generateType(it) }
   }

   private fun generateType(type: Type): List<WritableSource> {
      return when (type) {
         is ObjectType -> generateType(type)
         is EnumType -> listOfNotNull(generateEnum(type))
         is TypeAlias -> emptyList()  // TypeAlias has no Java equivalent; represented via @DataType on fields
         is AnnotationType -> listOf(generateAnnotationType(type))
         is IntersectionType -> emptyList()
         else -> emptyList()
      }
   }

   private fun generateType(type: ObjectType): List<WritableSource> {
      return when {
         type.allFields.isNotEmpty() -> generateRecord(type)
         type.inheritsFromPrimitive -> emptyList()  // Scalar type — represented as @DataType on fields
         else -> listOf(generateInterface(type))
      }
   }

   /**
    * Generates a Java record for [type], plus records for any anonymous field types encountered.
    *
    * When a field's type is itself anonymous (e.g. an inline projection in a query), a nested
    * record is generated automatically and named `{parentTypeName}$${fieldName.capitalize()}`.
    * This recurses so arbitrarily deep projections are fully materialised.
    */
   private fun generateRecord(type: ObjectType, overrideName: QualifiedName? = null): List<WritableSource> {
      val qualifiedName = overrideName ?: nameOverrides[type.qualifiedName] ?: type.toQualifiedName()
      val constructorBuilder = MethodSpec.constructorBuilder()
      val nestedSources = mutableListOf<WritableSource>()

      type.allFields.forEach { field ->
         val (param, nested) = buildRecordParameter(field, qualifiedName)
         constructorBuilder.addParameter(param)
         nestedSources += nested
      }

      val builder = TypeSpec.recordBuilder(qualifiedName.typeName)
         .addModifiers(Modifier.PUBLIC)
         .apply { if (!type.anonymous) addAnnotation(dataTypeAnnotation(type.qualifiedName)) }
         .recordConstructor(constructorBuilder.build())

      // Records can implement interfaces (for empty non-primitive parents)
      type.inheritsFrom
         .filterNot { it == PrimitiveType.ANY }
         .forEach { superType ->
            if (generatesAsInterface(superType)) {
               builder.addSuperinterface(ClassName.bestGuess(superType.qualifiedName))
            }
            // Java records cannot extend other records/classes
         }

      return listOf(javaFileSource(qualifiedName, builder.build())) + nestedSources
   }

   /**
    * Builds a record constructor parameter for [field].
    *
    * When the field type is a scalar (inherits from a primitive) or a TypeAlias, the parameter
    * uses the underlying Java type and carries a @DataType annotation so that semantic type
    * information is preserved at runtime.
    *
    * When the field type (or array element type) is anonymous, a new record source is generated
    * and returned alongside the parameter so the caller can collect all produced files.
    *
    * [parentName] is the Java [QualifiedName] of the enclosing record; it is used to derive the
    * name of any nested anonymous type: `{parentTypeName}$${fieldName.capitalize()}`.
    */
   private fun buildRecordParameter(
      field: lang.taxi.types.Field,
      parentName: QualifiedName
   ): Pair<ParameterSpec, List<WritableSource>> {
      val fieldType = field.type
      val (javaType, nestedSources) = resolveFieldType(fieldType, field.name, parentName)

      val paramBuilder = ParameterSpec.builder(javaType, field.name)

      // Annotate with @DataType when the element type itself won't generate a distinct Java type,
      // but not for anonymous types (which have no stable semantic identity to reference).
      val elementType = fieldType.elementType()
      if (!elementType.anonymous && requiresInlineDataTypeAnnotation(elementType)) {
         paramBuilder.addAnnotation(dataTypeAnnotation(elementType.qualifiedName))
      }

      return paramBuilder.build() to nestedSources
   }

   /**
    * Resolves the Java [TypeName] and any generated sources for [fieldType].
    *
    * - [ArrayType] wrapping an anonymous type → `List<NestedRecord>` + generates the nested record.
    * - [ArrayType] wrapping a named type → delegates to [effectiveJavaTypeName].
    * - Anonymous [ObjectType] → generates a nested record named `{parentTypeName}$${fieldName.capitalize()}`.
    * - All other types → delegates to [effectiveJavaTypeName], no extra sources.
    */
   private fun resolveFieldType(
      fieldType: Type,
      fieldName: String,
      parentName: QualifiedName
   ): Pair<TypeName, List<WritableSource>> {
      return when {
         fieldType is ArrayType -> {
            val innerType = fieldType.type
            val (innerJavaType, nestedSources) = resolveFieldType(innerType, fieldName, parentName)
            ParameterizedTypeName.get(ClassName.get(List::class.java), innerJavaType.box()) to nestedSources
         }
         fieldType is ObjectType && fieldType.anonymous -> {
            val nestedName = QualifiedName(
               parentName.namespace,
               "${parentName.typeName}\$${fieldName.replaceFirstChar { it.uppercase() }}"
            )
            val nestedSources = generateRecord(fieldType, nestedName)
            ClassName.get(nestedName.namespace, nestedName.typeName) to nestedSources
         }
         else -> effectiveJavaTypeName(fieldType) to emptyList()
      }
   }

   /**
    * Returns true when a field type should carry an inline @DataType annotation on its
    * record parameter (because the type itself does not produce a distinct Java type).
    */
   private fun requiresInlineDataTypeAnnotation(type: Type): Boolean {
      return when (type) {
         is ObjectType -> type.allFields.isEmpty() && type.inheritsFromPrimitive
         is TypeAlias -> true
         else -> false
      }
   }

   /**
    * Returns the effective Java TypeName for a Taxi type:
    * - PrimitiveType → corresponding Java primitive/boxed type
    * - ArrayType → List<element type>
    * - Scalar ObjectType (no fields, inherits from primitive) → Java type of its base primitive
    * - TypeAlias → effective type of the aliased type
    * - All others → ClassName from the qualified name
    */
   private fun effectiveJavaTypeName(type: Type): TypeName {
      return when {
         type is PrimitiveType -> TypeName.get(PrimitiveTypes.getJavaType(type))
         type is ArrayType -> {
            val innerType = effectiveJavaTypeName(type.type)
            ParameterizedTypeName.get(ClassName.get(List::class.java), innerType.box())
         }
         type is ObjectType && type.allFields.isEmpty() && type.inheritsFromPrimitive -> {
            TypeName.get(PrimitiveTypes.getJavaType(type.basePrimitive!!))
         }
         type is TypeAlias -> effectiveJavaTypeName(type.aliasType!!)
         else -> ClassName.bestGuess(type.qualifiedName)
      }
   }

   private fun generatesAsInterface(type: Type): Boolean {
      return type is ObjectType && type.allFields.isEmpty() && !type.inheritsFromPrimitive
   }

   private fun generateInterface(type: ObjectType): WritableSource {
      val qualifiedName = nameOverrides[type.qualifiedName] ?: type.toQualifiedName()
      val builder = TypeSpec.interfaceBuilder(qualifiedName.typeName)
         .addModifiers(Modifier.PUBLIC)
      if (!type.anonymous) {
         builder.addAnnotation(dataTypeAnnotation(type.qualifiedName))
      }
      return javaFileSource(qualifiedName, builder.build())
   }

   private fun generateEnum(type: EnumType): WritableSource? {
      // Java doesn't support enum inheritance — skip inherited enums
      if (type.baseEnum != type) {
         return null
      }

      val qualifiedName = type.toQualifiedName()
      val builder = TypeSpec.enumBuilder(qualifiedName.typeName)
         .addModifiers(Modifier.PUBLIC)
         .addAnnotation(dataTypeAnnotation(type.qualifiedName))

      val hasValues = type.values.any { it.value != it.name }
      if (hasValues) {
         val firstValue = type.values.first { it.value != it.name }.value
         val valueTypeName = javaTypeNameForEnumValue(firstValue)

         builder.addField(valueTypeName, "value", Modifier.PRIVATE, Modifier.FINAL)
         builder.addMethod(
            MethodSpec.constructorBuilder()
               .addParameter(valueTypeName, "value")
               .addStatement("this.value = value")
               .build()
         )
         builder.addMethod(
            MethodSpec.methodBuilder("getValue")
               .addModifiers(Modifier.PUBLIC)
               .returns(valueTypeName)
               .addStatement("return this.value")
               .build()
         )
      }

      type.values.forEach { enumValue ->
         if (hasValues) {
            val anonymousType = when (enumValue.value) {
               is String -> TypeSpec.anonymousClassBuilder("\$S", enumValue.value).build()
               is Number -> TypeSpec.anonymousClassBuilder("\$L", enumValue.value).build()
               else -> TypeSpec.anonymousClassBuilder("\$S", enumValue.value.toString()).build()
            }
            builder.addEnumConstant(enumValue.name, anonymousType)
         } else {
            builder.addEnumConstant(enumValue.name)
         }
      }

      return javaFileSource(qualifiedName, builder.build())
   }

   private fun javaTypeNameForEnumValue(value: Any): TypeName {
      return when (value) {
         is String -> ClassName.get(String::class.java)
         is Int -> TypeName.INT
         is Long -> TypeName.LONG
         is Double -> TypeName.DOUBLE
         is Float -> TypeName.FLOAT
         is Number -> TypeName.INT
         else -> ClassName.get(String::class.java)
      }
   }

   private fun generateAnnotationType(type: AnnotationType): WritableSource {
      val qualifiedName = type.toQualifiedName()
      val builder = TypeSpec.annotationBuilder(qualifiedName.typeName)
         .addModifiers(Modifier.PUBLIC)
      type.fields.forEach { field ->
         builder.addMethod(
            MethodSpec.methodBuilder(field.name)
               .addModifiers(Modifier.PUBLIC, Modifier.ABSTRACT)
               .returns(effectiveJavaTypeName(field.type))
               .build()
         )
      }
      return javaFileSource(qualifiedName, builder.build())
   }

   private fun dataTypeAnnotation(qualifiedName: String): AnnotationSpec {
      return AnnotationSpec.builder(DataType::class.java)
         .addMember("value", "\$S", qualifiedName)
         .addMember("imported", "\$L", true)
         .build()
   }

   private fun javaFileSource(qualifiedName: QualifiedName, typeSpec: TypeSpec): WritableSource {
      val javaFile = JavaFile.builder(qualifiedName.namespace, typeSpec).build()
      return JavaFileWritableSource(qualifiedName, javaFile)
   }
}

data class JavaFileWritableSource(
   val qualifiedName: QualifiedName,
   val javaFile: JavaFile
) : WritableSource {
   override val path: Path = qualifiedName.toJavaPath()
   override val content: String = javaFile.toString()
}

private fun QualifiedName.toJavaPath(): Path {
   val rawPath = this.toString().split(".").fold(Paths.get("")) { path, part -> path.resolve(part) }
   return rawPath.resolveSibling(rawPath.fileName.toString() + ".java")
}

/** Strips any number of [ArrayType] and [StreamType] wrappers to reach the element type. */
private fun Type.elementType(): Type = when (this) {
   is ArrayType -> this.type.elementType()
   else -> this
}

class JavaCodeGenerationFailedException(message: String) : RuntimeException(message)
