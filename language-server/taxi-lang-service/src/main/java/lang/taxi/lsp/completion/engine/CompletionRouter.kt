package lang.taxi.lsp.completion.engine

import lang.taxi.lsp.completion.TopLevelCompletions
import lang.taxi.lsp.completion.isIncompleteFieldDefinition
import lang.taxi.lsp.completion.normalizedUriPath
import lang.taxi.utils.log
import org.antlr.v4.runtime.ParserRuleContext
import org.eclipse.lsp4j.CompletionItem

/**
 * Routes a completion request to the registered providers.
 *
 * Algorithm ("innermost node, walk up"):
 *  1. Start at [CompletionContext.nodeAtCursor] (the innermost parser-rule node).
 *  2. Walk up the `parent` chain. At the first node whose class has at least one provider whose
 *     [CompletionRuleProvider.canProvideFor] accepts, collect the merged output of every accepting
 *     provider attached to that node and stop.
 *  3. If the walk reaches the root without any provider accepting, return empty.
 *  4. Only when there is no node at the cursor at all ([CompletionContext.nodeAtCursor] is null) do
 *     we run the [noContextFallback].
 *
 * Every accepting provider at the winning node contributes (rather than strict first-provider-wins),
 * so their outputs are merged - e.g. at an enum constant the `synonym of` prompt is merged with the
 * type list.
 *
 * Every provider call is wrapped in catch-and-log: one buggy provider degrades to "no completions
 * for this keystroke" rather than a failed request or a dead session.
 */
class CompletionRouter(
   private val registry: CompletionProviderRegistry,
   private val noContextFallback: NoContextCompletionFallback,
) {
   fun complete(context: CompletionContext): List<CompletionItem> {
      var node: ParserRuleContext? = context.nodeAtCursor
         ?: return safely("no-context fallback") { noContextFallback.provide(context) } ?: emptyList()

      while (node != null) {
         if (node in context.visited) {
            node = node.parent as? ParserRuleContext
            continue
         }
         context.visited += node

         val accepting = registry.providersFor(node).filter { provider ->
            safely("canProvideFor(${provider.javaClass.simpleName})") { provider.canProvideFor(context, node!!) } ?: false
         }
         if (accepting.isNotEmpty()) {
            val currentNode = node
            return accepting.flatMap { provider ->
               safely("provide(${provider.javaClass.simpleName})") { provider.provide(context, currentNode) } ?: emptyList()
            }
         }
         node = node.parent as? ParserRuleContext
      }
      return emptyList()
   }

   private fun <T> safely(what: String, block: () -> T): T? =
      try {
         block()
      } catch (e: Exception) {
         log().error("Completion provider step '$what' failed - degrading to empty for this request", e)
         null
      }
}

/**
 * The fallback used when the caret resolves to no parser node at all:
 *  - if the nearest raw token is an incomplete field definition (a dangling `:` under a type body),
 *    offer the type list;
 *  - otherwise offer the top-level language snippets (type / model / enum / service / ...).
 */
class NoContextCompletionFallback(
   private val typeCompletionBuilder: lang.taxi.lsp.completion.TypeCompletionBuilder
) {
   fun provide(context: CompletionContext): List<CompletionItem> {
      val compilationResult = context.compilationResult
      val lookupResult = compilationResult.compiler.getNearestToken(
         context.position.line,
         context.position.character,
         context.params.textDocument.normalizedUriPath()
      )
      return if (isIncompleteFieldDefinition(lookupResult)) {
         val typeRepository = lang.taxi.lsp.completion.CompilationResultTypeRepository(compilationResult, compilationResult)
         typeCompletionBuilder.getTypes(typeRepository, listOf(context.importDecorator))
      } else {
         TopLevelCompletions.topLevelCompletionItems
      }
   }
}
