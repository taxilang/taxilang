package lang.taxi.lsp.completion.engine.providers

import lang.taxi.TaxiParser
import lang.taxi.lsp.completion.engine.CompletionContext
import lang.taxi.lsp.completion.engine.CompletionRuleProvider
import org.antlr.v4.runtime.ParserRuleContext
import org.eclipse.lsp4j.CompletionItem

/**
 * Expression / accessor positions (`by <expr>`) return nothing. Once the expression grammar became
 * general-purpose atoms there is no specific node to key off until the block is complete, so there
 * is no useful expression completion to offer.
 *
 * Claiming these positions (rather than declining) stops the router's parent-walk from falling
 * through to a less-appropriate ancestor (e.g. the enclosing field-type node) and dumping the whole
 * type list into an expression slot.
 */
class ExpressionCompletionProvider : CompletionRuleProvider {
   override val attachmentPoints: List<Class<out ParserRuleContext>> = listOf(
      TaxiParser.ExpressionAtomContext::class.java,
      TaxiParser.ScalarAccessorExpressionContext::class.java,
   )

   override fun provide(context: CompletionContext, node: ParserRuleContext): List<CompletionItem> = emptyList()
}
