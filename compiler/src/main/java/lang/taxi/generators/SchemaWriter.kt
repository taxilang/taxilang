package lang.taxi.generators

import lang.taxi.NamespacedTaxiDocument
import lang.taxi.TaxiDocument
import lang.taxi.accessors.Accessor
import lang.taxi.expressions.Expression
import lang.taxi.ontology.Intent
import lang.taxi.ontology.Relationship
import lang.taxi.services.*
import lang.taxi.services.operations.constraints.Constraint
import lang.taxi.types.*
import lang.taxi.types.Annotation
import lang.taxi.utils.asTaxiStringLiteral
import org.http4k.appendIfNotBlank

typealias AnnotationFilter = (Annotatable, Annotation) -> Boolean
typealias TypeFilter = (Type) -> Boolean
object TypeFilters {
   fun excludeIfNamespaceStartsWith(namespace: String): TypeFilter {
      return { type ->
         !type.toQualifiedName().namespace.startsWith(namespace)
      }
   }
   fun allOf(vararg filters: TypeFilter): TypeFilter {

      return allOf(filters.asList())
   }
   fun allOf(filters: List<TypeFilter>): TypeFilter {
      return { type ->
         filters.all { it(type) }
      }
   }
   private val excludedNamespaces = setOf<String>(
      "taxi.stdlib",
      "lang.taxi",
      "taxi.http"
   )
   val EVERYTHING: TypeFilter = { true }
   val EXCLUDE_STD_LIB: TypeFilter = { type -> !isStdLibNamespace(type.toQualifiedName().namespace) }

   /**
    * True for the namespaces of Taxi's own declarations, which [EXCLUDE_STD_LIB] leaves out of generated schemas.
    */
   fun isStdLibNamespace(namespace: String): Boolean =
      excludedNamespaces.any { namespace == it || namespace.startsWith(it) }
}

open class SchemaWriter(
   /**
    * Allows the caller to optionally filter annotations that will / won't be written out.
    * A first-pass implementation, and will likely be refactored into something more robust that
    * allows filtering of more things than just annotations
    */
   private val annotationFilter: (Annotatable, Annotation) -> Boolean = { _, _ -> true },

   /**
    * Allows the caller to optionally filter types that will / won't be written out.
    * If a type is not written out, it's expected to be provided from another schema, or the
    * resulting code won't compile.
    */
   private val typeFilter: (Type) -> Boolean = TypeFilters.EXCLUDE_STD_LIB
) {
   private val formatter = SourceFormatter()

   enum class ImportLocation {
      /**
       * Imports are written at the top of each individual generated taxi string.
       * As a result, each taxi string is self-describing.
       * However, these strings cannot be concatenated together into a single
       * taxi string, as the location of the imports makes them invalid
       */
      WriteImportsInline,

      /**
       * Imports are returned as a seperate taxi string - the first item in the returned list.
       * As a result, the strings can be concatenated together into a single taxi string
       * with multiple namespaces.
       */
      CollectImports
   }

   fun generateSchemas(
      docs: List<TaxiDocument>,
      importLocation: ImportLocation = ImportLocation.CollectImports
   ): List<String> {
      return docs.flatMap { generateSchema(it, importLocation) }.map { it.withLiteralLineBreaks() }
   }

   /**
    * Writes [type] on its own.  With no schema to say which relationships and types exist, a concept's member types
    * and the relationships it takes part in are written so they can't be mistaken for each other - see [SchemaNames].
    */
   fun generateTaxi(type: Type): String {
      return generateTaxiForTypes(listOf(type), type.toQualifiedName().namespace, schemaNames = null)
         .single()
         .withLiteralLineBreaks()
   }

   private fun generateSchema(doc: TaxiDocument, importLocation: ImportLocation): List<String> {
      data class SourceAndImports(val source: String, val imports: List<String>)

      val sources = doc.toNamespacedDocs()
         .mapNotNull { namespacedDoc ->
            val (importedTypes, types) = getImportsAndTypes(namespacedDoc)


            val schemaNames = SchemaNames(
               relationshipNames = doc.relationships.map { it.toQualifiedName().typeName }.toSet(),
               typeNames = doc.types.map { it.toQualifiedName().typeName }.toSet()
            )
            val typeDeclarations = generateTaxiForTypes(types, namespacedDoc.namespace, schemaNames)
               .filter { it.isNotEmpty() }
            // typeDeclarations excludes any types in the schema that were present,
            // but we don't need to output. (eg., builtin types).
            // To prevent emitting empty schemas, check now and bail
            if (typeDeclarations.isEmpty() && namespacedDoc.services.isEmpty()
               && namespacedDoc.intents.isEmpty() && namespacedDoc.relationships.isEmpty()
            ) {
               return@mapNotNull null
            }

            val relationshipDeclarations = namespacedDoc.relationships.map { generateRelationshipDeclaration(it, namespacedDoc.namespace) }
            val intentDeclarations = namespacedDoc.intents.map { generateIntentDeclaration(it, namespacedDoc.namespace) }
            val typesTaxiString = (typeDeclarations + relationshipDeclarations + intentDeclarations).joinToString("\n\n").trim()

            val requiredImportsInServices = findImportedTypesOnServices(namespacedDoc.services)
            val requiredImports = (importedTypes + requiredImportsInServices)
               .distinctBy { it.qualifiedName }
            val imports = requiredImports.map { "import ${it.qualifiedName}" }


            val servicesTaxiString =
               namespacedDoc.services.joinToString("\n") { generateServiceDeclaration(it, namespacedDoc.namespace) }
                  .trim()
            //return:
            // Wrap in namespace declaration, if it exists
            val rawTaxi = """${typesTaxiString.prependIndent()}

${servicesTaxiString.prependIndent()}"""
               .let { taxiBlock ->
                  if (namespacedDoc.namespace.isNotEmpty()) {
                     """namespace ${namespacedDoc.namespace} {
$taxiBlock
}
""".trim()
                  } else {
                     taxiBlock
                  }
               }

            val taxiWithImports = if (importLocation == ImportLocation.WriteImportsInline) {
               """${imports.joinToString("\n")}
               |
               |$rawTaxi
            """.trimMargin().trim()
            } else {
               rawTaxi
            }
            SourceAndImports(formatter.format(taxiWithImports), imports)
         }


      return if (importLocation == ImportLocation.CollectImports) {
         val importStatements = sources.flatMap { it.imports }
         // The .joinToString() below generates an emptyString ("") if importStatements is empty,
         // which results in an empty string being prepended to the output set.
         // Avoid this by checking if the importStatemnts was empty
         if (importStatements.isNotEmpty()) {
            val imports = importStatements.joinToString("\n")
            listOf(imports) + sources.map { it.source }
         } else {
            sources.map { it.source }
         }

      } else {
         sources.map { it.source }
      }
   }

   /**
    * The short names of the schema's relationships and types.  In a concept body, a bare name could be either,
    * so a name that's both is written so it reads back as the one it is.
    */
   private data class SchemaNames(val relationshipNames: Set<String>, val typeNames: Set<String>)

   /**
    * [schemaNames] are the short names in the schema, or null when they aren't known (eg: writing a single type),
    * in which case every name in a concept body is treated as one that might clash.
    */
   private fun generateTaxiForTypes(
      types: List<Type>,
      currentNamespace: String,
      schemaNames: SchemaNames?
   ): List<String> {
      val typeDeclarations = types
         // Exclude formatted types -- these are declared inline at the field reference
         // Note : This is breaking top-level fomratted types, eg:
         // type CurrenySymbol inherits String( @format = "[A-Z]{3,3}" )
         // For now, I've worked around it in the xml code gen (the only place that supports this currently)
         // by not setting the formattedInstanceOfType.  It produces the correct output, but it's a bit hacky
         //
//         .filterNot { it is ObjectType && it.declaresFormat }
         .filterNot { it is PrimitiveType }
         .filter { typeFilter(it) }
         .map { generateTypeDeclaration(it, currentNamespace, schemaNames) }
      return typeDeclarations
   }

   private fun findImportedTypesOnServices(services: Set<Service>): List<UnresolvedImportedType> {
      return services.flatMap {
         it.operations.flatMap { operation ->
            val allOperationTypeReferences =
               operation.parameters.map { parameter -> parameter.type } + operation.returnType
            allOperationTypeReferences.filterIsInstance<UnresolvedImportedType>()
         }
      }.distinct()
   }

   private fun getImportsAndTypes(doc: TaxiDocument): Pair<List<UnresolvedImportedType>, List<Type>> {
      val imports = doc.types.filterIsInstance<UnresolvedImportedType>()
      val types = doc.types.filter { it !is UnresolvedImportedType }
      return imports to types

   }

   private fun generateServiceDeclaration(service: Service, namespace: String): String {
      val operations = service.members.joinToString("\n") {
         when (it) {
            is QueryOperation -> it.asTaxi()
            is Operation -> generateOperationDeclaration(it, namespace)
            is Table -> it.asTaxi()
            is Stream -> it.asTaxi()
            else -> error("Unhandled service member type ${it::class.simpleName}")
         }
      }.prependIndent()
//        service PersonService {
//            @Get("/foo/bar")
//            operation getPerson(@AnotherAnnotation PersonId):Person
//        }

      return """${service.typeDoc.asTypeDocBlock()}${generateAnnotations(service)}
service ${service.toQualifiedName().qualifiedRelativeTo(namespace)} {
$operations
}""".trim()
   }

   private fun generateAnnotations(annotatedElement: Annotatable, declaredFormats: List<String> = emptyList()): String {
      val annotations = annotatedElement.annotations
         .filter { annotation -> annotationFilter(annotatedElement, annotation) }
         .map { annotation ->
            if (annotation.parameters.isEmpty()) {
               "@${annotation.qualifiedName}"
            } else {
               val annotationParams =
                  annotation.parameters.map { "${it.key} = ${it.value!!.inQuotesIfNeeded()}" }.joinToString(" , ")
               "@${annotation.qualifiedName}($annotationParams)"
            }
         }.joinToString("\n")
      val formats = declaredFormats.joinToString("\n") { "@Format(${it.asWritableLiteral()}) " }
      return (annotations + "\n" + formats).trim()
   }

   private fun generateOperationDeclaration(operation: Operation, namespace: String): String {
      val returnType = operation.returnType.takeIf { it != VoidType.VOID }
      val signature = generateSignature(operation.name, operation.parameters, returnType, operation.contract, namespace)
      val satisfies = if (operation.satisfiedIntents.isNotEmpty()) {
         " satisfies " + operation.satisfiedIntents.joinToString(", ") { nameRelativeTo(it, namespace) }
      } else ""
      val typeDoc = operation.typeDoc.asTypeDocBlock()
      val annotations = generateAnnotations(operation)
      val scope = if (!operation.scope.isDefault) operation.scope.token + " " else ""
      val typeArguments = if (operation.typeArguments.isNotEmpty()) {
         operation.typeArguments.joinToString(", ", prefix = "<", postfix = "> ") { it.declaredName }
      } else ""
      return """$typeDoc
$annotations
${scope}operation $typeArguments$signature$satisfies""".trimIndent()
         .trim()
         .trimEmptyLinesOutsideDocs()
   }

   /**
    * Written the same way as an operation, with `intent` in place of `operation`.
    * eg: `write intent Purchase( request : ProductRequest ) : PurchaseConfirmation`
    */
   private fun generateIntentDeclaration(intent: Intent, namespace: String): String {
      val signature = generateSignature(intent.toQualifiedName().typeName, intent.parameters, intent.returnType, intent.contract, namespace)
      val scope = intent.scope?.let { it.token + " " } ?: ""
      return """${intent.typeDoc.asTypeDocBlock()}
${generateAnnotations(intent)}
${scope}intent $signature""".trim()
         .trimEmptyLinesOutsideDocs()
   }

   /**
    * eg: `relationship worksFor : Person -> LegalEntity?`, `relationship isIssuedBy -> Issuer[]` or `relationship isIssuedBy`
    */
   private fun generateRelationshipDeclaration(relationship: Relationship, namespace: String): String {
      val source = relationship.source?.let { " : " + typeAsTaxi(it, namespace) } ?: ""
      val target = relationship.target?.let { " -> " + typeAsTaxi(it, namespace, relationship.targetNullable) } ?: ""
      return """${relationship.typeDoc.asTypeDocBlock()}
${generateAnnotations(relationship)}
relationship ${relationship.toQualifiedName().typeName}$source$target""".trim()
         .trimEmptyLinesOutsideDocs()
   }

   /**
    * The part of an operation or intent after its keyword: the name, parameters, return type and return contract.
    * eg: `findPerson( PersonId ) : Person`
    */
   private fun generateSignature(
      name: String,
      parameters: List<Parameter>,
      returnType: Type?,
      contract: OperationContract?,
      namespace: String
   ): String {
      var paramsHaveDocs = false
      val paramsList = parameters.map { param ->
         val constraintString = constraintString(param.constraints)
         val paramAnnotations = generateAnnotations(param) + " "
         val paramDocs = param.typeDoc.asTypeDocBlock()
         if (param.typeDoc != null) {
            paramsHaveDocs = true
         }
         val paramName = if (!param.name.isNullOrEmpty()) param.name?.reservedWordEscaped() + " : " else ""
         val paramDeclaration = typeAsTaxi(param.type, namespace, param.nullable)
         val defaultValue = param.defaultValue?.let { "=${it.asTaxi()}" } ?: ""
         paramDocs + paramAnnotations + paramName + paramDeclaration + constraintString + defaultValue
      }

      val params = if (paramsHaveDocs || paramsList.size > 2) {
         // Put each param on a seperate line
         paramsList.joinToString(prefix = "\n    ", separator = ",\n   ")
      } else {
         // Bunch params together.
         paramsList.joinToString(", ")
      }

      val returnDeclaration = if (returnType != null) {
         val returnContract = if (contract != null) generateReturnContract(contract) else ""
         " : ${typeAsTaxi(returnType, namespace)}$returnContract"
      } else {
         ""
      }
      return "$name( $params )$returnDeclaration"
   }

   private fun generateReturnContract(contract: OperationContract): String {
      return constraintString(contract.returnTypeConstraints)
   }

   private fun constraintString(constraints: List<Constraint>): String {
      if (constraints.isEmpty()) {
         return ""
      }
      val constraintString = constraints
         .map { it.asTaxi() }
         .joinToString(", ")

      return "( $constraintString )"
   }

   private fun generateTypeDeclaration(type: Type, currentNamespace: String, schemaNames: SchemaNames?): String {
      return when (type) {
         is ObjectType -> generateObjectTypeDeclaration(type, currentNamespace)
         is TypeAlias -> generateTypeAliasDeclaration(type, currentNamespace)
         is EnumType -> generateEnumDeclaration(type, currentNamespace)
         is ArrayType -> "" // We don't generate top-level array types
         is TaxiStatementGenerator -> type.asTaxi()
         is Concept -> generateConceptDeclaration(type, currentNamespace, schemaNames)
         else -> TODO("No schema writer defined for type $type")
      }
   }

   /**
    * eg:
    * ```
    * concept Bond inherits Security {
    *    CouponRate
    *    MaturityDate?
    *    hasIssuer -> BondIssuer
    *    isListedOn
    *    fbc.isIssuedBy
    * }
    * ```
    * A relationship from another namespace is written with its qualified name, as types are.
    *
    * A name that's both a relationship and a type (or any name, when [schemaNames] is null) is written so it reads
    * back as the one it is:
    * - a member type is written with its qualified name.  A collection of a type with no namespace, which can't be
    *   qualified, is written as `Array<rel>`, as `rel[]` would be read as the relationship.
    * - a relationship the concept takes part in is written with its qualified name.
    */
   private fun generateConceptDeclaration(type: Concept, currentNamespace: String, schemaNames: SchemaNames?): String {
      val members = type.members.map { member ->
         val elementType = Arrays.unwrapPossibleArrayType(member.type)
         val sharesRelationshipName = schemaNames == null ||
            elementType.toQualifiedName().typeName in schemaNames.relationshipNames
         val memberType = when {
            !sharesRelationshipName -> typeAsTaxi(member.type, currentNamespace, member.nullable)
            member.type is ArrayType && elementType.toQualifiedName().namespace.isEmpty() ->
               "Array<${typeAsTaxi(elementType, currentNamespace = "")}>" + (if (member.nullable) "?" else "")

            else -> typeAsTaxi(member.type, currentNamespace = "", member.nullable)
         }
         member.typeDoc.asTypeDocBlock() + generateAnnotations(member).appendNewlineIfNotEmpty() + memberType
      }
      val restrictions = type.restrictions.map { restriction ->
         val target = typeAsTaxi(restriction.targetType, currentNamespace, restriction.nullable)
         restriction.typeDoc.asTypeDocBlock() + generateAnnotations(restriction).appendNewlineIfNotEmpty() +
            "${restriction.relationship.toQualifiedName().qualifiedRelativeTo(currentNamespace)} -> $target"
      }
      val participations = type.participations.map { participation ->
         val relationshipName = participation.relationship.toQualifiedName()
         val sharesTypeName = schemaNames == null || relationshipName.typeName in schemaNames.typeNames
         participation.typeDoc.asTypeDocBlock() + generateAnnotations(participation).appendNewlineIfNotEmpty() +
            relationshipName.qualifiedRelativeTo(if (sharesTypeName) "" else currentNamespace)
      }
      val body = (members + restrictions + participations).joinToString("\n").prependIndent()
      return """${type.typeDoc.asTypeDocBlock()}
${generateAnnotations(type)}
concept ${type.toQualifiedName().typeName.reservedWordEscaped()}${getInheritanceString(type, currentNamespace)} {
$body
}""".trim()
         .trimEmptyLinesOutsideDocs()
   }

   private fun generateEnumDeclaration(type: EnumType, currentNamespace: String): String {
      val enumDocs = type.typeDoc.asTypeDocBlock()

      if (type.inheritsFrom.isNotEmpty() && type.inheritsFrom.first() != PrimitiveType.ANY) {
         // This is an inherited enum
         // We just output the inheritence, as all the values come from the base typpe
         return buildString {
            appendLine(enumDocs)
            appendLine("""${generateAnnotations(type).appendNewlineIfNotEmpty()} ${enumKeyword(type)} ${type.toQualifiedName().typeName}${getInheritanceString(type, currentNamespace)}""")
         }.trimEmptyLinesOutsideDocs()
      }

      val enumValueDeclarations = type.values.map { enumValue ->
         val enumValueTypedoc = enumValue.typeDoc.asTypeDocBlock()
         val enumValueDeclaration = if (enumValue.name != enumValue.value) {
            "(${enumValue.value.inQuotesIfNeeded()})"
         } else ""
         val synonymDeclaration = when {
            enumValue.synonyms.isEmpty() -> ""
            enumValue.synonyms.size == 1 -> " synonym of ${enumValue.synonyms.first()}"
            else -> " synonym of [${enumValue.synonyms.joinToString(",")}]"
         }

         """$enumValueTypedoc
${generateAnnotations(enumValue)} ${enumValue.name.reservedWordEscaped()}$enumValueDeclaration${synonymDeclaration}""".trim().trimEmptyLinesOutsideDocs()
      }.joinToString(",\n").prependIndent()
      return """$enumDocs
${generateAnnotations(type).appendNewlineIfNotEmpty()} ${enumKeyword(type)} ${type.toQualifiedName().typeName} {
$enumValueDeclarations
}
        """.trimEmptyLinesOutsideDocs()
   }

   private fun generateTypeAliasDeclaration(type: TypeAlias, currentNamespace: String): String {
      val aliasType = type.aliasType!!
      val aliasTypeString = typeAsTaxi(aliasType, currentNamespace)

      return "type alias ${type.toQualifiedName().typeName.reservedWordEscaped()} as $aliasTypeString"
   }

   private fun generateObjectTypeDeclaration(type: ObjectType, currentNamespace: String): String {

      val body = if (type.fields.isNotEmpty()) {
         val fieldDelcarations =
            type.fields.map { generateFieldDeclaration(it, currentNamespace) }.joinToString("\n").prependIndent()
         """{
            |$fieldDelcarations
            |}
         """.trimMargin()
      } else ""

      val modifiers = type.modifiers
         .sortedConventionally()
         .joinToString(" ") { it.token }

      val inheritanceString = getInheritanceString(type, currentNamespace)
      val satisfiesString = if (type.declaredSatisfies.isNotEmpty()) {
         " satisfies " + type.declaredSatisfies.joinToString(", ") { nameRelativeTo(it, currentNamespace) }
      } else ""

      // When writing formats, we only care about the ones declared on this type, not inherited elsewhere
      val inheritedFormats = type.inheritsFrom.flatMap { it.format ?: emptyList() }
      val declaredFormats = (type.format ?: emptyList()).filter { !inheritedFormats.contains(it) }

      val typeDoc = type.typeDoc.asTypeDocBlock()
      val annotations = generateAnnotations(type, declaredFormats)

      val typeKind = if (type.fields.isEmpty() && type.declaredSatisfies.isEmpty()) "type" else "model"
      return """$typeDoc
         |$annotations
         |$modifiers $typeKind ${type.toQualifiedName().typeName.reservedWordEscaped()}$inheritanceString$satisfiesString $body"""
         .trimMargin()
         .trimEmptyLinesOutsideDocs()
   }

   private fun getInheritanceString(type: Type, currentNamespace: String): String {
      val declaredInheritance = type.inheritsFrom.filter { it != PrimitiveType.ANY }
      return if (declaredInheritance.isEmpty()) {
         ""
      } else {
         " inherits " + declaredInheritance.joinToString(",") { typeAsTaxi(it, currentNamespace) }
      }
   }

   private fun generateFieldDeclaration(field: Field, currentNamespace: String): String {
      val fieldType = field.type
      val fieldTypeString = typeAsTaxi(fieldType, currentNamespace, field.nullable)
      val constraints = constraintString(field.constraints)
      val accessor = field.accessor?.let {
         if (it is Expression) {
            "by ${accessorAsString(it)}"
         } else {
            accessorAsString(it)
         }
      } ?: ""
      // eg: `satisfies Person::EmailAddress, worksFor`
      val bindings = if (field.memberBindings.isNotEmpty()) {
         " satisfies " + field.memberBindings.joinToString(", ") { binding ->
            when (binding) {
               is ConceptMemberBinding -> nameRelativeTo(binding.concept, currentNamespace) + "::" + typeAsTaxi(binding.memberType, currentNamespace)
               is RelationshipBinding -> nameRelativeTo(binding.relationship, currentNamespace)
            }
         }
      } else ""
      val annotations = generateAnnotations(field)
      val typeDoc = field.typeDoc.asTypeDocBlock()

      return "$typeDoc $annotations ${field.name.reservedWordEscaped()} : $fieldTypeString $constraints$bindings $accessor".trim()
   }

   private fun nameRelativeTo(named: Named, currentNamespace: String): String {
      return named.toQualifiedName().qualifiedRelativeTo(currentNamespace)
   }

   private fun accessorAsString(accessor: Accessor): String {
      return when (accessor) {
         is TaxiStatementGenerator -> accessor.asTaxi()
         else -> "/* accessor of type ${accessor::class.simpleName} does not support taxi generation */"
      }
   }

   private fun typeAsTaxi(type: Type, currentNamespace: String, nullability: Boolean = false): String {
      val nullableString = if (nullability) "?" else ""
      fun nestedArray(type: ArrayType) = "Array<" + typeAsTaxi(type.type, currentNamespace) + ">"
      fun simpleArray(type: ArrayType) = typeAsTaxi(type.type, currentNamespace) + "[]"
      val typeHasFormat = if (type.format != null) {
         val inheritedFormats = type.inheritsFrom.flatMap { it.format ?: emptyList() }.filterNotNull()
         val formatsNotInherited = (type.format ?: emptyList()).filter { !inheritedFormats.contains(it) }
         formatsNotInherited.isNotEmpty()
      } else false
      return when {
         type is ArrayType -> (if (type.type is ArrayType) nestedArray(type) else simpleArray(type)) + nullableString
         type is UnresolvedImportedType -> type.toQualifiedName().qualifiedRelativeTo(currentNamespace) + nullableString
         type is TypeArgument -> type.declaredName + nullableString
//         typeHasFormat -> {
//            typeAsTaxi(
//               type,
//               currentNamespace
//            ) + nullableString /*+ """( ${writeFormat(type.format, type.offset)} )"""*/
//         }
         else -> type.toQualifiedName().qualifiedRelativeTo(currentNamespace) + nullableString
      }
   }

   private fun writeFormat(formats: List<String>?, offset: Int?): String {
      return when {
         formats != null && offset != null -> """@format = [${formats.joinToString(", ") { it.asWritableLiteral() }}] @offset = $offset"""
         formats != null -> formats.joinToString(", ") { "@format = ${it.asWritableLiteral()}" }
         offset != null -> """@offset = $offset"""
         else -> ""
      }
   }
}

private fun String.appendNewlineIfNotEmpty(): String {
   return if (this.isBlank()) {
      this
   } else {
      this + "\n"
   }
}

/**
 * Writes the docs as a `[[ ]]` block.
 * Docs that span several lines put the brackets on lines of their own, so that when the docs
 * are read back, every line has the same indentation and none is lost.
 */
private fun String?.asTypeDocBlock(): String {
   return when {
      this.isNullOrBlank() -> ""
      this.trim().contains("\n") -> "[[\n${this.trim()}\n]]\n"
      else -> "[[ ${this.trim()} ]]\n"
   }
}

/**
 * Removes blank lines between declarations, and trims each line.
 * Blank lines and indentation inside a `[[ ]]` docs block are part of the docs, so are kept.
 */
private fun String.trimEmptyLinesOutsideDocs(): String {
   var insideDocs = false
   return trimLinesKeepingDocsIndentation(this.lines())
      .filter { line ->
         val keep = insideDocs || line.isNotEmpty()
         if (insideDocs) {
            insideDocs = !line.endsWith("]]")
         } else if (line.startsWith("[[")) {
            insideDocs = line == "[[" || !line.endsWith("]]")
         }
         keep
      }
      .joinToString("\n")
}

private fun enumKeyword(type: EnumType): String = if (type.isLenient) "lenient enum" else "enum"

private fun Any.inQuotesIfNeeded(): String {
   return when (this) {
      is Boolean -> this.toString()
      is Number -> this.toString()
      else -> this.toString().asWritableLiteral()
   }
}

/*
 * A string literal's line breaks are part of its value, but the writer assembles and formats source line by line
 * (trimMargin, prependIndent, SourceFormatter), which would re-indent the literal's later lines or strip a leading
 * `|` from them.  So while the source is assembled, a literal's line breaks are held as private-use characters, and
 * put back once it's finished.
 */
private const val LITERAL_LF = '\uE000'
private const val LITERAL_CR = '\uE001'

private fun String.asWritableLiteral(): String {
   require(LITERAL_LF !in this && LITERAL_CR !in this) {
      "Can't write this as a Taxi string literal: it contains a character (U+E000 or U+E001) the writer reserves: $this"
   }
   return asTaxiStringLiteral().replace('\n', LITERAL_LF).replace('\r', LITERAL_CR)
}

private fun String.withLiteralLineBreaks(): String = replace(LITERAL_LF, '\n').replace(LITERAL_CR, '\r')

