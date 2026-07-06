package lang.taxi.lsp.completion.engine

import lang.taxi.TaxiDocument
import lang.taxi.TaxiParser
import lang.taxi.lsp.CompilationResult
import lang.taxi.lsp.completion.CompletionDecorator
import lang.taxi.lsp.completion.ImportCompletionDecorator
import lang.taxi.lsp.completion.TypeRepository
import org.antlr.v4.runtime.ParserRuleContext
import org.eclipse.lsp4j.CompletionParams
import org.eclipse.lsp4j.Position

/**
 * Everything a [CompletionRuleProvider] needs to compute completions.
 *
 * The caret is available in both coordinate systems - as an LSP [Position] ([position]) and as a
 * tree location ([nodeAtCursor], the innermost parser-rule node).
 *
 * Semantic lookups tolerate absent semantics: [document] may be null (a mid-typing state that did
 * not compile). Providers must produce whatever keyword/snippet/structural output they can when
 * semantics are absent, and only enrich when a [document] / [lastSuccessfulCompilation] is present.
 * Type lookups go through [typeRepository], which merges the last and last-successful compilations.
 */
class CompletionContext(
   val params: CompletionParams,
   /** The innermost parser-rule node at the caret, or null if the compiler could not resolve one. */
   val nodeAtCursor: ParserRuleContext?,
   /** Tokens are always present; [document] may be empty/null. */
   val compilationResult: CompilationResult,
   val lastSuccessfulCompilation: CompilationResult?,
   val typeRepository: TypeRepository,
   val importDecorator: ImportCompletionDecorator,
   val decorators: List<CompletionDecorator> = listOf(importDecorator),
) {
   val position: Position get() = params.position

   /** May be null when the file being edited does not currently compile. */
   val document: TaxiDocument? get() = compilationResult.document

   /**
    * The visited-node chain, used by the router to prevent loops as it walks up the tree.
    */
   val visited: MutableSet<ParserRuleContext> = mutableSetOf()
}

/**
 * An [TaxiParser.IdentifierContext] is too general-purpose to match on directly, so providers that
 * attach to it look one level up to the parent before deciding whether to handle the node. This
 * helper resolves that effective node.
 */
fun ParserRuleContext.coerceIdentifierToParent(): ParserRuleContext =
   if (this is TaxiParser.IdentifierContext) (this.parent as? ParserRuleContext ?: this) else this
