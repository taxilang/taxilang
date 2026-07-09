package lang.taxi.types

import lang.taxi.services.operations.constraints.QualifierAssignment

/**
 * Helpers for working with qualified values - types declared with
 * 'qualified by' (see design-notes/taxi-qualified-values.md).
 *
 * A type's *effective* qualifiers are those it declares, plus those declared
 * by its supertypes, minus any discharged in an inheritance clause:
 *
 * ```
 * type ProductName inherits String qualified by Language      // effective: [Language]
 * type EnglishProductName inherits ProductName(Language = 'en') // effective: []
 * ```
 *
 * Subtypes may add qualifiers; they cannot remove inherited ones (only
 * discharge them with a binding).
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
 * The qualifier discharges declared on this type and its supertypes.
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
 * The qualifiers this type requires at usage sites: declared + inherited,
 * minus those discharged in inheritance clauses. Deduplicated by type name.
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
