package lang.taxi.lsp.completion.engine.providers

import lang.taxi.lsp.completion.TypeCompletionBuilder
import lang.taxi.lsp.completion.engine.CompletionContext
import lang.taxi.lsp.completion.engine.CompletionRuleProvider
import lang.taxi.types.PrimitiveType
import org.antlr.v4.runtime.ParserRuleContext
import org.eclipse.lsp4j.CompletionItem

/**
 * Completes type names inside an `import ...` statement.
 *
 * The caret here is already writing an import, so completions are the workspace's importable type
 * names WITHOUT the auto-import decorator (adding an `import` edit while the user is typing an import
 * would be wrong). Primitives are excluded - they are always in scope and are never imported.
 *
 * Claiming the position also stops the router walking up to [TypeAndFunctionCompletionProvider],
 * which would otherwise dump the full type + stdlib-function list (with auto-import edits) into the
 * import statement.
 */
class ImportStatementCompletionProvider(
   private val typeCompletionBuilder: TypeCompletionBuilder
) : CompletionRuleProvider {
   override val attachmentPoints: List<Class<out ParserRuleContext>> = DEFAULT_GENERIC_CONTEXT_CLASSES

   override fun canProvideFor(context: CompletionContext, node: ParserRuleContext): Boolean {
      // Annotation positions take precedence, so decline there.
      if (context.isInsideAnnotationParens(node)) return false
      return context.isInsideImportStatement(node)
   }

   override fun provide(context: CompletionContext, node: ParserRuleContext): List<CompletionItem> =
      typeCompletionBuilder.getTypes(context.typeRepository, decorators = emptyList()) { _, type ->
         type !is PrimitiveType
      }
}
