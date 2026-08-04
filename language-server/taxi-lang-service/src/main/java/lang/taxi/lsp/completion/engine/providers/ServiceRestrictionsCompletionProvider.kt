package lang.taxi.lsp.completion.engine.providers

import lang.taxi.TaxiParser
import lang.taxi.lsp.completion.TypeCompletionBuilder
import lang.taxi.lsp.completion.engine.CompletionContext
import lang.taxi.lsp.completion.engine.CompletionRuleProvider
import lang.taxi.lsp.completion.toMarkup
import org.antlr.v4.runtime.ParserRuleContext
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.CompletionItemKind

/**
 * Completes inside a `using { .. }` / `excluding { .. }` block
 * ([TaxiParser.ServiceRestrictionsContext]):
 *
 *  - `using { <caret> }`     -> the services, plus each service's members as `Service::member`.
 *  - `using { Fil<caret> }`  -> the same list, client-filtered by what has been typed.
 *
 * A `Svc::<caret>` member reference inside the block is left to [QueryCallCompletionProvider] (which
 * owns member references everywhere), so this provider only fires at the bare service-name position
 * (not inside a member reference). The generic [TypeAndFunctionCompletionProvider] stands down across
 * the whole block.
 */
class ServiceRestrictionsCompletionProvider(
   private val typeCompletionBuilder: TypeCompletionBuilder
) : CompletionRuleProvider {
   override val attachmentPoints: List<Class<out ParserRuleContext>> = listOf(
      TaxiParser.ServiceOrMemberReferenceListContext::class.java,
      TaxiParser.ServiceOrMemberReferenceContext::class.java,
      TaxiParser.IdentifierContext::class.java,
      TaxiParser.TypeReferenceContext::class.java,
      TaxiParser.QualifiedNameContext::class.java,
   )

   override fun canProvideFor(context: CompletionContext, node: ParserRuleContext): Boolean =
      context.isInsideServiceRestrictions(node) && !context.caretIsTypingMemberReference(node)

   override fun provide(context: CompletionContext, node: ParserRuleContext): List<CompletionItem> {
      val services = context.queryDataSource.services()
      val serviceItems = services.map { service ->
         typeCompletionBuilder.buildCompletionItem(service, service.toQualifiedName(), context.decorators)
      }
      val memberItems = services.flatMap { service ->
         val serviceName = service.toQualifiedName().typeName
         context.queryDataSource.callableMembers(service).map { member ->
            val label = "$serviceName::${member.name}"
            CompletionItem(label).apply {
               kind = CompletionItemKind.Method
               insertText = label
               detail = memberSignature(member)
               documentation = listOfNotNull(memberSignature(member), member.typeDoc)
                  .joinToString("\n\n")
                  .toMarkup()
            }
         }
      }
      return serviceItems + memberItems
   }
}
