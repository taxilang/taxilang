package lang.taxilang.maven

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
import lang.taxi.generators.WritableSource
import lang.taxi.generators.java.JavaGenerator
import lang.taxi.jvm.common.PrimitiveTypes
import lang.taxi.query.Parameter
import lang.taxi.query.QueryMode
import lang.taxi.query.TaxiQlQuery as CompilerQuery
import lang.taxi.types.ArrayType
import lang.taxi.types.Concept
import lang.taxi.types.ObjectType
import lang.taxi.types.PrimitiveType
import lang.taxi.types.QualifiedName
import lang.taxi.types.StreamType
import lang.taxi.types.Type
import lang.taxi.types.TypeAlias
import lang.taxi.types.UserType
import java.nio.file.Path
import java.nio.file.Paths
import javax.lang.model.element.Modifier

private val UNARY_QUERY_CLASS = ClassName.get("lang.taxilang.jvm.core", "UnaryTaxiQlQuery")
private val STREAMABLE_QUERY_CLASS = ClassName.get("lang.taxilang.jvm.core", "StreamableTaxiQlQuery")
private val TYPE_REFERENCE_CLASS = ClassName.get("com.fasterxml.jackson.core.type", "TypeReference")
private val MAP_OF_STRING_TO_OBJECT = ParameterizedTypeName.get(
   ClassName.get("java.util", "Map"),
   ClassName.get("java.lang", "String"),
   ClassName.get("java.lang", "Object"),
)

/**
 * Compiles `.taxiql` query sources against a Taxi schema and generates Java source files.
 *
 * For each named query the generator produces:
 * - Java model classes for every type in the query's result type graph (via [JavaGenerator]).
 * - A concrete `TaxiQlQuery` implementation class:
 *   - `stream { … }` → `implements StreamableTaxiQlQuery<T>`
 *   - `find { T }` → `implements UnaryTaxiQlQuery<T>`
 *   - `find { T[] }` → `implements UnaryTaxiQlQuery<List<T>>, StreamableTaxiQlQuery<T>`
 *   - `find { C }`, where `C` is a concept → `implements UnaryTaxiQlQuery<Map<String, Object>>`.
 *     A concept has no class of its own: the query returns whichever model satisfies it.
 *
 * This class is intentionally decoupled from Maven so that it can be unit-tested directly.
 */
class TaxiQueryCodeGenerator(private val schema: TaxiDocument) {

   /**
    * Generates a java TaxiQlQuery (for usage with the java sdk) for any
    * queries provided in [queries]
    */
   fun generate(queries: List<CompilerQuery>): List<WritableSource> {
      if (queries.isEmpty()) return emptyList()

      val allTypes = queries.flatMap { collectTypes(it) }.toSet()
      val typeFiles = generateTypeFiles(allTypes)
      val queryImplFiles = queries.flatMap { generateQueryImpl(it) }
      return typeFiles + queryImplFiles
   }

   // -------------------------------------------------------------------------
   // Type collection
   // -------------------------------------------------------------------------

   internal fun collectTypes(query: CompilerQuery): Set<Type> {
      val element = query.returnType.elementType()
      return buildSet {
         add(element)
         if (element is UserType<*, *>) addAll(element.referencedTypes)
      }
   }

   // -------------------------------------------------------------------------
   // Java model class generation
   // -------------------------------------------------------------------------

   internal fun generateTypeFiles(types: Set<Type>): List<WritableSource> {
      val namedTypes = types.filter { !it.anonymous }
      if (namedTypes.isEmpty()) return emptyList()

      val typeNames = namedTypes.map { it.qualifiedName }
      val generator = JavaGenerator(typesOrNamespaces = typeNames)
      return generator.generate(schema, emptyList(), noopEnvironment)
   }

   // -------------------------------------------------------------------------
   // Query implementation class generation
   // -------------------------------------------------------------------------

   internal fun generateQueryImpl(query: CompilerQuery): List<WritableSource> {
      val queryName = query.name
      val returnType = query.returnType
      val isStream = query.queryMode == QueryMode.STREAM
      // Strip StreamType and ArrayType wrappers to reach the element type
      val element = returnType.elementType()
      // A non-streaming query that returns a collection should expose both interfaces
      val isArray = !isStream && returnType is ArrayType

      val resultClassName: TypeName = when {
         element.anonymous -> ClassName.get(queryName.namespace, "${queryName.typeName}Result")
         element is Concept -> MAP_OF_STRING_TO_OBJECT
         else -> ClassName.bestGuess(element.qualifiedName)
      }

      val queryClassName = "${queryName.typeName}Query"

      val classBuilder = TypeSpec.classBuilder(queryClassName)
         .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
         .addMethod(taxiQlMethod(query.source))
         .addMethod(argumentsMethod(query.parameters))

      // Add constructor fields for parameterized queries
      if (query.parameters.isNotEmpty()) {
         query.parameters.forEach { param ->
            val javaType = resolveParamType(param.type)
            classBuilder.addField(javaType, param.name, Modifier.PRIVATE, Modifier.FINAL)
         }
         val constructorBuilder = MethodSpec.constructorBuilder().addModifiers(Modifier.PUBLIC)
         query.parameters.forEach { param ->
            val javaType = resolveParamType(param.type)
            val paramSpec = ParameterSpec.builder(javaType, param.name)
            if (requiresParamDataTypeAnnotation(param.type)) {
               paramSpec.addAnnotation(paramDataTypeAnnotation(param.type.qualifiedName))
            }
            constructorBuilder.addParameter(paramSpec.build())
            constructorBuilder.addStatement("this.\$L = \$L", param.name, param.name)
         }
         classBuilder.addMethod(constructorBuilder.build())
      }

      when {
         isStream -> {
            classBuilder
               .addSuperinterface(ParameterizedTypeName.get(STREAMABLE_QUERY_CLASS, resultClassName))
               .addMethod(streamTypeMethod(resultClassName))
         }
         isArray -> {
            val listOfResult = ParameterizedTypeName.get(ClassName.get(List::class.java), resultClassName)
            classBuilder
               .addSuperinterface(ParameterizedTypeName.get(UNARY_QUERY_CLASS, listOfResult))
               .addSuperinterface(ParameterizedTypeName.get(STREAMABLE_QUERY_CLASS, resultClassName))
               .addMethod(responseTypeMethod(listOfResult))
               .addMethod(streamTypeMethod(resultClassName))
         }
         else -> {
            classBuilder
               .addSuperinterface(ParameterizedTypeName.get(UNARY_QUERY_CLASS, resultClassName))
               .addMethod(responseTypeMethod(resultClassName))
         }
      }

      val javaFile = JavaFile.builder(queryName.namespace, classBuilder.build()).build()
      val sources = mutableListOf<WritableSource>(
         SimpleWritableSource(qualifiedNamePath(queryName.namespace, queryClassName), javaFile.toString())
      )

      if (element.anonymous && element is ObjectType) {
         sources += generateAnonymousResultClass(element, queryName)
      }

      return sources
   }

   private fun taxiQlMethod(source: String): MethodSpec {
      // Use a Java text block so the query source is readable in the generated file.
      // The content lines and closing delimiter are at column 0; Java's incidental
      // whitespace algorithm leaves the string value unchanged.
      val textBlock = "\"\"\"\n${source}\n\"\"\""
      return MethodSpec.methodBuilder("getTaxiQl")
         .addModifiers(Modifier.PUBLIC)
         .addAnnotation(Override::class.java)
         .returns(String::class.java)
         .addStatement("return \$L", textBlock)
         .build()
   }

   /**
    * `@Override public TypeReference<T> getStreamType() { return new TypeReference<T>() {}; }`
    */
   private fun streamTypeMethod(elementClass: TypeName): MethodSpec {
      val typeRef = ParameterizedTypeName.get(TYPE_REFERENCE_CLASS, elementClass)
      return MethodSpec.methodBuilder("getStreamType")
         .addModifiers(Modifier.PUBLIC)
         .addAnnotation(Override::class.java)
         .returns(typeRef)
         .addStatement("return new \$T() {}", typeRef)
         .build()
   }

   /**
    * `@Override public TypeReference<T> getResponseType() { return new TypeReference<T>() {}; }`
    *
    * Works for both simple types (`T = Flight`) and generic types (`T = List<Flight>`).
    * Jackson resolves the element type from the generic type information captured in the
    * `TypeReference` anonymous class.
    */
   private fun responseTypeMethod(responseTypeName: com.palantir.javapoet.TypeName): MethodSpec {
      val typeRef = ParameterizedTypeName.get(TYPE_REFERENCE_CLASS, responseTypeName)
      return MethodSpec.methodBuilder("getResponseType")
         .addModifiers(Modifier.PUBLIC)
         .addAnnotation(Override::class.java)
         .returns(typeRef)
         .addStatement("return new \$T() {}", typeRef)
         .build()
   }

   // -------------------------------------------------------------------------
   // Anonymous result class generation
   // -------------------------------------------------------------------------

   private fun generateAnonymousResultClass(type: ObjectType, queryName: QualifiedName): List<WritableSource> {
      val resultName = QualifiedName(queryName.namespace, "${queryName.typeName}Result")
      val generator = JavaGenerator(
         typesOrNamespaces = listOf(type.qualifiedName),
         nameOverrides = mapOf(type.qualifiedName to resultName),
         includeAnonymousTypes = true
      )
      return generator.generate(schema, emptyList(), noopEnvironment)
   }

   // -------------------------------------------------------------------------
   // Parameter type helpers (for parameterized query constructors)
   // -------------------------------------------------------------------------

   private fun argumentsMethod(parameters: List<Parameter>): MethodSpec {
      val mapType = MAP_OF_STRING_TO_OBJECT
      val builder = MethodSpec.methodBuilder("getArguments")
         .addModifiers(Modifier.PUBLIC)
         .addAnnotation(Override::class.java)
         .returns(mapType)

      if (parameters.isEmpty()) {
         builder.addStatement("return \$T.of()", ClassName.get("java.util", "Map"))
      } else {
         builder.addStatement(
            "\$T args = new \$T<>()",
            mapType,
            ClassName.get("java.util", "LinkedHashMap"),
         )
         parameters.forEach { param ->
            builder.addStatement("args.put(\$S, \$L)", param.name, param.name)
         }
         builder.addStatement("return args")
      }

      return builder.build()
   }

   private fun resolveParamType(type: Type): TypeName {
      return when {
         type is PrimitiveType -> TypeName.get(PrimitiveTypes.getJavaType(type))
         type is ObjectType && type.allFields.isEmpty() && type.inheritsFromPrimitive ->
            TypeName.get(PrimitiveTypes.getJavaType(type.basePrimitive!!))
         type is TypeAlias -> resolveParamType(type.aliasType!!)
         else -> ClassName.bestGuess(type.qualifiedName)
      }
   }

   private fun requiresParamDataTypeAnnotation(type: Type): Boolean {
      return when (type) {
         is ObjectType -> type.allFields.isEmpty() && type.inheritsFromPrimitive
         is TypeAlias -> true
         else -> false
      }
   }

   private fun paramDataTypeAnnotation(qualifiedName: String): AnnotationSpec {
      return AnnotationSpec.builder(DataType::class.java)
         .addMember("value", "\$S", qualifiedName)
         .addMember("imported", "\$L", true)
         .build()
   }

   // -------------------------------------------------------------------------
   // Utilities
   // -------------------------------------------------------------------------

   private fun qualifiedNamePath(packageName: String, simpleName: String): Path {
      val parts = (packageName.split(".") + simpleName).filter { it.isNotEmpty() }
      return parts.drop(1).fold(Paths.get(parts[0])) { acc, part -> acc.resolve(part) }
         .resolveSibling("$simpleName.java")
   }

   private val noopEnvironment = object : lang.taxi.generators.TaxiProjectEnvironment {
      override val projectRoot: Path = Paths.get(".")
      override val outputPath: Path = Paths.get(".")
      override val project: lang.taxi.packages.TaxiPackageProject
         get() = error("TaxiPackageProject is not available in this context")
   }
}

internal data class SimpleWritableSource(override val path: Path, override val content: String) : WritableSource

/** Strips any number of [ArrayType] and [StreamType] wrappers to reach the element type. */
private fun Type.elementType(): Type = when (this) {
   is ArrayType -> this.type.elementType()
   is StreamType -> this.type.elementType()
   else -> this
}
