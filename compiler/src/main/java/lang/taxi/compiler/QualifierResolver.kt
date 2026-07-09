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
 * The qualifier resolution pass (design-notes/taxi-qualified-values.md §3).
 *
 * For each qualifier of each qualified leaf in a model body, resolution
 * proceeds through ordered tiers, and exactly one binding must result:
 *
 *  1. An explicit assignment on the field: ProductName(Language = 'en')
 *  2. Exactly one in-scope sibling provider: a field in the same body whose
 *     type is (or inherits from) the qualifier type
 *  3. A matching 'qualified by' on the enclosing model - the obligation is
 *     re-raised to the model's usage sites
 *  4. Nothing resolvable - compile error
 *
 * Ambiguity is an error: two candidate siblings, or a model-level qualifier
 * shadowed by an in-scope provider, both demand an explicit assignment.
 * Re-assigning an already-resolved qualifier is likewise an error -
 * relabeling tagged data is a source-schema fix, not a query-time patch.
 *
 * Resolution is local or explicit (§3.1): a model body is one flat scope.
 * There is no outward walk through enclosing structures.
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

      // Declared-but-unused model qualifiers are a warning, not an error -
      // this permits contract-first declaration (§2.2)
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
    * Resolution for anonymous projection bodies (design §5), eg the `as { ... }`
    * of a query. This differs from a model body: a projection resolves residual
    * qualifiers via runtime discovery (qualifiers ride as facts on values - §5.4,
    * §6), so tier-4 'nothing resolvable' is *not* an error here, and undischarged
    * qualified leaves are legal. Two compile-time checks still apply:
    *
    *  - tier-1 legality: re-assigning a qualifier that cleanly resolves from a
    *    sibling in the same projection body (same rule as models).
    *  - §5.2 static multi-variant: a singular, unconstrained, assignment-free
    *    qualified target whose (array-unwrapped) source statically holds ≥2 leaves
    *    binding the same qualifier to distinct literal values.
    *
    * Sibling *ambiguity* inside the projection body is deliberately left to
    * runtime (the design accepts this - §5.2); we do not build machinery for it.
    */
   fun resolveProjectionFieldBindings(
      fields: List<Field>,
      sourceType: Type?
   ) {
      fields.forEach { field ->
         checkProjectionReAssignment(field, fields)
         if (sourceType != null) {
            checkStaticMultiVariant(field, sourceType)
         }
      }
   }

   private fun checkProjectionReAssignment(field: Field, allFields: List<Field>) {
      val leafType = leafType(field.type) ?: return
      val requiredQualifiers = leafType.effectiveQualifiers
      if (requiredQualifiers.isEmpty()) return
      val assignments = field.constraints.filterIsInstance<QualifierAssignment>()
         .associateBy { it.qualifierType.qualifiedName }
      requiredQualifiers.forEach { qualifier ->
         val assignment = assignments[qualifier.qualifiedName] ?: return@forEach
         val providers = allFields.filter { it.name != field.name && providesQualifier(it, qualifier) }
         // Only a *clean* single-sibling resolution makes the assignment illegal.
         // Ambiguity (2+ siblings) is left to runtime, and an assignment is the
         // prescribed fix there, so it stays legal.
         if (providers.size == 1) {
            errors.add(
               CompilationError(
                  assignment,
                  "Qualifier ${qualifier.toQualifiedName().typeName} on field '${field.name}' already resolves from sibling field '${providers.single().name}'. Re-assigning a resolved qualifier is not permitted - relabeling tagged data is a source-schema fix"
               )
            )
         }
      }
   }

   /**
    * §5.2 static multi-variant check (conservative, compile-time only). Fires only
    * when we can *prove* the singular target is non-deterministic: the source tree
    * statically shows ≥2 distinct literal bindings for the target's qualifier.
    * Anything uncertain (sibling-discriminated variants, non-literal expressions)
    * compiles - runtime handles it. Collection and constrained targets never fire.
    */
   private fun checkStaticMultiVariant(field: Field, sourceType: Type) {
      if (field.type is ArrayType) return
      val leafType = field.type
      val requiredQualifiers = leafType.effectiveQualifiers
      if (requiredQualifiers.isEmpty()) return
      // A constraint or assignment on the field disambiguates it.
      if (field.constraints.isNotEmpty()) return

      val source = ArrayType.memberTypeIfArray(sourceType)
      requiredQualifiers.forEach { qualifier ->
         val literals = collectStaticQualifierLiterals(source, leafType, qualifier, emptyMap(), mutableSetOf())
            .distinct()
         if (literals.size >= 2) {
            val targetName = leafType.toQualifiedName().typeName
            val qualifierName = qualifier.toQualifiedName().typeName
            errors.add(
               CompilationError(
                  field.compilationUnit,
                  "Ambiguous projection: '${field.name}' targets a single $targetName, but the source statically holds ${literals.size} variants with distinct $qualifierName values (${literals.joinToString(", ")}). " +
                     "Add a constraint ($targetName($qualifierName == ...)), use a collection target ($targetName[]), or an explicit expression (design §5.2)"
               )
            )
         }
      }
   }

   /**
    * Distinct static literal values bound to [qualifier] across every leaf in
    * [sourceType] assignable to [targetType]. [qualifierValuesFromParent] carries the
    * qualifier->literal bindings supplied by an enclosing field's model-level
    * assignment (which discharges a nested model's re-raised obligation). Only
    * statically-known literals are collected; sibling-provided or expression-bound
    * qualifiers are omitted, so the caller only ever sees provable variants.
    */
   private fun collectStaticQualifierLiterals(
      sourceType: Type,
      targetType: Type,
      qualifier: Type,
      qualifierValuesFromParent: Map<String, Any?>,
      visited: MutableSet<String>
   ): List<Any?> {
      val objectType = sourceType as? ObjectType ?: return emptyList()
      if (!visited.add(objectType.qualifiedName)) return emptyList()
      val results = mutableListOf<Any?>()
      objectType.fields.forEach { field ->
         val fieldLeaf = ArrayType.memberTypeIfArray(field.type)
         when {
            isAssignableToTarget(fieldLeaf, targetType) ->
               literalForQualifier(field, qualifier, qualifierValuesFromParent)?.let { results.add(it) }

            fieldLeaf is ObjectType -> {
               // Recurse into a nested model. A field-level assignment on THIS
               // field discharges the nested model's re-raised obligation, so its
               // literals become the discharge context for the nested leaves.
               val nestedAssignments = field.qualifierBindings
                  .filterIsInstance<QualifierBinding.ExplicitAssignment>()
                  .mapNotNull { binding -> literalOf(binding.assignment)?.let { binding.qualifierType.qualifiedName to it } }
                  .toMap()
               results.addAll(collectStaticQualifierLiterals(fieldLeaf, targetType, qualifier, nestedAssignments, visited))
            }
         }
      }
      visited.remove(objectType.qualifiedName)
      return results
   }

   /** The static literal bound to [qualifier] on [field], or null if not statically known. */
   private fun literalForQualifier(field: Field, qualifier: Type, qualifierValuesFromParent: Map<String, Any?>): Any? {
      val binding = field.qualifierBindings.firstOrNull { it.qualifierType.qualifiedName == qualifier.qualifiedName }
      return when (binding) {
         is QualifierBinding.ExplicitAssignment -> literalOf(binding.assignment)
         is QualifierBinding.InheritedResolution -> literalOf(binding.assignment)
         // A re-raised obligation is discharged by the enclosing field's assignment.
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
      // Map-typed fields discharge their value's qualifiers via the key binder
      // machinery (§3.2), not sibling/model scoping - a map entry is not an
      // implicit scope. Resolve them from the map's compiled value constraints.
      mapTypeOf(field.type)?.let { mapType ->
         return resolveMapBindings(field, mapType)
      }
      val leafType = leafType(field.type) ?: return emptyList()
      val requiredQualifiers = leafType.effectiveQualifiers
      // Deduplicate discharges by qualifier type - diamond inheritance can
      // surface the same discharge through more than one path.
      val inheritedResolutions = leafType.resolvedQualifiers.distinctBy { it.qualifierType.qualifiedName }
      if (requiredQualifiers.isEmpty() && inheritedResolutions.isEmpty()) {
         return emptyList()
      }

      val assignments = field.constraints.filterIsInstance<QualifierAssignment>()
         .associateBy { it.qualifierType.qualifiedName }

      val bindings = mutableListOf<QualifierBinding>()

      // Qualifiers already discharged in the type hierarchy carry their
      // binding with them - materialize it so downstream consumers see the fact.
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
         // qualifier type - whether it ultimately binds via the obligation, is
         // shadowed, or is explicitly re-bound. Mark it consumed here so those
         // conflict states don't also trip a spurious 'declared but unused' warning.
         if (modelDeclaresQualifier) {
            consumedModelQualifiers.add(qualifier.qualifiedName)
         }

         // 'Cleanly resolvable' without an assignment: exactly one tier binds.
         // (Ambiguity and shadowing are conflict states - an assignment is the
         // prescribed fix there, so it stays legal.)
         val resolvesFromSibling = providers.size == 1 && !modelDeclaresQualifier
         val resolvesFromModel = providers.isEmpty() && modelDeclaresQualifier

         when {
            assignment != null -> {
               if (resolvesFromSibling || resolvesFromModel) {
                  val source = if (resolvesFromSibling) {
                     "sibling field '${providers.single().name}'"
                  } else {
                     "the model's 'qualified by $qualifierName' clause"
                  }
                  errors.add(
                     CompilationError(
                        assignment,
                        "Qualifier $qualifierName on field '${field.name}' already resolves from $source. Re-assigning a resolved qualifier is not permitted - relabeling tagged data is a source-schema fix"
                     )
                  )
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
                     "Ambiguous providers for qualifier $qualifierName on field '${field.name}': fields ${providers.joinToString(", ") { "'${it.name}'" }} all provide $qualifierName. Add an explicit assignment (eg: ${leafType.toQualifiedName().typeName}($qualifierName = ...)) to disambiguate"
                  )
               )
            }

            providers.size == 1 && modelDeclaresQualifier -> {
               errors.add(
                  CompilationError(
                     field.compilationUnit,
                     "Qualifier $qualifierName on field '${field.name}' is declared on $typeName ('qualified by $qualifierName') but is shadowed by sibling field '${providers.single().name}'. Silent shadowing of an external parameter is not permitted - add an explicit assignment"
                  )
               )
            }

            else -> {
               errors.add(
                  CompilationError(
                     field.compilationUnit,
                     "No resolvable qualifier $qualifierName for field '${field.name}'. Declare 'qualified by $qualifierName' on $typeName, or add an explicit assignment (eg: ${leafType.toQualifiedName().typeName}($qualifierName = ...))"
                  )
               )
            }
         }
      }
      return bindings.toList()
   }

   /**
    * The type whose qualifiers this field must discharge. Constraint blocks on
    * collections apply to members. Map-typed fields are routed to
    * [resolveMapBindings] before this is called - a map entry is not an implicit
    * scope (§3.2), so its value's qualifiers bind only via the key binder.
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
    * Binds the qualifiers of a map's value type from the map's compiled value
    * constraints (§3.2). Unlike model-body leaves, there is no sibling or
    * model-obligation tier through the map boundary: each value qualifier must be
    * discharged by an explicit assignment in the value constraint block, or it is
    * an error. Recurses through nested maps (`Map<K, Map<K2, V>>`) and map values
    * wrapped in arrays.
    */
   private fun resolveMapBindings(field: Field, mapType: MapType): List<QualifierBinding> {
      val bindings = mutableListOf<QualifierBinding>()
      collectMapBindings(field, mapType, bindings)
      return bindings
   }

   private fun collectMapBindings(field: Field, mapType: MapType, bindings: MutableList<QualifierBinding>) {
      // Nested map: the obligation lives on the innermost value.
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
            errors.add(
               CompilationError(
                  field.compilationUnit,
                  "No resolvable qualifier $qualifierName for the value of map field '${field.name}'. A map entry is not an implicit scope - bind it via the key binder (eg: ${valueLeaf.toQualifiedName().typeName}($qualifierName = key))"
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
