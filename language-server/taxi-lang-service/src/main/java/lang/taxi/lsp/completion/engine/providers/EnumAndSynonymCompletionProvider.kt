package lang.taxi.lsp.completion.engine.providers

import lang.taxi.TaxiParser
import lang.taxi.lsp.completion.CompletionDecorator
import lang.taxi.lsp.completion.TypeCompletionBuilder
import lang.taxi.lsp.completion.TypeRepository
import lang.taxi.lsp.completion.engine.CompletionContext
import lang.taxi.lsp.completion.engine.CompletionRuleProvider
import lang.taxi.searchUpForRule
import org.antlr.v4.runtime.ParserRuleContext
import org.eclipse.lsp4j.CompletionItem

/**
 * Completes enum values and synonyms:
 *
 *  - `enum Foo { Bar(<caret>) }` ([TaxiParser.CaseScalarAssigningDeclarationContext]) -> the enum's values
 *  - `Bar synonym of <caret>` ([TaxiParser.EnumSynonymDeclarationContext]) -> the available enum types
 *  - `Bar synonym of Other.<caret>` ([TaxiParser.EnumSynonymSingleDeclarationContext]) -> that enum's values
 *  - `Bar<caret>` ([TaxiParser.EnumConstantContext]) -> the `synonym of` prompt
 *
 * The caret's innermost node is often an [TaxiParser.IdentifierContext] / [TaxiParser.QualifiedNameContext]
 * nested inside one of those contexts, so the provider resolves the effective enum context by
 * walking up ([enclosingEnumContext]) rather than matching the cursor node directly.
 */
private val ENUM_CONTEXT_CLASSES: List<Class<out ParserRuleContext>> = listOf(
   TaxiParser.CaseScalarAssigningDeclarationContext::class.java,
   TaxiParser.EnumSynonymSingleDeclarationContext::class.java,
   TaxiParser.EnumSynonymDeclarationContext::class.java,
   TaxiParser.EnumConstantContext::class.java,
)

class EnumAndSynonymCompletionProvider(
   private val typeCompletionBuilder: TypeCompletionBuilder
) : CompletionRuleProvider {
   override val attachmentPoints: List<Class<out ParserRuleContext>> =
      ENUM_CONTEXT_CLASSES + TaxiParser.IdentifierContext::class.java

   override fun canProvideFor(context: CompletionContext, node: ParserRuleContext): Boolean =
      node.enclosingEnumContext() != null

   override fun provide(context: CompletionContext, node: ParserRuleContext): List<CompletionItem> {
      val repo = context.typeRepository
      val decorators = context.decorators
      val enumContext = node.enclosingEnumContext() ?: return emptyList()
      // The text typed so far for the enum name (empty for `synonym of <caret>`).
      val typedText = enumContext.start?.text
      return when (enumContext) {
         is TaxiParser.CaseScalarAssigningDeclarationContext ->
            typeCompletionBuilder.getEnumValues(repo, decorators, typedText)

         is TaxiParser.EnumSynonymSingleDeclarationContext,
         is TaxiParser.EnumSynonymDeclarationContext ->
            provideEnumCompletions(repo, typedText, decorators)

         is TaxiParser.EnumConstantContext ->
            listOf(CompletionItem("synonym of"))

         else -> emptyList()
      }
   }

   /**
    * If the user has not yet typed a resolvable enum name, offer the available enum types;
    * otherwise offer that enum's values.
    */
   private fun provideEnumCompletions(
      typeRepository: TypeRepository,
      text: String?,
      decorators: List<CompletionDecorator>
   ): List<CompletionItem> {
      if (text.isNullOrEmpty()) {
         return emptyList()
      }
      val enumTypeName = typeCompletionBuilder.getTypeName(typeRepository, text)
      return if (enumTypeName == null) {
         typeCompletionBuilder.getEnumTypes(typeRepository, decorators)
      } else {
         typeCompletionBuilder.getEnumValues(typeRepository, decorators, enumTypeName)
      }
   }
}

/**
 * The nearest enum value / synonym context enclosing this node, or null if there is none. Used both
 * by [EnumAndSynonymCompletionProvider] (to dispatch) and by [isEnumSynonymValueSlot].
 */
internal fun ParserRuleContext.enclosingEnumContext(): ParserRuleContext? =
   this.searchUpForRule(ENUM_CONTEXT_CLASSES) as? ParserRuleContext

/**
 * True when the caret is completing the target of a `synonym of ...` (an enum type or value). The
 * generic type/function provider stands down here so only the enum types/values are offered, rather
 * than being drowned by the full type list.
 */
internal fun isEnumSynonymValueSlot(node: ParserRuleContext): Boolean =
   node.searchUpForRule<TaxiParser.EnumSynonymSingleDeclarationContext>() != null ||
      node.searchUpForRule<TaxiParser.EnumSynonymDeclarationContext>() != null
