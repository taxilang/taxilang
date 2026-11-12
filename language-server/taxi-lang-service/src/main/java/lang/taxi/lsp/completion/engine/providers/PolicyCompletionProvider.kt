package lang.taxi.lsp.completion.engine.providers

import lang.taxi.TaxiParser
import lang.taxi.lsp.completion.TypeCompletionBuilder
import lang.taxi.lsp.completion.engine.CompletionContext
import lang.taxi.lsp.completion.engine.CompletionRuleProvider
import lang.taxi.lsp.completion.toMarkup
import lang.taxi.services.Operation
import lang.taxi.services.OperationScope
import lang.taxi.services.QueryOperation
import org.antlr.v4.runtime.ParserRuleContext
import org.antlr.v4.runtime.tree.TerminalNode
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.CompletionItemKind
import org.eclipse.lsp4j.InsertTextFormat

/**
 * Completes inside a policy declaration:
 *
 *  - `policy P against <caret>`                  -> types and services
 *  - `policy P against PaymentService::<caret>`  -> the members of PaymentService
 *  - `policy P against Trade { <caret> }`        -> the `read` and `write` keywords, where a rule can start
 *
 * While the user is typing, the parse tree around a policy is often incomplete (for example, with no
 * `{` yet, the caret can resolve to the policy's name), so the position is worked out from the
 * source text between the `against` keyword and the caret. See [policySlotAt].
 *
 * The generic type/function provider stands down in the target position, so only types and
 * services are offered there.
 */
class PolicyCompletionProvider(
   private val typeCompletionBuilder: TypeCompletionBuilder
) : CompletionRuleProvider {
   override val attachmentPoints: List<Class<out ParserRuleContext>> = listOf(
      TaxiParser.PolicyTargetContext::class.java,
      TaxiParser.PolicyBodyContext::class.java,
      TaxiParser.PolicyDeclarationContext::class.java,
   )

   override fun canProvideFor(context: CompletionContext, node: ParserRuleContext): Boolean =
      context.policySlotAt(node) != null

   override fun provide(context: CompletionContext, node: ParserRuleContext): List<CompletionItem> =
      when (val slot = context.policySlotAt(node)) {
         is PolicySlot.Target -> typeAndServiceItems(context)
         is PolicySlot.Member -> memberItems(context, slot.serviceName)
         is PolicySlot.RuleStart -> ruleKeywordItems(context, slot.declaration)
         // Inputs or the body come next, which have no completions
         is PolicySlot.AfterTarget -> emptyList()
         null -> emptyList()
      }

   private fun typeAndServiceItems(context: CompletionContext): List<CompletionItem> {
      val types = typeCompletionBuilder.getTypes(context.typeRepository, context.decorators)
      val services = context.queryDataSource.services().map { service ->
         typeCompletionBuilder.buildCompletionItem(service, service.toQualifiedName(), context.decorators)
      }
      return types + services
   }

   /** An unknown service name gives no completions, rather than an unrelated list. */
   private fun memberItems(context: CompletionContext, serviceName: String): List<CompletionItem> {
      val service = context.queryDataSource.service(serviceName) ?: return emptyList()
      return context.queryDataSource.callableMembers(service).map { serviceMemberCompletionItem(it) }
   }

   /**
    * Offers `read` and `write`. When the policy targets a single member, only the keyword that
    * agrees with that member is offered. For example, `against PaymentService::getBalance` (an
    * operation not declared as `write`) only offers `read`.
    */
   private fun ruleKeywordItems(
      context: CompletionContext,
      declaration: TaxiParser.PolicyDeclarationContext
   ): List<CompletionItem> {
      val allowedScope = memberScopeOfTarget(context, declaration)
      return listOfNotNull(
         ruleKeyword("read", "Rules that apply when data is read")
            .takeIf { allowedScope == null || allowedScope == OperationScope.READ_ONLY },
         ruleKeyword("write", "Rules that apply when data is written")
            .takeIf { allowedScope == null || allowedScope == OperationScope.MUTATION },
      )
   }

   /**
    * The scope of the member a policy targets, or null if the policy targets a type or a whole
    * service, or the member accepts both keywords (tables and streams), or the target can't be resolved.
    */
   private fun memberScopeOfTarget(
      context: CompletionContext,
      declaration: TaxiParser.PolicyDeclarationContext
   ): OperationScope? {
      val target = declaration.policyTarget() ?: return null
      val serviceName = target.qualifiedName()?.text ?: return null
      val memberName = target.identifier()?.text?.removeSurrounding("`") ?: return null
      val service = context.queryDataSource.service(serviceName) ?: return null
      if (!service.containsMember(memberName)) return null
      return when (val member = service.member(memberName)) {
         is Operation -> member.scope
         is QueryOperation -> OperationScope.READ_ONLY
         else -> null
      }
   }

   private fun ruleKeyword(label: String, doc: String): CompletionItem =
      CompletionItem(label).apply {
         kind = CompletionItemKind.Keyword
         insertText = "$label { $0 }"
         insertTextFormat = InsertTextFormat.Snippet
         detail = doc
         documentation = doc.toMarkup()
      }
}

/** Where the caret sits within a policy declaration, for completion. */
sealed interface PolicySlot {
   /** After `against`, typing a type or service name. */
   object Target : PolicySlot

   /** After `against Service::`, typing a member name. */
   data class Member(val serviceName: String) : PolicySlot

   /** After a complete target and a space, eg: `against Trade <caret>`. */
   object AfterTarget : PolicySlot

   /** Inside the policy's `{ }`, where a new rule can start. */
   data class RuleStart(val declaration: TaxiParser.PolicyDeclarationContext) : PolicySlot
}

/** A name, optionally followed by `::` and a (possibly empty) member name. Eg: `Pay`, `PaymentService::tra` */
private val policyTargetText = Regex("""^\s*([\w.`]*)(::[\w`]*)?$""")

/** A complete target followed by whitespace. Eg: `Trade `, `PaymentService::transfer ` */
private val completedPolicyTargetText = Regex("""^\s*[\w.`]+(::[\w`]+)?\s+$""")

/**
 * Works out where the caret sits within the policy declaration enclosing [node], or null if it is not
 * in a position this provider completes.
 */
fun CompletionContext.policySlotAt(node: ParserRuleContext): PolicySlot? {
   val declaration = enclosingPolicyDeclaration(node) ?: return null
   val textBeforeCaret = textBeforeCaret ?: return null

   val againstKeyword = declaration.childTerminal("against") ?: return null
   val textAfterAgainst = textAfterToken(textBeforeCaret, againstKeyword.symbol.stopIndex) ?: return null
   // There must be at least one space between `against` and the target
   if (textAfterAgainst.isNotEmpty() && textAfterAgainst.first().isWhitespace()) {
      val match = policyTargetText.matchEntire(textAfterAgainst)
      if (match != null) {
         val serviceName = match.groupValues[1]
         return if (match.groupValues[2].isEmpty()) {
            PolicySlot.Target
         } else {
            PolicySlot.Member(serviceName.removeSurrounding("`"))
         }
      }
      if (completedPolicyTargetText.matches(textAfterAgainst)) return PolicySlot.AfterTarget
   }

   val bodyStart = declaration.childTerminal("{") ?: return null
   val textInBody = textAfterToken(textBeforeCaret, bodyStart.symbol.stopIndex) ?: return null
   return if (isAtRuleStart(textInBody)) PolicySlot.RuleStart(declaration) else null
}

/**
 * True when [textInBody] (the text from just after the policy's `{` up to the caret) ends where a rule
 * can start: directly inside the policy's braces, and either first in the body or after a previous
 * rule's closing `}`. A partly typed keyword (eg: `wr`) is allowed.
 */
private fun isAtRuleStart(textInBody: String): Boolean {
   var depth = 0
   for (char in textInBody) {
      when (char) {
         '{' -> depth++
         '}' -> depth--
      }
      // Past the policy's closing brace
      if (depth < 0) return false
   }
   if (depth != 0) return false
   val beforePartialWord = textInBody.trimEnd { it.isLetterOrDigit() || it == '_' }.trimEnd()
   return beforePartialWord.isEmpty() || beforePartialWord.endsWith("}")
}

/** True when the caret is after `against`, typing (or just past) the policy's type, service or member. */
fun CompletionContext.isPolicyTargetSlot(node: ParserRuleContext): Boolean =
   when (policySlotAt(node)) {
      is PolicySlot.Target, is PolicySlot.Member, is PolicySlot.AfterTarget -> true
      else -> false
   }

private fun textAfterToken(textBeforeCaret: String, tokenStopIndex: Int): String? {
   val start = tokenStopIndex + 1
   return if (tokenStopIndex >= 0 && start <= textBeforeCaret.length) textBeforeCaret.substring(start) else null
}

private fun enclosingPolicyDeclaration(node: ParserRuleContext): TaxiParser.PolicyDeclarationContext? {
   var current: ParserRuleContext? = node
   while (current != null) {
      if (current is TaxiParser.PolicyDeclarationContext) return current
      current = current.parent as? ParserRuleContext
   }
   return null
}

private fun ParserRuleContext.childTerminal(text: String): TerminalNode? =
   children?.filterIsInstance<TerminalNode>()?.firstOrNull { it.symbol.text == text }
