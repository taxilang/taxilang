package lang.taxi.types

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import lang.taxi.ImmutableEquality
import lang.taxi.accessors.Accessor
import lang.taxi.expressions.Expression
import lang.taxi.expressions.ProjectingExpression
import lang.taxi.services.operations.constraints.Constraint
import lang.taxi.services.operations.constraints.ConstraintTarget
import lang.taxi.types.PrimitiveType.Companion.INHERITS_FROM_ANY
import lang.taxi.utils.memoizedProperty
import lang.taxi.utils.quotedIfNecessary
import java.util.concurrent.ConcurrentHashMap
import kotlin.reflect.KProperty1

data class FieldExtension(
   val name: String,
   override val annotations: List<Annotation>,
   val refinedType: Type?,
   @Deprecated("Will be removed.  Use Expressions instead")
   val defaultValue: Any?,
   /**
    * The format declared with @Format on this field extension, if any.
    * When present, it takes precedence over a format declared inline on the field.
    */
   val fieldFormat: FormatsAndZoneOffset? = null
) : Annotatable

data class ObjectTypeExtension(
   val annotations: List<Annotation> = emptyList(),
   val fieldExtensions: List<FieldExtension> = emptyList(),
   val typeDoc: String? = null,
   override val compilationUnit: CompilationUnit
) : TypeDefinition {
   fun fieldExtensions(name: String): List<FieldExtension> {
      return this.fieldExtensions.filter { it.name == name }
   }
}

data class ObjectTypeDefinition(
   val fields: Set<Field> = emptySet(),
   val annotations: Set<Annotation> = emptySet(),
   val modifiers: List<Modifier> = emptyList(),
   val inheritsFrom: List<Type> = INHERITS_FROM_ANY,
   val formatAndOffset: FormatsAndZoneOffset? = null,
//   @Deprecated("Formulas are replaced by functions and expressions")
//   val calculation: Formula? = null,
//   val offset: Int? = null,
   val isAnonymous: Boolean = false,
   val typeKind: TypeKind = TypeKind.Type,
   val expression: Expression? = null,
   /**
    * If this is a partial type, then this is the reference type
    * that this is a partial of.
    */
   val partialOfType: Type? = null,
   override val typeDoc: String? = null,
   override val compilationUnit: CompilationUnit,
   val definitionUnderConstruction: Boolean = false,
   /**
    * The concepts and relationships this model declares it satisfies, in the order they were written.
    * eg: `model Employee satisfies Person, worksFor` holds the Person concept and the worksFor relationship.
    *
    * This is only what was declared.  Whether the model actually satisfies a concept is decided by
    * [lang.taxi.ontology.Satisfaction].
    */
   val satisfies: List<ImportableToken> = emptyList()
) : TypeDefinition, Documented {


   private val equality = ImmutableEquality(
      this,
      ObjectTypeDefinition::fields,
      ObjectTypeDefinition::annotations,
      ObjectTypeDefinition::modifiers,

      ObjectTypeDefinition::formatAndOffset,
      // We can't use the expression and inheritsFrom for hash/equals,
      // as it can contain a reference to types, which creates a stack overflow.
      // So, compare the source
      ObjectTypeDefinition::expressionSource,
      ObjectTypeDefinition::inheritedFromTypeNames,
      ObjectTypeDefinition::satisfiesNames,
   )

   private val inheritedFromTypeNames = inheritsFrom.map { it.qualifiedName }

   // Compare by name, as concepts and relationships can refer back to this type
   private val satisfiesNames = satisfies.map { it.qualifiedName }

   private val expressionSource: String?
      get() {
         return expression?.asTaxi()
      }

   val isScalar = fields.isEmpty() && inheritsFrom.all { it.isScalar }
   val isPartial = this.partialOfType != null

   override fun equals(other: Any?) = equality.isEqualTo(other)
   override fun hashCode(): Int = equality.hash()

   val format: List<String>?
      get() {
         return formatAndOffset?.patterns
      }
   val offset: Int?
      get() {
         return formatAndOffset?.utcZoneOffsetInMinutes
      }
}

internal fun <T, R> KProperty1<T, Collection<R>>.toSet(): T.() -> Set<R>? {
   val prop = this
   return {
      prop.get(this).toSet()
   }
}

enum class FieldModifier(val token: String) {
   CLOSED("closed")
}

enum class Modifier(val token: String, val conventionalSortOrder: Int) {

   // A Parameter type indicates that the object
// is used when constructing requests,
// and that frameworks should freely construct
// these types based on known values.
   PARAMETER_TYPE("parameter", conventionalSortOrder = 1),

   /**
    * Closed types cannot be constructed by composing other values.
    * They can only be returned by a service.
    *
    * This is generally appropriate to describe models exposed by services.
    */
   CLOSED("closed", conventionalSortOrder = 0);

   companion object {
      fun fromToken(token: String): Modifier {
         return Modifier.values().first { it.token == token }
      }
   }
}

fun List<Modifier>.sortedConventionally(): List<Modifier> {
   return this.sortedBy { it.conventionalSortOrder }
}

data class ObjectType(
   override val qualifiedName: String,
   override var definition: ObjectTypeDefinition?,
   override val extensions: MutableList<ObjectTypeExtension> = mutableListOf()
) : UserType<ObjectTypeDefinition, ObjectTypeExtension>, Annotatable, Documented, HasChildSymbols<Type>,
   TypeWithFields {
   companion object {
      fun undefined(name: String): ObjectType {
         return ObjectType(name, definition = null)
      }
   }

   private val wrapper = LazyLoadingWrapper(this)
   override val allInheritedTypes: Set<Type>
      get() {
         return if (isDefined) wrapper.allInheritedTypes else emptySet()
      }

   val isPartialType: Boolean
      get() {
         return definition?.isPartial ?: false
      }
   val partialOfType: Type?
      get() {
         return definition?.partialOfType
      }
   override val isScalar: Boolean
      get() {
         return definition?.isScalar ?: false
      }
   override val inheritsFromPrimitive: Boolean
      get() {
         return if (isDefined) wrapper.inheritsFromPrimitive else false
      }
   override val basePrimitive: PrimitiveType?
      get() {
         return if (isDefined) wrapper.basePrimitive else null
      }
   override val definitionHash: String?
      get() {
         return if (isDefined) wrapper.definitionHash else null
      }

   val expression: Expression?
      get() {
         return definition?.expression
      }

   override val formatAndZoneOffset: FormatsAndZoneOffset?
      get() = formatAndOffsetFromTypeHierarchy

   /**
    * Indicates if this type (excluding any inherited types)
    * declares a format.
    *
    * Note that the format property will return formats
    * from inherited types.
    */
   override val declaresFormat: Boolean
      get() {
         return formatAndOffsetFromTypeHierarchy != null
      }

   override val format: List<String>?
      get() {
         return formatAndOffsetFromTypeHierarchy?.patterns
      }

   override val offset: Int?
      get() {
         return formatAndOffsetFromTypeHierarchy?.utcZoneOffsetInMinutes
      }

   /**
    * This method combines the closest defined offset and pattern.
    * (Closest defined by walking up the inheritance chain)
    * We take the closest non-null offset, and the closest non-empty set of formats
    */
   private val formatAndOffsetFromTypeHierarchy: FormatsAndZoneOffset?
      get() {
         val hierarchy =
            listOfNotNull(this.definition?.formatAndOffset) + this.inheritsFrom.mapNotNull { it.formatAndZoneOffset }
         val closestDeclaredOffset = hierarchy
            .asSequence()
            .mapNotNull { it.utcZoneOffsetInMinutes }
            .firstOrNull()

         val closetDeclaredPattern = hierarchy.asSequence()
            .map { it.patterns }
            .filter { it.isNotEmpty() }
            .firstOrNull() ?: emptyList()
         return FormatsAndZoneOffset(closetDeclaredPattern, closestDeclaredOffset)


         return if (this.definition?.formatAndOffset != null) {
            this.definition?.formatAndOffset
         } else {
            val inheritedFormats = this.inheritsFrom.filter { it.formatAndZoneOffset != null }
            when {
               inheritedFormats.isEmpty() -> null
               inheritedFormats.size == 1 -> inheritedFormats.first().formatAndZoneOffset
               else -> error("Multiple formats found in inheritence - this is an error")
            }
         }
      }
   override val anonymous: Boolean
      get() = this.definition?.isAnonymous ?: false

   private val _referencedTypes = memoizedProperty({definition}) {
      collectReferencedTypes(mutableSetOf()).toList()
   }

   // Defers access to the memorized property of referenced types
   // via a kotlin delegate
   override val referencedTypes: List<Type> by _referencedTypes

   private fun collectReferencedTypes(set: MutableSet<Type>): MutableSet<Type> {
      val inheritedTypes = this.definition?.inheritsFrom?.toList() ?: emptyList()
      set.addAll(inheritedTypes)
      set.addAll(declaredSatisfies.filterIsInstance<Concept>())
      val fieldTypes = this.allFields
         .map { it.type }
         .filter { !set.contains(it) }
      set.addAll(fieldTypes)

      fun recurseIntoType(type: Type) {
         when (type) {
            is ObjectType -> type.collectReferencedTypes(set)
            is ArrayType -> {
               set.add(type.memberType)
               recurseIntoType(type.memberType)
            }
         }
      }
      fieldTypes.forEach { recurseIntoType(it) }
      return set.filterIsInstance<UserType<*, *>>()
         .toMutableSet()

   }

   override fun addExtension(extension: ObjectTypeExtension): Either<ErrorMessage, ObjectTypeExtension> {
      val error = verifyMaxOneTypeRefinementPerField(extension.fieldExtensions)
      if (error != null) return error.left()
      this.extensions.add(extension)

      return extension.right()
   }

//   override val calculation: Formula?
//      get() = definition?.calculation

   private fun verifyMaxOneTypeRefinementPerField(fieldExtensions: List<FieldExtension>): ErrorMessage? {
      fieldExtensions.filter { it.refinedType != null }
         .forEach { proposedExtension ->
            val existingRefinedType = fieldExtensions(proposedExtension.name).mapNotNull { it.refinedType }
            if (existingRefinedType.isNotEmpty() && proposedExtension.refinedType != null) {
               return "Cannot refinement field ${proposedExtension.name} to ${proposedExtension.refinedType!!.qualifiedName} as it has already been refined to ${existingRefinedType.first().qualifiedName}"
            }
         }
      return null;
   }

   override val inheritsFrom: List<Type>
      get() {
         return definition?.inheritsFrom ?: INHERITS_FROM_ANY
      }

   val inheritsFromNames: List<String>
      get() {
         return inheritsFrom.map { it.qualifiedName }
      }

   /**
    * The concepts and relationships this model declares it satisfies.
    * This is only what was declared - use [lang.taxi.ontology.Satisfaction] to find out whether
    * the model actually satisfies a concept.
    */
   val declaredSatisfies: List<ImportableToken>
      get() {
         return definition?.satisfies ?: emptyList()
      }

   override fun getMember(name: String, permitImplicitResolution: Boolean): Either<String, Type> {
      return if (this.hasField(name)) {
         this.field(name).type.right()
      } else {
         "Type ${this.qualifiedName} has no member $name"
            .left()
      }
   }

   override fun toString(): String {
      return qualifiedName
   }

   val modifiers: List<Modifier>
      get() {
         return this.definition?.modifiers ?: emptyList()
      }

   val inheritedFields: List<Field>
      get() {
         return allInheritedTypes
            .filterIsInstance<ObjectType>()
            .flatMap { it.fields }
      }

   override val allFields: List<Field>
      get() {
         return inheritedFields + fields
      }

   override val typeDoc: String?
      get() {
         return listOfNotNull(this.definition?.typeDoc).plus(this.extensions.mapNotNull { it.typeDoc })
            .joinToString("\n")
      }
   override val fields: List<Field>
      get() {
         return this.definition?.fields?.map { field ->
            val fieldExtensions = fieldExtensions(field.name)
            val collatedAnnotations = field.annotations + fieldExtensions.annotations()
            val (refinedType, defaultValue) = fieldExtensions
               .asSequence()
               .mapNotNull { refinement -> refinement.refinedType?.let { refinement.refinedType to refinement.defaultValue } }
               .firstOrNull() ?: field.type to null
            // A @Format declared in an extension overrides the field's inline format.
            // When several extensions declare one, the last declared wins.
            // Components not set by the extension (eg., the offset) fall back to the inline format.
            val fieldFormat = fieldExtensions
               .mapNotNull { it.fieldFormat }
               .fold(field.fieldFormat) { inherited, extensionFormat ->
                  FormatsAndZoneOffset.merged(extensionFormat, inherited)
               }
            field.copy(annotations = collatedAnnotations, type = refinedType, fieldFormat = fieldFormat)
         } ?: emptyList()
      }

   override val annotations: List<Annotation>
      get() {
         val collatedAnnotations = this.extensions.flatMap { it.annotations }.toMutableList()
         definition?.annotations?.forEach { collatedAnnotations.add(it) }
         return collatedAnnotations.toList()
      }

   private fun fieldExtensions(fieldName: String): List<FieldExtension> {
      return this.extensions.flatMap { it.fieldExtensions(fieldName) }
   }

   fun annotation(name: String): Annotation = annotations.firstOrNull { it.qualifiedName == name }
      ?: error("Type ${this.qualifiedName} has no annotation named '$name'")

   /**
    * Returns a list of field references for any fields on this type, or
    * any of it's fields which are assignable to the requested type.
    *
    * Assignable indicates that the field either is the requested type, or is a superclass
    * of the requested type
    *
    * FieldReferences indicate the path from the base object (this) through fields
    * to access the available field.
    */
   fun fieldReferencesAssignableTo(
      type: Type,
      considerTypeParameters: Boolean = true,
      typeChecker: TypeChecker = TypeChecker.DEFAULT,
      includePrimitives: Boolean = false
   ): List<FieldReference> {
      return this.fieldReferencesAssignableTo(
         type,
         considerTypeParameters,
         typeChecker,
         baseObject = this,
         parentFields = emptyList(),
         includePrimitives = includePrimitives
      )
   }

   private fun fieldReferencesAssignableTo(
      type: Type,
      considerTypeParameters: Boolean = true,
      typeChecker: TypeChecker = TypeChecker.DEFAULT,
      baseObject: ObjectType,
      parentFields: List<Field>,
      includePrimitives: Boolean = false
   ): List<FieldReference> {
      return this.fields
         .filter { field ->
            // Generally, when asking "is this field assignable to that type?",
            // we don't want to consider fields that have primitive types, as they're
            // not really good candidates.
            if (field.type is PrimitiveType) {
               includePrimitives
            } else {
               true
            }
         }
         .flatMap { field ->
            when {
               // Top-level fields
               field.type.isAssignableTo(type, considerTypeParameters, typeChecker) -> listOf(
                  FieldReference(
                     baseObject,
                     parentFields + field
                  )
               )

               field.type is ObjectType -> {
                  field.type.fieldReferencesAssignableTo(
                     type,
                     considerTypeParameters,
                     typeChecker,
                     baseObject,
                     parentFields = parentFields + field,
                     includePrimitives = includePrimitives
                  )
               }

               else -> emptyList()
            }
         }
   }

   @Deprecated("Use fieldReferencesAssignableTo instead", replaceWith = ReplaceWith("fieldReferencesAssignableTo"))
   fun fieldsWithType(typeName: QualifiedName): List<Field> {
      return this.fields.filter { applicableQualifiedNames(it.type).contains(typeName) }
   }

   @Deprecated("Use fieldReferencesAssignableTo instead", replaceWith = ReplaceWith("fieldReferencesAssignableTo"))
   fun applicableQualifiedNames(type: Type): List<QualifiedName> {
      return type.inheritsFrom.map { it.toQualifiedName() }.plus(type.toQualifiedName())
   }

   /**
    * Returns the path to every field under this type that [matches] accepts.
    *
    * The walk includes inherited fields, and goes into nested object types (named models and
    * inline types) and into the member type of collections.  For each field, [matches] is called
    * with the field's type, and then, if that didn't match and the field is a collection,
    * with the collection's member type.  The walk doesn't go any further into a field that matches.
    *
    * Each type is walked once per call.  If a type is reached again, the paths found under it the first
    * time are reused.  If a type is reached again while it's still being walked (a cycle), nothing
    * under it is added.
    */
   fun fieldPaths(matches: (field: Field, type: Type) -> Boolean): List<FieldReference> {
      return pathsUnderThisType(matches, mutableMapOf())
         .map { path -> FieldReference(this, path) }
   }

   private fun pathsUnderThisType(
      matches: (field: Field, type: Type) -> Boolean,
      typesWalked: MutableMap<Type, List<List<Field>>>
   ): List<List<Field>> {
      typesWalked[this]?.let { return it }
      // Record this type as being walked, so a cycle back to it adds nothing
      typesWalked[this] = emptyList()
      val paths = this.allFields.flatMap { field ->
         val fieldType = field.type
         val pathsUnderField = when {
            matches(field, fieldType) -> listOf(emptyList())
            fieldType is ObjectType -> fieldType.pathsUnderThisType(matches, typesWalked)
            fieldType is ArrayType -> {
               val memberType = fieldType.memberType
               when {
                  matches(field, memberType) -> listOf(emptyList())
                  memberType is ObjectType -> memberType.pathsUnderThisType(matches, typesWalked)
                  else -> emptyList()
               }
            }

            else -> emptyList()
         }
         pathsUnderField.map { listOf(field) + it }
      }
      typesWalked[this] = paths
      return paths
   }


   private val descendantLookupCache = ConcurrentHashMap<Type, List<String>>()

   /**
    * Returns the dot-separated paths to each field under this type whose type (or collection member type)
    * is assignable to [type].  Fields with primitive types are never returned.
    */
   fun getDescendantPathsOfType(type: Type): List<String> {
      return descendantLookupCache.getOrPut(type) {
         fieldPaths { _, fieldType -> fieldType.isAssignableTo(type) && fieldType !is PrimitiveType }
            .map { it.dottedPath }
      }
   }

   fun hasDescendantWithType(type: Type): Boolean {
      return getDescendantPathsOfType(type).isNotEmpty()
   }

   override val typeKind: TypeKind?
      get() = definition?.typeKind

}


interface AnnotationProvider {
   fun toAnnotation(): Annotation
}

fun Iterable<AnnotationProvider>.toAnnotations(): List<Annotation> {
   return this.map { it.toAnnotation() }
}

interface NameTypePair {
   // Relaxed to Nullable to support Parameters, which don't mandate names
   val name: String?
   val type: Type

}

data class Annotation(
   val name: String,
   val parameters: Map<String, Any?> = emptyMap(),
   val type: AnnotationType? = null
) : TaxiStatementGenerator, Named {
   constructor(type: AnnotationType, parameters: Map<String, Any?>) : this(type.qualifiedName, parameters, type)

   // For compatability.  Should probably migrate to using qualifiedName in
   // the constructor to be consistent.
   override val qualifiedName: String = name

   /**
    * Returns the "value" parameter (ie.,
    * the value of a single, unnamed parameter in the annotation, if it exists)
    */
   val defaultParameterValue: Any?
      get() = parameter("value")

   fun parameter(name: String): Any? {
      return parameters[name]
   }

   override fun asTaxi(): String {
      val parameterTaxi = parameters.map { (name, value) ->
         if (value != null) {
            "$name = ${value.quotedIfNecessary()}"
         } else {
            name
         }
      }.joinToString(", ")
      return if (parameterTaxi.isNotEmpty()) {
         """@$name($parameterTaxi)"""
      } else {
         """@$name"""
      }
   }
}

/**
 * A path to a specific attribute, which may be any arbitrary number
 * of fields dep
 */
data class FieldReference(
   val baseType: ObjectType,
   val path: List<Field>
) {
   /**
    * The field names on the path, separated by dots.  eg: `names.first`
    */
   val dottedPath: String
      get() = path.joinToString(".") { it.name }

   val description = "${baseType.toQualifiedName().typeName}." + dottedPath

   /**
    * The last field on the path - the one this reference points to.
    */
   val terminalField: Field
      get() = path.last()

   /**
    * True if any field on the path is a collection, so the path can lead to many values.
    */
   val crossesCollection: Boolean
      get() = path.any { it.type is ArrayType }

   /**
    * True if the last field on the path is declared optional (eg: `email: EmailAddress?`)
    */
   val terminalOptional: Boolean
      get() = terminalField.nullable
}

data class Field(
   override val name: String,
   override val type: Type,
   val nullable: Boolean = false,
   val modifiers: List<FieldModifier> = emptyList(),
   override val annotations: List<Annotation> = emptyList(),
   override val constraints: List<Constraint> = emptyList(),
   // TODO : Can we fold readCondition into accessor?
   // exploring with ConditionalAccessor
   val accessor: Accessor? = null,
   @Deprecated("use accessor instead")
   val readExpression: FieldSetExpression? = null,
   override val typeDoc: String? = null,
   // TODO : This feels wrong - what's the relationship between this and the
   //  defaults served by accessors?
   // These default values are set by field extensions.
   // Need to standardise.
//   val defaultValue: Any? = null,

   // populated for Anonymous field definitions used in views. Example:
   // orderId: Order::SentOrderId
   // For above, field name is 'orderId', field type is 'SentOrderId' and memberSource is 'Order'
   // it is set to null for all other cases.
   val memberSource: QualifiedName? = null,

   /**
    * A field projection is defined when there's an explicit projection
    * without an expression.
    * eg:
    * address : Address as { ... }
    *
    * Note that projections can also appear in an expression.
    * Therefore, the fieldProject is private.  To find the projection,
    * use the projection getter.
    */
   private val fieldProjection: FieldProjection? = null,


   /**
    * The format explicitly defined on a field.
    * Can be null (in which case formatting cascades up to the type)
    */
   val fieldFormat: FormatsAndZoneOffset? = null,


   // Defines types that should be used to limit the scope when
   // projecting this field in a query.
   // eg:
   //             findAll { Transaction[] } as {
   //               items : TransactionItem -> {     // <-----This thing.  Only use a TransactionItem to generate this field
   //                  sku : ProductSku
   //                  size : ProductSize
   //               }[]
   //            }[]
//   val projectionScopeTypes: List<Type> = emptyList(),
   override val compilationUnit: CompilationUnit,

   /**
    * Result-shaping options (limit, offset, orderBy, uniqueBy, cursor pagination)
    * declared against this field, when the field is a collection.
    * eg: `transactions : Transaction[](limit: 20, orderBy: TransactionDate desc)`
    * Empty for non-collection fields.
    */
   val collectionOptions: CollectionOptions = CollectionOptions.EMPTY,

   /**
    * The concept members or relationships this field is bound to with `satisfies`.
    * eg: `primary: EmailAddress satisfies Person::EmailAddress`
    */
   val memberBindings: List<MemberBinding> = emptyList()
) : Annotatable, Formattable, ConstraintTarget, Documented, NameTypePair, TokenDefinition {

   override val description: String = "field $name"

   // See above - a projection can come from one of two places.
   // Either explicitly on the field, or within an expression defined on the type
   val projection: FieldProjection?
      get() {
         return when {
            fieldProjection != null -> {
               require(accessor !is ProjectingExpression) { "Unexpected - both a fieldProjection and a ProjectionExpression were present. Understand this use case" }
               fieldProjection
            }

            accessor is ProjectingExpression -> accessor.projection
            else -> null
         }
      }


   override val formatAndZoneOffset: FormatsAndZoneOffset? =
      FormatsAndZoneOffset.merged(fieldFormat, type.formatAndZoneOffset)

   override val format: List<String>? = formatAndZoneOffset?.patterns ?: type.format
   override val offset: Int? = formatAndZoneOffset?.utcZoneOffsetInMinutes ?: type.offset

   // This needs to be stanrdardised with the defaultValue above, which comes from
   // extensions
//   val accessorDefault = if (accessor is LiteralExpression) accessor.literal.value else null

   /**
    * Returns EITHER the accessor default (declared
    * using 'by default(...)', or the
    * default value declared using an extension.
    * This is a workaround - we should remove one of those approaches.
    */
//   val default: Any?
//      get() {
//         return accessorDefault ?: defaultValue
//      }

   // For equality - don't compare on the type (as this can cause stackOverflow when the type is an Object type)
   private val typeName = type.qualifiedName
   private val equality =
      ImmutableEquality(
         this,
         Field::name,
         Field::typeName,
         Field::nullable,
         Field::annotations,
         Field::constraints,
         Field::memberBindings
      )

   override fun equals(other: Any?) = equality.isEqualTo(other)
   override fun hashCode(): Int = equality.hash()

   fun annotation(name: String): Annotation {
      return annotations.single { it.qualifiedName == name }
   }

   companion object {
      fun mergeInheritedFields(fields: List<Field>, inheritedFields: List<Field>): Map<String, Field> {
         // Prefer definitions in fields (overriding)
         // Putting fields after inheritedFields will override the value with the provided field (if present)
         return inheritedFields.associateBy { it.name } + fields.associateBy { it.name }
      }
   }

}


