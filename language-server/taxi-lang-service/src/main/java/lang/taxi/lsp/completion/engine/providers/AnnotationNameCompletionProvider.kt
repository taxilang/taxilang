package lang.taxi.lsp.completion.engine.providers

import lang.taxi.TaxiParser
import lang.taxi.lsp.completion.TypeCompletionBuilder
import lang.taxi.lsp.completion.engine.CompletionContext
import lang.taxi.lsp.completion.engine.CompletionRuleProvider
import org.antlr.v4.runtime.ParserRuleContext
import org.eclipse.lsp4j.CompletionItem

/**
 * Completes the annotation name after an `@`:
 *
 *  - `@<caret>`   (top level, above a model or a field) -> the declared / imported / builtin
 *                 annotation types only (not the whole type + function list).
 *  - `@Fo<caret>` -> the same, client-filtered by what has been typed.
 *
 * The slot has no dependable parse node while it is being typed - a bare `@` at top level resolves to
 * a [TaxiParser.ToplevelObjectContext], above a field the caret lands on the field declaration, and a
 * partial `@Fo` may or may not build an `AnnotationContext`. So the provider attaches broadly and
 * gates purely on the raw-token lookbehind ([CompletionContext.isAnnotationNameSlot]); the generic
 * [TypeAndFunctionCompletionProvider] stands down in the same slot.
 */
class AnnotationNameCompletionProvider(
   private val typeCompletionBuilder: TypeCompletionBuilder
) : CompletionRuleProvider {
   override val attachmentPoints: List<Class<out ParserRuleContext>> = listOf(
      TaxiParser.ToplevelObjectContext::class.java,
   ) + DEFAULT_GENERIC_CONTEXT_CLASSES

   override fun canProvideFor(context: CompletionContext, node: ParserRuleContext): Boolean =
      context.isAnnotationNameSlot()

   override fun provide(context: CompletionContext, node: ParserRuleContext): List<CompletionItem> =
      typeCompletionBuilder.getAnnotationTypes(context.typeRepository, context.decorators)
}
