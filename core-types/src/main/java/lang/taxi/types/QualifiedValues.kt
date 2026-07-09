package lang.taxi.types

import lang.taxi.services.operations.constraints.QualifierAssignment

/**
 * Helpers for working with qualified values - types declared with 'qualified by'.
 *
 * A qualified value carries a fact alongside it. For example, a ProductName only
 * makes sense together with the language it is written in:
 *
 * ```
 * type ProductName inherits String qualified by Language
 * ```
 *
 * A type's *effective* qualifiers are the ones it still needs a value for: what it
 * declares (or inherits), minus anything a subtype has already resolved to a fixed
 * value in its inherits clause.
 *
 * ```
 * type ProductName inherits String qualified by Language       // effective: [Language]
 * type EnglishProductName inherits ProductName(Language = 'en') // effective: []  (resolved)
 * ```
 *
 * Subtypes may add qualifiers; they cannot drop an inherited one - they can only
 * resolve it by giving it a value.
 */

/**
 * The qualifiers declared directly on this type (not including inherited ones).
 */
val Type.declaredQualifiers: List<Type>
   get() = when (this) {
      is ObjectType -> definition?.qualifiedBy ?: emptyList()
      else -> emptyList()
   }

/**
 * The qualifiers that this type - or any of its supertypes - has already resolved
 * to a fixed value in an inherits clause, eg the `Language = 'en'` in
 * `type EnglishProductName inherits ProductName(Language = 'en')`.
 *
 * This walks the whole inheritance chain. For only the values resolved directly on
 * one type, see [ObjectTypeDefinition.resolvedQualifiers].
 */
val Type.resolvedQualifiers: List<QualifierAssignment>
   get() {
      val own = when (this) {
         is ObjectType -> definition?.resolvedQualifiers ?: emptyList()
         else -> emptyList()
      }
      val inherited = allInheritedTypes.flatMap { supertype ->
         (supertype as? ObjectType)?.definition?.resolvedQualifiers ?: emptyList()
      }
      return own + inherited
   }

/**
 * The qualifiers this type still needs a value for at usage sites: declared +
 * inherited, minus those already resolved in inheritance clauses. Deduplicated by
 * type name.
 */
val Type.effectiveQualifiers: List<Type>
   get() {
      val declared = declaredQualifiers
      val inherited = allInheritedTypes.flatMap { it.declaredQualifiers }
      if (declared.isEmpty() && inherited.isEmpty()) return emptyList()
      val resolvedQualifierNames = resolvedQualifiers.map { it.qualifierType.qualifiedName }.toSet()
      return (declared + inherited)
         .distinctBy { it.qualifiedName }
         .filter { it.qualifiedName !in resolvedQualifierNames }
   }

/**
 * True if values of this type are semantically incomplete without one or
 * more qualifier facts.
 */
val Type.isQualifiedValue: Boolean
   get() = effectiveQualifiers.isNotEmpty()
