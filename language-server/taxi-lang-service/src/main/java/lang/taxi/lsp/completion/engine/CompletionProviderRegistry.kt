package lang.taxi.lsp.completion.engine

import lang.taxi.lsp.completion.TypeCompletionBuilder
import lang.taxi.lsp.completion.engine.providers.AnnotationFieldCompletionProvider
import lang.taxi.lsp.completion.engine.providers.AnnotationNameCompletionProvider
import lang.taxi.lsp.completion.engine.providers.CollectionOptionsCompletionProvider
import lang.taxi.lsp.completion.engine.providers.EnumAndSynonymCompletionProvider
import lang.taxi.lsp.completion.engine.providers.ExpressionCompletionProvider
import lang.taxi.lsp.completion.engine.providers.ImportStatementCompletionProvider
import lang.taxi.lsp.completion.engine.providers.MethodCallCompletionProvider
import lang.taxi.lsp.completion.engine.providers.OntologyCompletionProvider
import lang.taxi.lsp.completion.engine.providers.PolicyCompletionProvider
import lang.taxi.lsp.completion.engine.providers.QueryCallCompletionProvider
import lang.taxi.lsp.completion.engine.providers.QueryKeywordCompletionProvider
import lang.taxi.lsp.completion.engine.providers.QueryTypeListCompletionProvider
import lang.taxi.lsp.completion.engine.providers.ServiceRestrictionsCompletionProvider
import lang.taxi.lsp.completion.engine.providers.TopLevelCompletionProvider
import lang.taxi.lsp.completion.engine.providers.TypeAndFunctionCompletionProvider
import org.antlr.v4.runtime.ParserRuleContext

/**
 * An explicit, constructor-injected list of [CompletionRuleProvider]s. An explicit list (rather
 * than ServiceLoader discovery) keeps the wiring greppable.
 *
 * The registry indexes providers by their [attachmentPoints] so the [CompletionRouter] can look
 * up candidates by a node's exact class in O(1). [attachmentPoints] is exposed so the
 * grammar-coverage tripwire can derive its handled set directly from what the default registry
 * actually claims.
 *
 * Downstream (e.g. Orbital) can append or replace providers by constructing an engine with a
 * different provider list; [defaultProviders] is the OSS default wiring.
 */
class CompletionProviderRegistry(
   val providers: List<CompletionRuleProvider>
) {
   private val byContextClass: Map<Class<out ParserRuleContext>, List<CompletionRuleProvider>> =
      providers
         .flatMap { provider -> provider.attachmentPoints.map { it to provider } }
         .groupBy({ it.first }, { it.second })

   /** Every rule-context class claimed by a registered provider. Consumed by the tripwire. */
   val attachmentPoints: Set<Class<out ParserRuleContext>> =
      providers.flatMapTo(mutableSetOf()) { it.attachmentPoints }

   /** Providers attached to this node's exact class, in registration order. */
   fun providersFor(node: ParserRuleContext): List<CompletionRuleProvider> =
      byContextClass[node.javaClass] ?: emptyList()

   companion object {
      /**
       * The OSS default provider list. Where several providers accept the same node the router
       * merges their output in this order, so the order is part of the observable contract (e.g.
       * at an enum constant the `synonym of` prompt is merged ahead of the type list).
       */
      fun defaultProviders(typeCompletionBuilder: TypeCompletionBuilder): List<CompletionRuleProvider> = listOf(
         EnumAndSynonymCompletionProvider(typeCompletionBuilder),
         QueryTypeListCompletionProvider(typeCompletionBuilder),
         ExpressionCompletionProvider(),
         CollectionOptionsCompletionProvider(typeCompletionBuilder),
         AnnotationFieldCompletionProvider(typeCompletionBuilder),
         AnnotationNameCompletionProvider(typeCompletionBuilder),
         ImportStatementCompletionProvider(typeCompletionBuilder),
         // Query authoring: keywords first (so they sort ahead of any augmented type list), then the
         // call / member and using/excluding data-source-backed providers.
         QueryKeywordCompletionProvider(),
         QueryCallCompletionProvider(typeCompletionBuilder),
         ServiceRestrictionsCompletionProvider(typeCompletionBuilder),
         // Method-style calls on an expression receiver (`s.<caret>`). Must precede the generic
         // type/function provider, which stands down in exactly this slot.
         MethodCallCompletionProvider(),
         // Policy targets (`against <caret>`, `against Svc::<caret>`) and rule keywords. The generic
         // type/function provider stands down in the target position.
         PolicyCompletionProvider(typeCompletionBuilder),
         // Concept bodies, relationship declarations, and `::` after a concept or relationship.
         // The generic type/function provider stands down in these slots.
         OntologyCompletionProvider(typeCompletionBuilder),
         TopLevelCompletionProvider(),
         TypeAndFunctionCompletionProvider(typeCompletionBuilder),
      )

      fun default(typeCompletionBuilder: TypeCompletionBuilder): CompletionProviderRegistry =
         CompletionProviderRegistry(defaultProviders(typeCompletionBuilder))
   }
}
