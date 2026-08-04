package lang.taxi.lsp.completion.engine

import org.antlr.v4.runtime.ParserRuleContext
import org.eclipse.lsp4j.CompletionItem

/**
 * A provider contributes completion items for one or more [ParserRuleContext] classes (its
 * [attachmentPoints]), following the "one provider per syntax node" pattern:
 *
 *  - The [CompletionRouter] finds the innermost parser-rule node at the cursor and walks up the
 *    `parent` chain. At the first ancestor whose class is an attachment point of a provider that
 *    [canProvideFor] the node, the router collects that provider's output.
 *  - Unhandled (e.g. newly-added-grammar) nodes have no provider, so the walk falls through to the
 *    nearest handled ancestor - grammar growth degrades gracefully to a less specific completion,
 *    never to nothing.
 *
 * Adding a grammar rule means adding one provider (or allow-listing the rule in the grammar-coverage
 * tripwire). See [CompletionProviderRegistry].
 */
interface CompletionRuleProvider {
   /** The `TaxiParser.*Context` classes this provider handles. */
   val attachmentPoints: List<Class<out ParserRuleContext>>

   /**
    * Lets a provider decline a node its class is attached to - e.g. the caret is in the predicate
    * slot rather than the options slot, or in an import statement rather than an annotation. This is
    * where intra-node cursor-position checks live, not in the router. When it returns false the
    * router continues walking up the tree.
    */
   fun canProvideFor(context: CompletionContext, node: ParserRuleContext): Boolean = true

   fun provide(context: CompletionContext, node: ParserRuleContext): List<CompletionItem>
}
