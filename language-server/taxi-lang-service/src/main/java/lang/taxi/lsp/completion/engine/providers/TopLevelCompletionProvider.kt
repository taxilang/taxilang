package lang.taxi.lsp.completion.engine.providers

import lang.taxi.TaxiParser
import lang.taxi.lsp.completion.TopLevelCompletions
import lang.taxi.lsp.completion.engine.CompletionContext
import lang.taxi.lsp.completion.engine.CompletionRuleProvider
import org.antlr.v4.runtime.ParserRuleContext
import org.eclipse.lsp4j.CompletionItem

/**
 * Offers the top-level language snippets (type / model / enum / service / ...) at document
 * top-level positions: an empty file, the line after a `namespace` declaration, and a blank line
 * between declarations. These all resolve to the document-body node itself.
 *
 * The provider only fires when the document-body node IS the caret's innermost node
 * ([CompletionContext.nodeAtCursor]). A caret deep inside a broken declaration can also make the
 * router walk up to the document body (e.g. a dangling comma in a query), but there the innermost
 * node is the broken declaration, not the document - offering top-level snippets there would be
 * wrong, so the provider declines.
 */
class TopLevelCompletionProvider : CompletionRuleProvider {
   override val attachmentPoints: List<Class<out ParserRuleContext>> = listOf(
      TaxiParser.SingleNamespaceDocumentContext::class.java,
      TaxiParser.MultiNamespaceDocumentContext::class.java,
   )

   override fun canProvideFor(context: CompletionContext, node: ParserRuleContext): Boolean =
      context.nodeAtCursor === node

   override fun provide(context: CompletionContext, node: ParserRuleContext): List<CompletionItem> =
      TopLevelCompletions.topLevelCompletionItems
}
