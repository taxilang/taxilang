package lang.taxi.lsp.completion.engine.providers

import lang.taxi.TaxiParser
import lang.taxi.lsp.completion.engine.CompletionContext
import lang.taxi.lsp.completion.engine.CompletionRuleProvider
import lang.taxi.lsp.completion.toMarkup
import org.antlr.v4.runtime.ParserRuleContext
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.CompletionItemKind
import org.eclipse.lsp4j.InsertTextFormat

/**
 * Offers the grammatically-viable query keywords at the two slots where a keyword - not a type - is
 * what is wanted:
 *
 *  - **Inside a query body** `query Q { <caret> }`: the query directives `find` / `stream` / `given`
 *    (ticket 4c). An empty/half-typed body does not parse into a query context, so this slot is
 *    detected by a source lookbehind ([CompletionContext.isQueryDirectiveBodySlot]); the generic
 *    type/function provider stands down here so the directives are offered on their own.
 *
 *  - **After a query body** `find { Foo } <caret>` (also after a projection or a mutation): the tail
 *    keywords `call` / `using` / `excluding` (ticket 4a). These grammar slots are optional and follow
 *    the query, so they are offered *alongside* whatever the type providers already show where a
 *    projection expression is still legal (augment, not replace); `call` is dropped once a mutation is
 *    present, and `using`/`excluding` once a `using`/`excluding` block is present.
 *
 * The caret's node in these states is a general identifier folded into the (optional) projection
 * expression, so the provider attaches to [TaxiParser.IdentifierContext] (where the type providers
 * also land, so its keywords merge with them) plus the query structural nodes it may otherwise reach.
 */
class QueryKeywordCompletionProvider : CompletionRuleProvider {
   override val attachmentPoints: List<Class<out ParserRuleContext>> = listOf(
      TaxiParser.IdentifierContext::class.java,
      TaxiParser.QueryInputExpressionGroupContext::class.java,
      TaxiParser.QueryOrMutationContext::class.java,
   )

   override fun canProvideFor(context: CompletionContext, node: ParserRuleContext): Boolean =
      context.isQueryDirectiveBodySlot() || context.enclosingQueryForPostBodySlot(node) != null

   override fun provide(context: CompletionContext, node: ParserRuleContext): List<CompletionItem> {
      if (context.isQueryDirectiveBodySlot()) {
         return queryDirectiveItems()
      }
      val qom = context.enclosingQueryForPostBodySlot(node) ?: return emptyList()
      val items = mutableListOf<CompletionItem>()
      if (qom.mutation() == null) {
         items += keyword("call", "call ", "Invoke a mutating service")
      }
      if (qom.serviceRestrictions() == null) {
         items += keyword("using", "using { $0 }", "Restrict the query to these services / operations")
         items += keyword("excluding", "excluding { $0 }", "Exclude these services / operations from the query")
      }
      return items
   }

   private fun queryDirectiveItems(): List<CompletionItem> = listOf(
      keyword("find", "find { $0 }", "Query for a single item, or a list of items"),
      keyword("stream", "stream { $0 }", "Query for a continuous stream of data"),
      keyword("given", "given { $0 }", "Provide facts as the starting point for a query"),
   )

   private fun keyword(label: String, insert: String, doc: String): CompletionItem =
      CompletionItem(label).apply {
         kind = CompletionItemKind.Keyword
         insertText = insert
         insertTextFormat = if (insert.contains("$0")) InsertTextFormat.Snippet else InsertTextFormat.PlainText
         detail = doc
         documentation = doc.toMarkup()
      }
}
