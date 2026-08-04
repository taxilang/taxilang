package lang.taxi.lsp.completion

import lang.taxi.lsp.CompilationResult
import lang.taxi.types.AnnotationType
import lang.taxi.types.EnumType
import lang.taxi.types.QualifiedName
import lang.taxi.types.Type

/**
 * An abstraction for type completion.
 * Sometimes we're working off low-level primitives like
 * CompilationResult. Other times, we're working off high-level
 * abstractions like Orbital's Schema
 */
interface TypeRepository {
   fun getTypeNames(): List<Pair<QualifiedName, Type?>>
   fun getTypeName(text: String): QualifiedName?
   fun getEnumType(fullyQualifiedName: String): EnumType?
   fun annotation(annotationName: String): AnnotationType?
}

/**
 * A type repository based from compilation results.
 * Used in VSCode editor, where the set of types is constantly fluxing.
 */
class CompilationResultTypeRepository(
   private val lastCompilationResult: CompilationResult?,
   private val lastSuccessfulCompilationResult: CompilationResult?,
) : TypeRepository {
   init {

       if (lastSuccessfulCompilationResult != null && !lastSuccessfulCompilationResult.successful) {
         error("The type repository has been constructed incorrectly - the last successful compilation result has errors")
       }
   }
   override fun getTypeNames(): List<Pair<QualifiedName, Type?>> {
      val successfulDoc = lastSuccessfulCompilationResult?.document
      // Under partial compilation the current (still-erroring) document resolves types mid-edit, so
      // fall back to it when the last successful compilation does not know a name. This lets
      // enum-aware completions (getEnumTypes) work while a file is being typed.
      val currentDoc = lastCompilationResult?.document
      val lastSuccessfulCompilationTypeNames = lastSuccessfulCompilationResult?.compiler?.declaredTypeNames()
         ?: emptyList()
      val lastCompilationResultTypeNames = lastCompilationResult?.compiler?.declaredTypeNames() ?: emptyList()
      val typeNames = (lastCompilationResultTypeNames + lastSuccessfulCompilationTypeNames).distinct()

      return typeNames.map { name ->
         val fqn = name.fullyQualifiedName
         val resolved = successfulDoc?.takeIf { it.containsType(fqn) }?.type(fqn)
            ?: currentDoc?.takeIf { it.containsType(fqn) }?.type(fqn)
         name to resolved
      }
   }

   override fun getTypeName(text: String): QualifiedName? {
      return lastCompilationResult?.compiler?.declaredTypeNames()?.firstOrNull { it ->
         it.typeName == text || it.fullyQualifiedName == text
      }
   }

   override fun getEnumType(fullyQualifiedName: String): EnumType? {
      // Prefer the last successful compilation, but fall back to the current partially-compiled
      // document so enum values resolve while the file is mid-edit (e.g. an unterminated enum).
      return lastSuccessfulCompilationResult?.document?.takeIf { it.containsType(fullyQualifiedName) }
         ?.enumType(fullyQualifiedName)
         ?: lastCompilationResult?.document?.takeIf { it.containsType(fullyQualifiedName) }
            ?.enumType(fullyQualifiedName)
   }

   override fun annotation(annotationName: String): AnnotationType? {
      return lastSuccessfulCompilationResult?.document?.annotation(annotationName)
         ?: lastCompilationResult?.document?.annotation(annotationName)
   }

}
