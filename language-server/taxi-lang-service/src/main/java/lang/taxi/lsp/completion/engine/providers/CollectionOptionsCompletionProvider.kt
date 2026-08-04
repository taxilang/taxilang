package lang.taxi.lsp.completion.engine.providers

import lang.taxi.TaxiParser
import lang.taxi.compiler.collections.CollectionOptionsCompiler
import lang.taxi.lsp.completion.TypeCompletionBuilder
import lang.taxi.lsp.completion.engine.CompletionContext
import lang.taxi.lsp.completion.engine.CompletionRuleProvider
import lang.taxi.lsp.completion.isBetween
import lang.taxi.lsp.completion.toMarkup
import lang.taxi.searchUpForRule
import lang.taxi.types.SortDirection
import org.antlr.v4.runtime.ParserRuleContext
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.CompletionItemKind
import org.eclipse.lsp4j.InsertTextFormat

/**
 * Completion for collection options, e.g.
 * `Person[](CountryCode == 'GB', limit: 10, orderBy: DateOfBirth desc)`.
 *
 * Option names and `asc`/`desc` are all sourced from the compiler's vocabulary
 * ([CollectionOptionsCompiler.vocabulary] / [CollectionOptionsCompiler.sortDirections]) rather than
 * hard-coded here, so registering a new option strategy in the compiler makes it appear in completion
 * automatically.
 *
 * The grammar puts an optional predicate first, then named options. Option names and `asc`/`desc` are
 * soft identifiers, so the provider keys off tree shape + caret offset, never token type. The caret
 * falls into one of:
 *
 *  - [Slot.OPTION_NAME]    - the empty/first slot, or an ambiguous bareword there: offer the remaining
 *                            option names. A predicate is also legal here, so the type list is
 *                            contributed alongside by the generic type providers.
 *  - [Slot.SORT_DIRECTION] - after or while typing an `orderBy` direction: offer `asc`/`desc`. The
 *                            generic type providers stand down (see [isCollectionSortDirectionSlot]).
 *  - [Slot.ORDER_VALUE]    - a fresh `orderBy`/`uniqueBy` value: offer the type list. When a bareword
 *                            is already being typed the type providers already supply types, so this
 *                            declines to avoid duplicates.
 *  - [Slot.SCALAR_VALUE]   - a `limit`/`offset`/`after`/`before` value: offer nothing, rather than a
 *                            misleading type list.
 *
 * Mid-typing, a broken parse can leave the caret's node an ancestor rather than a clean
 * CollectionOption node. Two states are unreachable: a partial option name after a comma
 * (`limit: 10, of<caret>`) and an empty value after a colon (`limit: <caret>`) both reparse as an
 * unrelated expression group with no constraint in the ancestry, so no provider can reach them (see
 * the collection-options/gap-* golden cases). Fixing these needs compiler-side parser error recovery.
 */
class CollectionOptionsCompletionProvider(
   private val typeCompletionBuilder: TypeCompletionBuilder
) : CompletionRuleProvider {

   override val attachmentPoints: List<Class<out ParserRuleContext>> = listOf(
      // The first/empty slot (empty parens, projection `}[](<caret>)`, nested `Transaction[](<caret>)`).
      TaxiParser.ParameterConstraintContext::class.java,
      // A bareword being typed in the first slot, a value identifier, or a sort direction.
      TaxiParser.IdentifierContext::class.java,
      // Collection-option structural nodes (reached as the innermost node in various fresh states).
      TaxiParser.CollectionOptionListContext::class.java,
      TaxiParser.CollectionOptionContext::class.java,
      TaxiParser.CollectionOptionValueContext::class.java,
      TaxiParser.OrderBySpecContext::class.java,
      TaxiParser.OrderByListContext::class.java,
      TaxiParser.CollectionSortDirectionContext::class.java,
      // The empty `orderBy: [<caret>]` bracket reparses as a value-array expression, not an
      // orderByList (which needs >=1 spec). We claim it only when it sits under a collection option.
      TaxiParser.ValueArrayContext::class.java,
   )

   override fun canProvideFor(context: CompletionContext, node: ParserRuleContext): Boolean =
      classify(context, node) != Slot.NONE

   override fun provide(context: CompletionContext, node: ParserRuleContext): List<CompletionItem> =
      when (classify(context, node)) {
         Slot.OPTION_NAME -> optionNameItems(remainingOptionNames(node))
         Slot.SORT_DIRECTION -> sortDirectionItems()
         Slot.ORDER_VALUE -> typeCompletionBuilder.getTypes(context.typeRepository, context.decorators)
         Slot.SCALAR_VALUE -> emptyList()
         Slot.NONE -> emptyList()
      }

   private enum class Slot { OPTION_NAME, SORT_DIRECTION, ORDER_VALUE, SCALAR_VALUE, NONE }

   private fun classify(context: CompletionContext, node: ParserRuleContext): Slot {
      // Sort-direction has priority - it is offset-sensitive and can appear at an identifier whose
      // parent is a plain qualifiedName (the trailing `orderBy: expr <caret>` position).
      if (isCollectionSortDirectionSlot(context, node)) return Slot.SORT_DIRECTION

      return when (node) {
         is TaxiParser.ParameterConstraintContext ->
            if (context.position.isBetween(node.start, node.stop)) Slot.OPTION_NAME else Slot.NONE

         is TaxiParser.IdentifierContext ->
            if (isBarewordOptionNameSlot(context, node)) Slot.OPTION_NAME else Slot.NONE

         is TaxiParser.CollectionOptionContext ->
            // `name:` typed, cursor after the colon -> value slot; otherwise the name slot.
            if (context.caretIsInValueOf(node)) valueSlotFor(node.identifier()?.text) else Slot.OPTION_NAME

         is TaxiParser.CollectionOptionListContext -> Slot.OPTION_NAME

         is TaxiParser.CollectionOptionValueContext,
         is TaxiParser.OrderBySpecContext,
         is TaxiParser.OrderByListContext ->
            valueSlotFor(enclosingOptionName(node))

         is TaxiParser.ValueArrayContext ->
            // Only claim a value array that lives inside a collection option (eg `orderBy: [<caret>]`);
            // decline every other value array (annotation values, etc.) so behaviour there is unchanged.
            if (node.searchUpForRule<TaxiParser.CollectionOptionContext>() != null)
               valueSlotFor(enclosingOptionName(node)) else Slot.NONE

         else -> Slot.NONE
      }
   }

   /**
    * True when [node] is an identifier being typed in the first (predicate-or-option) slot of a
    * constraint, where an option name is a legal completion. We offer options when the first slot is
    * either empty or holds only a bare single-atom expression (`Person[](li<caret>)`), which is
    * ambiguous between a predicate and an option name. Once the predicate grows an operator
    * (`Person[](name == "x"<caret>)`) it is unambiguously a predicate and we decline.
    */
   private fun isBarewordOptionNameSlot(context: CompletionContext, node: TaxiParser.IdentifierContext): Boolean {
      val constraint = node.searchUpForRule<TaxiParser.ParameterConstraintContext>() ?: return false
      // A value slot (inside a collectionOption) is not an option-name slot.
      if (node.searchUpForRule<TaxiParser.CollectionOptionContext>() != null) return false
      if (!context.position.isBetween(constraint.start, constraint.stop)) return false
      val predicate = constraint.expressionGroup() ?: return true // empty first slot
      // A bare atom has a single child; a binary/compound predicate has operators (>1 child).
      return predicate.childCount == 1
   }

   /** The option names not already used in the enclosing option list (so we never suggest a duplicate). */
   private fun remainingOptionNames(node: ParserRuleContext): List<String> {
      val optionList = node as? TaxiParser.CollectionOptionListContext
         ?: node.searchUpForRule<TaxiParser.CollectionOptionListContext>() as? TaxiParser.CollectionOptionListContext
         ?: (node.searchUpForRule<TaxiParser.ParameterConstraintContext>() as? TaxiParser.ParameterConstraintContext)
            ?.collectionOptionList()
      val used = optionList?.collectionOption()
         ?.mapNotNull { it.identifier()?.text }
         ?.toSet()
         ?: emptySet()
      return CollectionOptionsCompiler.vocabulary().map { it.name }.filter { it !in used }
   }

   private fun valueSlotFor(optionName: String?): Slot = when (optionName) {
      "orderBy", "uniqueBy" -> Slot.ORDER_VALUE
      "limit", "offset", "after", "before" -> Slot.SCALAR_VALUE
      // Unknown / not-yet-typed option name: a type list is the safer default than nothing.
      else -> Slot.ORDER_VALUE
   }

   private fun enclosingOptionName(node: ParserRuleContext): String? =
      (node.searchUpForRule<TaxiParser.CollectionOptionContext>() as? TaxiParser.CollectionOptionContext)
         ?.identifier()?.text

   // ---- item builders (all data derived from the compiler vocabulary) ----

   private fun optionNameItems(names: List<String>): List<CompletionItem> {
      val vocabulary = CollectionOptionsCompiler.vocabulary().associateBy { it.name }
      return names.mapNotNull { name ->
         val spec = vocabulary[name] ?: return@mapNotNull null
         CompletionItem("${spec.name}:").apply {
            kind = CompletionItemKind.Property
            insertText = "${spec.name}: $0"
            insertTextFormat = InsertTextFormat.Snippet
            detail = spec.valueDescription
            documentation = "${spec.description}\n\n**Value:** ${spec.valueDescription}".toMarkup()
         }
      }
   }

   private fun sortDirectionItems(): List<CompletionItem> =
      CollectionOptionsCompiler.sortDirections.map { symbol ->
         CompletionItem(symbol).apply {
            kind = CompletionItemKind.Keyword
            insertText = symbol
            val direction = SortDirection.parse(symbol)
            val docWord = direction?.name?.lowercase()?.replaceFirstChar { it.uppercase() } ?: symbol
            detail = "$docWord order"
            documentation = "Sort in **$docWord** order (`$symbol`).".toMarkup()
         }
      }
}

/**
 * Shared guard: is the caret in the sort-direction slot of an `orderBy` term? Two shapes count:
 *  - the caret is (or is typing) the `collectionSortDirection` identifier
 *    (`orderBy: DateOfBirth de<caret>`); or
 *  - the caret sits after a completed order expression, in the gap where the (still absent) direction
 *    would go (`orderBy: DateOfBirth <caret>`).
 *
 * Exposed at package scope because the generic type providers ([QueryTypeListCompletionProvider] /
 * [TypeAndFunctionCompletionProvider]) must decline this slot so only `asc`/`desc` are offered.
 */
internal fun isCollectionSortDirectionSlot(context: CompletionContext, node: ParserRuleContext): Boolean {
   // Directly on / typing the direction identifier.
   if (node is TaxiParser.CollectionSortDirectionContext) return true
   if (node is TaxiParser.IdentifierContext && node.parent is TaxiParser.CollectionSortDirectionContext) return true

   // The trailing-gap case: caret is past an order expression that has no direction yet.
   val spec = node.searchUpForRule<TaxiParser.OrderBySpecContext>() as? TaxiParser.OrderBySpecContext ?: return false
   if (spec.collectionSortDirection() != null) return false
   val expr = spec.expressionGroup() ?: return false
   val stop = expr.stop ?: return false
   val stopLineZeroBased = stop.line - 1
   val endColExclusive = stop.charPositionInLine + (stop.text?.length ?: 0)
   // Same line, strictly after the expression (a whitespace gap) -> we are in the direction slot.
   return context.position.line == stopLineZeroBased && context.position.character > endColExclusive
}

/**
 * True when the caret sits after the `:` of a [TaxiParser.CollectionOptionContext] (ie in its value),
 * rather than on the option name.
 */
private fun CompletionContext.caretIsInValueOf(option: TaxiParser.CollectionOptionContext): Boolean {
   val colon = option.children
      ?.filterIsInstance<org.antlr.v4.runtime.tree.TerminalNode>()
      ?.firstOrNull { it.text == ":" }
      ?.symbol ?: return false
   val colonLineZeroBased = colon.line - 1
   return position.line > colonLineZeroBased ||
      (position.line == colonLineZeroBased && position.character > colon.charPositionInLine)
}
