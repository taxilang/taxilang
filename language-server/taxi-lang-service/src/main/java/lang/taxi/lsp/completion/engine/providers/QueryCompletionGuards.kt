package lang.taxi.lsp.completion.engine.providers

import lang.taxi.TaxiParser
import lang.taxi.lsp.completion.engine.CompletionContext
import lang.taxi.searchUpForRule
import lang.taxi.services.Service
import org.antlr.v4.runtime.ParserRuleContext
import org.antlr.v4.runtime.Token

/**
 * Shared guards for the query-authoring completion providers. Several providers key off the same
 * mid-typing tree shapes (member references under a `call` / `using`, the trailing slot after a query
 * body) and the generic type/function provider must stand down in exactly those slots, so the
 * predicates live here rather than being duplicated (and drifting) across providers.
 *
 * Two of these can't be answered from the parse tree while the user is mid-keystroke and fall back to
 * a raw-token lookbehind over the source text ([isAnnotationNameSlot], [isQueryDirectiveBodySlot]) -
 * an annotation slot has no `AnnotationContext` when only `@` is typed, and a `query { }` body loses
 * its query context while empty.
 */

// ---- annotation name slot (raw lookbehind) --------------------------------------------------------

/**
 * True when the caret sits in an annotation-name position (`@<caret>` / `@Fo<caret>`).
 *
 * There is no reliable `AnnotationContext` while only `@` is typed (at top level the caret resolves to
 * a bare `ToplevelObjectContext`), so this reads the source: strip any partially-typed name back from
 * the caret and check the preceding character is `@`.
 */
fun CompletionContext.isAnnotationNameSlot(): Boolean {
   val line = lineTextBeforeCaret ?: return false
   var i = line.length - 1
   while (i >= 0 && (line[i].isLetterOrDigit() || line[i] == '_' || line[i] == '.')) i--
   return i >= 0 && line[i] == '@'
}

// ---- service member references (`Svc::member`) ----------------------------------------------------

/**
 * The service named on the left of the [TaxiParser.MemberReferenceContext] enclosing [node], resolved
 * via the [CompletionContext.queryDataSource], or null when there is no enclosing member reference or
 * its left-hand side is not a service (e.g. a `Type::property` reference). The various mid-typing
 * shapes put the LHS in different parents (a `mutation`, a `serviceOrMemberReference`, or - when the
 * parse falls back - a bare `expressionGroup`), all handled here.
 *
 * A complete call (`Svc::op(args)`) has no member reference: it names the operation directly, so its
 * service is used while the caret is on the operation's name.
 */
fun CompletionContext.serviceForMemberReference(node: ParserRuleContext): Service? {
   val lhsName = operationInvocationNamedAtCaret(node)?.typeReference()?.text
      ?: node.searchUpForRule<TaxiParser.MemberReferenceContext>()?.let { memberReferenceLhsName(it) }
      ?: return null
   return queryDataSource.service(lhsName)
}

/** The call (`Svc::op(args)`) enclosing [node], when the caret is on the operation's name rather than in its arguments. */
private fun CompletionContext.operationInvocationNamedAtCaret(node: ParserRuleContext): TaxiParser.OperationInvocationContext? {
   val invocation = generateSequence(node) { it.parent as? ParserRuleContext }
      .filterIsInstance<TaxiParser.OperationInvocationContext>()
      .firstOrNull() ?: return null
   val operationName = invocation.identifier()?.stop ?: return null
   return invocation.takeIf { caretIsAtOrBeforeEndOf(operationName) }
}

/** True when the caret is at or before the end of [token], with no whitespace gap past it. */
private fun CompletionContext.caretIsAtOrBeforeEndOf(token: Token): Boolean {
   val lineZero = token.line - 1
   val endCol = token.charPositionInLine + (token.text?.length ?: 0)
   return position.line < lineZero || (position.line == lineZero && position.character <= endCol)
}

/** The raw left-hand text of a member reference across the shapes it parses into mid-typing. */
private fun memberReferenceLhsName(memberRef: TaxiParser.MemberReferenceContext): String? {
   return when (val parent = memberRef.parent) {
      is TaxiParser.MutationContext -> parent.typeReference()?.text
      is TaxiParser.ServiceOrMemberReferenceContext -> parent.typeReference()?.text
      // Parse fallback: `FilmService::` reparses as `expressionGroup memberReference` with the LHS
      // service sitting in the first child expressionGroup.
      is TaxiParser.ExpressionGroupContext -> parent.expressionGroup()?.firstOrNull()?.text
      else -> null
   }?.takeIf { it.isNotBlank() }
}

/**
 * True when [node] sits inside a member reference whose LHS is a service - the slot owned by the query
 * call/member provider, where the generic type/function provider must stand down.
 */
fun CompletionContext.isServiceMemberReferenceSlot(node: ParserRuleContext): Boolean =
   serviceForMemberReference(node) != null

/**
 * True when the caret is still typing (or sitting right after) a member reference, rather than in the
 * trailing gap past it. Used to keep the member completion off the post-query-body keyword slot.
 */
fun CompletionContext.caretIsTypingMemberReference(node: ParserRuleContext): Boolean {
   if (operationInvocationNamedAtCaret(node) != null) return true
   val memberRef = node.searchUpForRule<TaxiParser.MemberReferenceContext>() ?: return false
   val stop = memberRef.stop ?: return false
   // At or before the end of the member reference (no whitespace gap) -> still being typed.
   return caretIsAtOrBeforeEndOf(stop)
}

// ---- service restrictions (`using { .. }` / `excluding { .. }`) ------------------------------------

/** True when [node] is anywhere inside a `using { .. }` / `excluding { .. }` block. */
fun CompletionContext.isInsideServiceRestrictions(node: ParserRuleContext): Boolean =
   node.searchUpForRule<TaxiParser.ServiceRestrictionsContext>() != null

// ---- post query-body slot -------------------------------------------------------------------------

/**
 * The enclosing query when the caret is in the trailing slot *after* the query body - the place where
 * `call` / `using` / `excluding` become legal - or null.
 *
 * "After the body" means the caret is strictly past the last token of the (fully-parsed) query. That
 * distinguishes `find { Film } <caret>` (past the `}`) from a caret still inside the input/projection
 * braces, and from a member reference still being typed (which ends adjacent to the caret, not before
 * it).
 */
fun CompletionContext.enclosingQueryForPostBodySlot(node: ParserRuleContext): TaxiParser.QueryOrMutationContext? {
   val qom = node.searchUpForRule<TaxiParser.QueryOrMutationContext>() as? TaxiParser.QueryOrMutationContext
      ?: return null
   // A trailing, still-incomplete `call` (no target chosen) means the caret is writing the mutation
   // target, not starting a new clause - that is the call/member provider's slot, not this one.
   val mutation = qom.mutation()
   if (mutation != null && mutation.memberReference() == null && mutation.operationInvocation() == null) {
      return null
   }
   val stop = qom.stop ?: return null
   val stopLineZero = stop.line - 1
   val stopEndCol = stop.charPositionInLine + (stop.text?.length ?: 0)
   val strictlyAfter = position.line > stopLineZero ||
      (position.line == stopLineZero && position.character > stopEndCol)
   return if (strictlyAfter) qom else null
}

// ---- query directive body (`query Q { <caret> }`) -------------------------------------------------

/**
 * True when the caret is inside a `query <name> { <caret> }` body, where the query directives
 * (`find` / `stream` / `given`) are the legal completions. An empty or half-typed query body does not
 * parse into a query context (it reparses as a top-level object value), so this scans the source: find
 * the nearest enclosing `{`, and check the tokens before it read `query <name>`.
 */
fun CompletionContext.isQueryDirectiveBodySlot(): Boolean {
   val prefix = textBeforeCaret ?: return false
   // Nearest enclosing (unmatched) '{'.
   var depth = 0
   var i = prefix.length - 1
   while (i >= 0) {
      when (prefix[i]) {
         '}' -> depth++
         '{' -> if (depth == 0) break else depth--
      }
      i--
   }
   if (i < 0) return false
   var j = i - 1
   // skip whitespace before '{'
   while (j >= 0 && prefix[j].isWhitespace()) j--
   // optional query parameters: skip a balanced (...) group
   if (j >= 0 && prefix[j] == ')') {
      var parenDepth = 0
      while (j >= 0) {
         when (prefix[j]) {
            ')' -> parenDepth++
            '(' -> { parenDepth--; if (parenDepth == 0) { j--; break } }
         }
         j--
      }
      while (j >= 0 && prefix[j].isWhitespace()) j--
   }
   // query name identifier
   val nameEnd = j
   while (j >= 0 && (prefix[j].isLetterOrDigit() || prefix[j] == '_')) j--
   if (j == nameEnd) return false
   while (j >= 0 && prefix[j].isWhitespace()) j--
   // the 'query' keyword
   val kwEnd = j
   while (j >= 0 && (prefix[j].isLetterOrDigit() || prefix[j] == '_')) j--
   return prefix.substring(j + 1, kwEnd + 1) == "query"
}
