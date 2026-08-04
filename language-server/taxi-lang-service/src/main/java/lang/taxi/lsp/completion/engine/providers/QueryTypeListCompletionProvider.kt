package lang.taxi.lsp.completion.engine.providers

import lang.taxi.TaxiParser
import lang.taxi.lsp.completion.TypeCompletionBuilder
import lang.taxi.lsp.completion.engine.CompletionContext
import lang.taxi.lsp.completion.engine.CompletionRuleProvider
import lang.taxi.lsp.completion.engine.coerceIdentifierToParent
import org.antlr.v4.runtime.ParserRuleContext
import org.eclipse.lsp4j.CompletionItem

/**
 * Offers the type list at the query type positions:
 *
 *  - `TypeExpressionContext`
 *  - `ArrayMarkerContext`         (`find { Person[<caret>] }`)
 *  - `ParameterConstraintContext` (`find { Person[](<caret>) }`)
 *
 * It offers every type (no stdlib functions). At a `ParameterConstraintContext` the type list is
 * offered alongside the collection-option names contributed by [CollectionOptionsCompletionProvider],
 * which owns the option-name / value-slot narrowing for that position.
 *
 * It also attaches to [TaxiParser.IdentifierContext] and resolves the effective node via
 * [coerceIdentifierToParent], accepting only when that node is one of the query positions above.
 */
class QueryTypeListCompletionProvider(
   private val typeCompletionBuilder: TypeCompletionBuilder
) : CompletionRuleProvider {
   override val attachmentPoints: List<Class<out ParserRuleContext>> = listOf(
      TaxiParser.TypeExpressionContext::class.java,
      TaxiParser.ArrayMarkerContext::class.java,
      TaxiParser.ParameterConstraintContext::class.java,
      TaxiParser.IdentifierContext::class.java,
   )

   override fun canProvideFor(context: CompletionContext, node: ParserRuleContext): Boolean {
      return when (node.coerceIdentifierToParent()) {
         is TaxiParser.TypeExpressionContext,
         is TaxiParser.ArrayMarkerContext,
         is TaxiParser.ParameterConstraintContext -> true

         else -> false
      }
   }

   override fun provide(context: CompletionContext, node: ParserRuleContext): List<CompletionItem> =
      typeCompletionBuilder.getTypes(context.typeRepository, context.decorators)
}
