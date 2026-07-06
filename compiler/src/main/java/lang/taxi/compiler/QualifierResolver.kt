package lang.taxi.compiler

import lang.taxi.CompilationError
import lang.taxi.TaxiParser.QualifiedByDeclarationContext
import lang.taxi.messages.Severity
import lang.taxi.services.operations.constraints.QualifierAssignment
import lang.taxi.types.ArrayType
import lang.taxi.types.Field
import lang.taxi.types.MapType
import lang.taxi.types.QualifierBinding
import lang.taxi.types.Type
import lang.taxi.types.effectiveQualifiers
import lang.taxi.types.qualifierDischarges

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

   private fun resolveLeaf(
      typeName: String,
      field: Field,
      allFields: List<Field>,
      modelQualifiers: List<Type>,
      consumedModelQualifiers: MutableSet<String>
   ): List<QualifierBinding> {
      val leafType = leafType(field.type) ?: return emptyList()
      val requiredQualifiers = leafType.effectiveQualifiers
      // Deduplicate discharges by qualifier type - diamond inheritance can
      // surface the same discharge through more than one path.
      val discharges = leafType.qualifierDischarges.distinctBy { it.qualifierType.qualifiedName }
      if (requiredQualifiers.isEmpty() && discharges.isEmpty()) {
         return emptyList()
      }

      val assignments = field.constraints.filterIsInstance<QualifierAssignment>()
         .associateBy { it.qualifierType.qualifiedName }

      val bindings = mutableListOf<QualifierBinding>()

      // Qualifiers already discharged in the type hierarchy carry their
      // binding with them - materialize it so downstream consumers see the fact.
      discharges.forEach { discharge ->
         bindings.add(QualifierBinding.InheritedDischarge(discharge))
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
    * collections apply to members. Map values are handled by the binder
    * machinery (§3.2), not sibling scoping - a map entry is not an implicit scope.
    *
    * TODO(Phase 4): Map-typed fields are excluded from this pass entirely - the
    * binder machinery that discharges a qualifier on a map value (eg:
    * `Map<Language, ProductName(Language = key)>`) lands in Phase 4. Until then a
    * bare `Map<Language, ProductName>` with an undischarged qualifier is left
    * unresolved here (no error, no binding) rather than being wrongly rejected.
    */
   private fun leafType(type: Type): Type? {
      return when (type) {
         is ArrayType -> leafType(type.memberType)
         is MapType -> null
         else -> type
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
