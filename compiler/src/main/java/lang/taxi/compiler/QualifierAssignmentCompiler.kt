package lang.taxi.compiler

import arrow.core.Either
import arrow.core.getOrElse
import arrow.core.left
import arrow.core.right
import lang.taxi.CompilationError
import lang.taxi.TaxiParser.QualifierAssignmentContext
import lang.taxi.services.operations.constraints.QualifierAssignment
import lang.taxi.toCompilationUnits
import lang.taxi.types.ArrayType
import lang.taxi.types.Type
import lang.taxi.types.effectiveQualifiers

/**
 * Compiles qualifier assignment entries in a constraint block - eg the
 * `Language = 'en'` in `ProductName(Language = 'en')` - into
 * [QualifierAssignment] constraints.
 *
 * Validates that:
 *  - the qualifier type resolves
 *  - the constrained type actually declares (or inherits) that qualifier
 *  - each qualifier is assigned at most once per block
 *  - the RHS expression is assignable to the qualifier type
 *
 * Whether an assignment is *legal* at this position (ie the qualifier isn't
 * already resolvable from scope - design §4.1) is checked by the resolution
 * pass, not here.
 */
class QualifierAssignmentCompiler(private val expressionCompiler: ExpressionCompiler) {

   fun compile(
      assignments: List<QualifierAssignmentContext>,
      constrainedType: Type
   ): Either<List<CompilationError>, List<QualifierAssignment>> {
      if (assignments.isEmpty()) {
         return emptyList<QualifierAssignment>().right()
      }
      // Constraint blocks on collections apply to the members - eg:
      // names : ProductName[](Language = 'en')
      val targetType = if (constrainedType is ArrayType) constrainedType.memberType else constrainedType
      val availableQualifiers = targetType.effectiveQualifiers

      val errors = mutableListOf<CompilationError>()
      val compiled = mutableListOf<QualifierAssignment>()
      val assignedQualifiers = mutableSetOf<String>()

      assignments.forEach { assignmentCtx ->
         val qualifierType = expressionCompiler.resolveTypeReference(assignmentCtx.typeReference())
            .getOrElse {
               errors.addAll(it)
               return@forEach
            }
         val declaredQualifier =
            availableQualifiers.firstOrNull { it.qualifiedName == qualifierType.qualifiedName }
         if (declaredQualifier == null) {
            val message = if (availableQualifiers.isEmpty()) {
               "Cannot assign a value for ${qualifierType.toQualifiedName().typeName} here: ${targetType.toQualifiedName().typeName} is not a qualified type (it does not declare or inherit a 'qualified by' clause)"
            } else {
               "${targetType.toQualifiedName().typeName} is not qualified by ${qualifierType.toQualifiedName().typeName}. Its qualifiers are: ${availableQualifiers.joinToString(", ") { it.toQualifiedName().typeName }}"
            }
            errors.add(CompilationError(assignmentCtx.start, message))
            return@forEach
         }
         if (!assignedQualifiers.add(declaredQualifier.qualifiedName)) {
            errors.add(
               CompilationError(
                  assignmentCtx.start,
                  "Duplicate assignment for qualifier ${declaredQualifier.toQualifiedName().typeName}. A qualifier may be assigned at most once per block"
               )
            )
            return@forEach
         }
         expressionCompiler.compile(assignmentCtx.expressionGroup(), targetType = declaredQualifier)
            .map { expression ->
               compiled.add(QualifierAssignment(declaredQualifier, expression, assignmentCtx.toCompilationUnits()))
            }
            .mapLeft { errors.addAll(it) }
      }

      return if (errors.isNotEmpty()) errors.left() else compiled.toList().right()
   }
}
