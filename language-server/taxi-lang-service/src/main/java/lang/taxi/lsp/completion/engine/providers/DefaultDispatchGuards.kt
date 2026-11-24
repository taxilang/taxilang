package lang.taxi.lsp.completion.engine.providers

import lang.taxi.TaxiParser
import lang.taxi.lsp.completion.engine.CompletionContext
import lang.taxi.lsp.completion.isAtOrBefore
import lang.taxi.lsp.completion.isStrictlyAfter
import org.antlr.v4.runtime.ParserRuleContext

/**
 * The generic type/annotation/import positions are all handled by the same set of rule-context
 * classes, so three providers ([AnnotationFieldCompletionProvider] / [ImportStatementCompletionProvider]
 * / [TypeAndFunctionCompletionProvider]) claim the same [DEFAULT_GENERIC_CONTEXT_CLASSES] and use
 * these guards to decide which of them owns a given caret. The guards must stay mutually exclusive:
 * a caret inside an annotation's parentheses belongs to [AnnotationFieldCompletionProvider], a caret
 * inside an import statement to [ImportStatementCompletionProvider], and everything else to
 * [TypeAndFunctionCompletionProvider].
 */

/**
 * True when the caret sits inside an annotation's argument list, e.g. `@Foo(<caret>)`.
 *
 * The caret must be strictly past the opening `(` (at the `(` column it is still on the annotation
 * name, where a type/name completion is wanted, not the annotation's fields). A closed annotation
 * bounds the list at its `)`; an unclosed one (mid-typing) has no `)`, so everything after `(`
 * counts as inside.
 */
internal fun CompletionContext.isInsideAnnotationParens(node: ParserRuleContext): Boolean {
   val annotation = node.ancestorOfType(TaxiParser.AnnotationContext::class.java) ?: return false
   val lparen = annotation.LPAREN()?.symbol ?: return false
   if (!position.isStrictlyAfter(lparen)) return false
   val rparen = annotation.RPAREN()?.symbol ?: return true
   return position.isAtOrBefore(rparen)
}

/**
 * True when the caret sits anywhere inside an `import ...` statement. Structural containment is
 * sufficient: any node whose ancestry includes an [TaxiParser.ImportDeclarationContext] is within
 * the import statement, including the still-being-typed final segment (`import acme.fx.Cur<caret>`).
 */
internal fun CompletionContext.isInsideImportStatement(node: ParserRuleContext): Boolean {
   return node.ancestorOfType(TaxiParser.ImportDeclarationContext::class.java) != null
}

/**
 * True when the caret sits in a `satisfies` list - on a model, an operation or a field.
 * eg: `model Employee satisfies <caret>`
 *
 * While the list is still being typed it doesn't parse as a `satisfies` clause, so the text before the
 * caret on the same line is checked as well.
 */
internal fun CompletionContext.isInsideSatisfies(node: ParserRuleContext): Boolean {
   return node.ancestorOfType(TaxiParser.SatisfiesClauseContext::class.java) != null ||
      node.ancestorOfType(TaxiParser.MemberBindingContext::class.java) != null ||
      lineTextBeforeCaret?.let { SATISFIES_LIST_BEFORE_CARET.containsMatchIn(it) } == true
}

/** `satisfies`, then any names already in the list, then the name being typed. */
private val SATISFIES_LIST_BEFORE_CARET = Regex("""\bsatisfies\s+([\w.:]+\s*,\s*)*[\w.]*$""")

/**
 * The nearest ancestor of [type] (or [node] itself), searching strictly upward. Unlike
 * `searchUpForRule`, this never matches a sibling/child node, so a caret in a field does not resolve
 * an unrelated annotation or import declared elsewhere in the same document.
 */
@Suppress("UNCHECKED_CAST")
private fun <T : ParserRuleContext> ParserRuleContext.ancestorOfType(type: Class<T>): T? {
   var current: ParserRuleContext? = this
   while (current != null) {
      if (type.isInstance(current)) return current as T
      current = current.parent as? ParserRuleContext
   }
   return null
}

/**
 * The rule-context classes shared by the annotation / import / type providers. `ElementValuePairContext`
 * is handled separately (it is always an annotation field-name position).
 */
internal val DEFAULT_GENERIC_CONTEXT_CLASSES: List<Class<out ParserRuleContext>> = listOf(
   TaxiParser.FieldDeclarationContext::class.java,
   TaxiParser.FieldTypeDeclarationContext::class.java,
   TaxiParser.TypeBodyContext::class.java,
   TaxiParser.TypeMemberDeclarationContext::class.java,
   TaxiParser.IdentifierContext::class.java,
   TaxiParser.ElementValueContext::class.java,
   TaxiParser.ListOfInheritedTypesContext::class.java,
   TaxiParser.TypeReferenceContext::class.java,
   TaxiParser.QualifiedNameContext::class.java,
)
