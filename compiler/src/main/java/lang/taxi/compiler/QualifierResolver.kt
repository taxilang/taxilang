package lang.taxi.compiler

import lang.taxi.CompilationError
import lang.taxi.TaxiParser.QualifiedByDeclarationContext
import lang.taxi.messages.Severity
import lang.taxi.services.operations.constraints.QualifierAssignment
import lang.taxi.types.ArrayType
import lang.taxi.types.Field
import lang.taxi.types.MapType
import lang.taxi.types.ObjectType
import lang.taxi.types.QualifierBinding
import lang.taxi.types.Type
import lang.taxi.types.effectiveQualifiers
import lang.taxi.types.resolvedQualifiers

/**
 * Works out where each qualifier of each qualified value in a model gets its
 * value from. A model describes stored data, so every qualifier must resolve to
 * something when the model compiles; if one cannot, that is a compile error.
 *
 * For each qualifier, resolution tries these sources in order:
 *
 *  1. An explicit assignment on the field:  name : ProductName(Language = 'en')
 *  2. Exactly one sibling field of the qualifier's type:
 *        model LocalisedName {
 *           language : Language      // supplies Language
 *           name : ProductName
 *        }
 *  3. The model's own 'qualified by' clause, which passes the requirement on to
 *     wherever the model is used.
 *  4. Nothing supplies it - compile error.
 *
 * Two things are errors even when a value could be found:
 *  - Ambiguity: two sibling fields of the qualifier's type, or a sibling that
 *    shadows a model-level qualifier. Add an explicit assignment to say which.
 *  - Re-assigning a qualifier that already resolves cleanly from a sibling or the
 *    model clause. If the tag is wrong, fix it at the source, not here.
 *
 * A model body is one flat scope: resolution never walks outward into an
 * enclosing model, and never inward across a nested model, map or service
 * boundary.
 */
class QualifierResolver(private val errors: MutableList<CompilationError>) {

   /**
    * Resolves bindings for every qualified leaf in a model body, returning
    * the fields with their [Field.qualifierBindings] populated.
    * Emits errors/warnings into the shared message stream.
    */
   fun resolveFieldBindings(
      typeName: String,
      fields: List<Field>,
      modelQualifiers: List<Type>,
      qualifiedByDeclaration: QualifiedByDeclarationContext?
   ): List<Field> {
      val consumedModelQualifiers = mutableSetOf<String>()
      val resolved = fields.map { field ->
         val bindings = resolveLeaf(typeName, field, fields, modelQualifiers, consumedModelQualifiers)
         if (bindings.isEmpty()) field else field.copy(qualifierBindings = bindings)
      }

      // A model may declare a qualifier before any field needs it (contract-first),
      // so a declared-but-unused model qualifier is a warning, not an error.
      if (qualifiedByDeclaration != null) {
         modelQualifiers
            .filter { it.qualifiedName !in consumedModelQualifiers }
            .forEach { unused ->
               errors.add(
                  CompilationError(
                     qualifiedByDeclaration.start,
                     "Qualifier ${unused.toQualifiedName().typeName} is declared on $typeName but is not required by any field",
                     severity = Severity.WARNING
                  )
               )
            }
      }
      return resolved
   }

   /**
    * The projection equivalent of [resolveFieldBindings], for the `as { ... }`
    * body of a query.
    *
    * A model describes stored data, so every qualifier must be resolved when the
    * model is compiled. A query projection is different: the data it reads arrives
    * at runtime already carrying its qualifier values, and the query engine uses
    * those values to pick the right variant. So a qualified field in a projection
    * with no compile-time resolution is legal - it resolves at runtime.
    *
    * Two things are still checked at compile time because they are provably wrong:
    *
    *  - Re-assigning a qualifier that already resolves from a single sibling field
    *    in the projection (same rule as a model) - see
    *    [errorWhenReassigningQualifierResolvedFromSibling].
    *  - Asking for a single value when the source provably holds two or more
    *    conflicting ones - see [errorWhenSourceHoldsConflictingVariants].
    */
   fun resolveProjectionFieldBindings(
      fields: List<Field>,
      sourceType: Type?
   ) {
      fields.forEach { field ->
         errorWhenReassigningQualifierResolvedFromSibling(field, fields)
         if (sourceType != null) {
            errorWhenSourceHoldsConflictingVariants(field, sourceType)
         }
      }
   }

   /**
    * Errors when a projection field assigns a qualifier that already resolves from
    * exactly one sibling field. Example: the projection has `language : Language`
    * and `name : ProductName(Language = 'en')` - `name` would take its Language from
    * `language`, so assigning it as well is contradictory.
    *
    * Only a clean single-sibling resolution makes the assignment illegal. If two or
    * more siblings could provide the value it is ambiguous, and an assignment is the
    * prescribed way to disambiguate, so it stays legal.
    */
   private fun errorWhenReassigningQualifierResolvedFromSibling(field: Field, allFields: List<Field>) {
      val leafType = leafType(field.type) ?: return
      val requiredQualifiers = leafType.effectiveQualifiers
      if (requiredQualifiers.isEmpty()) return
      val assignments = field.constraints.filterIsInstance<QualifierAssignment>()
         .associateBy { it.qualifierType.qualifiedName }
      requiredQualifiers.forEach { qualifier ->
         val assignment = assignments[qualifier.qualifiedName] ?: return@forEach
         val providers = allFields.filter { it.name != field.name && providesQualifier(it, qualifier) }
         if (providers.size == 1) {
            errors.add(
               CompilationError(
                  assignment,
                  "Qualifier ${qualifier.toQualifiedName().typeName} on field '${field.name}' already resolves from sibling field '${providers.single().name}'. Remove this assignment, or rename the sibling if it should not act as the qualifier."
               )
            )
         }
      }
   }

   /**
    * Catches projections that are provably ambiguous. Example: the source model has
    * `nameEn : ProductName(Language = 'en')` and `nameFr : ProductName(Language = 'fr')`,
    * and the projection asks for a single `name : ProductName` with no constraint -
    * there is no way to know which one is wanted, so this is a compile error
    * suggesting a constraint, a collection, or an expression.
    *
    * It only fires when the conflicting values are literals we can see at compile
    * time; anything dynamic (a value provided by a sibling field, or computed by an
    * expression) is left to the query engine.
    */
   private fun errorWhenSourceHoldsConflictingVariants(field: Field, sourceType: Type) {
      if (field.type is ArrayType) return
      val leafType = field.type
      val requiredQualifiers = leafType.effectiveQualifiers
      if (requiredQualifiers.isEmpty()) return
      // A constraint or assignment on the field already says which variant is wanted.
      if (field.constraints.isNotEmpty()) return

      val source = ArrayType.memberTypeIfArray(sourceType)
      requiredQualifiers.forEach { qualifier ->
         val literals = collectAssignedLiteralValues(source, leafType, qualifier, emptyMap(), mutableSetOf())
            .distinct()
         if (literals.size >= 2) {
            val targetName = leafType.toQualifiedName().typeName
            val qualifierName = qualifier.toQualifiedName().typeName
            errors.add(
               CompilationError(
                  field.compilationUnit,
                  "Ambiguous projection: '${field.name}' targets a single $targetName, but the source holds ${literals.size} values with different $qualifierName (${literals.joinToString(", ")}). " +
                     "Add a constraint ($targetName($qualifierName == ...)), use a collection ($targetName[]), or assign the value with an expression."
               )
            )
         }
      }
   }

   /**
    * The distinct literal values assigned to [qualifier] across every field of
    * [sourceType] (and nested models) whose type matches [targetType].
    *
    * These are the constants written in assignments - the `'en'` in `Language = 'en'`.
    * They can be strings, numbers or any other literal, so the values are typed as
    * Any rather than String. Only statically-known literals are collected: a value
    * supplied by a sibling field or computed by an expression is not knowable at
    * compile time and is left out, so the caller only ever sees provable variants.
    *
    * [qualifierValuesFromParent] carries the literal values an enclosing field
    * assigned at the model level (eg `details : Details(Language = 'en')`), which
    * supply the value a nested model asked for.
    */
   private fun collectAssignedLiteralValues(
      sourceType: Type,
      targetType: Type,
      qualifier: Type,
      qualifierValuesFromParent: Map<String, Any>,
      visited: MutableSet<String>
   ): List<Any> {
      val objectType = sourceType as? ObjectType ?: return emptyList()
      if (!visited.add(objectType.qualifiedName)) return emptyList()
      val results = mutableListOf<Any>()
      objectType.fields.forEach { field ->
         val fieldLeaf = ArrayType.memberTypeIfArray(field.type)
         when {
            isAssignableToTarget(fieldLeaf, targetType) ->
               literalForQualifier(field, qualifier, qualifierValuesFromParent)?.let { results.add(it) }

            fieldLeaf is ObjectType -> {
               // Recurse into a nested model. A model-level assignment on THIS field
               // supplies the value the nested model asked for, so its literals become
               // the parent values for the nested leaves.
               val nestedAssignments = field.qualifierBindings
                  .filterIsInstance<QualifierBinding.ExplicitAssignment>()
                  .mapNotNull { binding -> literalOf(binding.assignment)?.let { binding.qualifierType.qualifiedName to it } }
                  .toMap()
               results.addAll(collectAssignedLiteralValues(fieldLeaf, targetType, qualifier, nestedAssignments, visited))
            }
         }
      }
      visited.remove(objectType.qualifiedName)
      return results
   }

   /**
    * The literal value assigned to [qualifier] on [field], or null if it is not a
    * compile-time constant (eg it comes from a sibling field or an expression).
    */
   private fun literalForQualifier(field: Field, qualifier: Type, qualifierValuesFromParent: Map<String, Any>): Any? {
      val binding = field.qualifierBindings.firstOrNull { it.qualifierType.qualifiedName == qualifier.qualifiedName }
      return when (binding) {
         is QualifierBinding.ExplicitAssignment -> literalOf(binding.assignment)
         is QualifierBinding.InheritedResolution -> literalOf(binding.assignment)
         // The value the enclosing field assigned supplies this re-declared qualifier.
         is QualifierBinding.ModelObligation -> qualifierValuesFromParent[qualifier.qualifiedName]
         // SiblingProvider (data-driven) or no binding -> not a static literal.
         else -> null
      }
   }

   private fun literalOf(assignment: QualifierAssignment): Any? =
      (assignment.expression as? lang.taxi.expressions.LiteralExpression)?.value

   private fun isAssignableToTarget(sourceLeaf: Type, targetType: Type): Boolean =
      sourceLeaf.qualifiedName == targetType.qualifiedName ||
         sourceLeaf.allInheritedTypes.any { it.qualifiedName == targetType.qualifiedName }

   private fun resolveLeaf(
      typeName: String,
      field: Field,
      allFields: List<Field>,
      modelQualifiers: List<Type>,
      consumedModelQualifiers: MutableSet<String>
   ): List<QualifierBinding> {
      // A map field resolves its value's qualifiers from the map's key name and
      // value constraints, not from sibling or model scoping - a map entry is not a
      // scope. Resolve them separately.
      mapTypeOf(field.type)?.let { mapType ->
         return resolveMapBindings(field, mapType)
      }
      val leafType = leafType(field.type) ?: return emptyList()
      val requiredQualifiers = leafType.effectiveQualifiers
      // Deduplicate by qualifier type - diamond inheritance can surface the same
      // resolved qualifier through more than one path.
      val inheritedResolutions = leafType.resolvedQualifiers.distinctBy { it.qualifierType.qualifiedName }
      if (requiredQualifiers.isEmpty() && inheritedResolutions.isEmpty()) {
         return emptyList()
      }

      val assignments = field.constraints.filterIsInstance<QualifierAssignment>()
         .associateBy { it.qualifierType.qualifiedName }

      val bindings = mutableListOf<QualifierBinding>()

      // Qualifiers already resolved to a fixed value in the type hierarchy carry
      // that value with them - materialize it so downstream consumers see the fact.
      inheritedResolutions.forEach { assignment ->
         bindings.add(QualifierBinding.InheritedResolution(assignment))
      }

      requiredQualifiers.forEach { qualifier ->
         val qualifierName = qualifier.toQualifiedName().typeName
         val assignment = assignments[qualifier.qualifiedName]
         val providers = allFields.filter { candidate ->
            candidate.name != field.name && providesQualifier(candidate, qualifier)
         }
         val modelDeclaresQualifier = modelQualifiers.any { it.qualifiedName == qualifier.qualifiedName }

         // A model-level qualifier is 'used' the moment some field requires that
         // qualifier type - whether it ultimately binds via the model clause, is
         // shadowed, or is explicitly re-assigned. Mark it consumed here so those
         // conflict states don't also trip a spurious 'declared but unused' warning.
         if (modelDeclaresQualifier) {
            consumedModelQualifiers.add(qualifier.qualifiedName)
         }

         // 'Resolves cleanly' without an assignment: exactly one source binds.
         // (Ambiguity and shadowing are conflict states - an assignment is the
         // prescribed fix there, so it stays legal.)
         val resolvesFromSibling = providers.size == 1 && !modelDeclaresQualifier
         val resolvesFromModel = providers.isEmpty() && modelDeclaresQualifier

         when {
            assignment != null -> {
               if (resolvesFromSibling || resolvesFromModel) {
                  val message = if (resolvesFromSibling) {
                     "Qualifier $qualifierName on field '${field.name}' already resolves from sibling field '${providers.single().name}'. Remove this assignment, or rename the sibling if it should not act as the qualifier."
                  } else {
                     "Qualifier $qualifierName on field '${field.name}' already resolves from the model's 'qualified by $qualifierName' clause. Remove this assignment."
                  }
                  errors.add(CompilationError(assignment, message))
               } else {
                  bindings.add(QualifierBinding.ExplicitAssignment(assignment))
               }
            }

            providers.size == 1 && !modelDeclaresQualifier -> {
               bindings.add(QualifierBinding.SiblingProvider(qualifier, providers.single().name))
            }

            providers.isEmpty() && modelDeclaresQualifier -> {
               bindings.add(QualifierBinding.ModelObligation(qualifier))
            }

            providers.size > 1 -> {
               errors.add(
                  CompilationError(
                     field.compilationUnit,
                     "Qualifier $qualifierName on field '${field.name}' is ambiguous: fields ${providers.joinToString(", ") { "'${it.name}'" }} all provide $qualifierName. Add an explicit assignment (eg: ${leafType.toQualifiedName().typeName}($qualifierName = ...)) to say which one to use."
                  )
               )
            }

            providers.size == 1 && modelDeclaresQualifier -> {
               errors.add(
                  CompilationError(
                     field.compilationUnit,
                     "Qualifier $qualifierName on field '${field.name}' is declared on $typeName ('qualified by $qualifierName'), but sibling field '${providers.single().name}' also provides it. Add an explicit assignment to say which one to use."
                  )
               )
            }

            else -> {
               errors.add(
                  CompilationError(
                     field.compilationUnit,
                     "Field '${field.name}' needs a value for qualifier $qualifierName, but nothing provides one. Declare 'qualified by $qualifierName' on $typeName, or add an explicit assignment (eg: ${leafType.toQualifiedName().typeName}($qualifierName = ...))."
                  )
               )
            }
         }
      }
      return bindings.toList()
   }

   /**
    * The type whose qualifiers this field must resolve. Constraint blocks on
    * collections apply to the members. Map fields are handled separately by
    * [resolveMapBindings] - a map entry is not a scope, so its value's qualifiers
    * come only from the key name and value constraints.
    */
   private fun leafType(type: Type): Type? {
      return when (type) {
         is ArrayType -> leafType(type.memberType)
         is MapType -> null
         else -> type
      }
   }

   /**
    * The [MapType] this field ultimately holds (unwrapping array wrappers), or
    * null if the field is not a map. eg: `Map<..>`, `Map<..>[]`.
    */
   private fun mapTypeOf(type: Type): MapType? {
      return when (type) {
         is ArrayType -> mapTypeOf(type.memberType)
         is MapType -> type
         else -> null
      }
   }

   /**
    * Resolves the qualifiers of a map's value type from the map's value
    * constraints. Unlike a model body, there is no sibling or model-clause fallback
    * across the map boundary: each value qualifier must be assigned in the value
    * constraint block, or it is an error. Recurses through nested maps
    * (`Map<K, Map<K2, V>>`) and array-wrapped values.
    */
   private fun resolveMapBindings(field: Field, mapType: MapType): List<QualifierBinding> {
      val bindings = mutableListOf<QualifierBinding>()
      collectMapBindings(field, mapType, bindings)
      return bindings
   }

   private fun collectMapBindings(field: Field, mapType: MapType, bindings: MutableList<QualifierBinding>) {
      // Nested map: the value to resolve lives on the innermost value.
      mapTypeOf(mapType.valueType)?.let { nestedMap ->
         collectMapBindings(field, nestedMap, bindings)
         return
      }

      val valueLeaf = ArrayType.memberTypeIfArray(mapType.valueType)
      val requiredQualifiers = valueLeaf.effectiveQualifiers
      val inheritedResolutions = valueLeaf.resolvedQualifiers.distinctBy { it.qualifierType.qualifiedName }
      inheritedResolutions.forEach { assignment ->
         bindings.add(QualifierBinding.InheritedResolution(assignment))
      }
      if (requiredQualifiers.isEmpty()) {
         return
      }

      val assignments = mapType.valueConstraints.filterIsInstance<QualifierAssignment>()
         .associateBy { it.qualifierType.qualifiedName }

      requiredQualifiers.forEach { qualifier ->
         val qualifierName = qualifier.toQualifiedName().typeName
         val assignment = assignments[qualifier.qualifiedName]
         if (assignment != null) {
            bindings.add(QualifierBinding.ExplicitAssignment(assignment))
         } else {
            val valueName = valueLeaf.toQualifiedName().typeName
            val keyName = mapType.keyType.toQualifiedName().typeName
            errors.add(
               CompilationError(
                  field.compilationUnit,
                  "The map's value type $valueName needs a value for qualifier $qualifierName. Give the map's key a name and assign it (eg: Map<lang: $keyName, $valueName($qualifierName = lang)>), or assign a fixed value."
               )
            )
         }
      }
   }

   private fun providesQualifier(candidate: Field, qualifier: Type): Boolean {
      val candidateType = candidate.type
      if (candidateType is ArrayType || candidateType is MapType) {
         // A collection of values is not a single fact
         return false
      }
      return candidateType.qualifiedName == qualifier.qualifiedName ||
         candidateType.allInheritedTypes.any { it.qualifiedName == qualifier.qualifiedName }
   }
}
