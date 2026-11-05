package lang.taxi.lsp.completion.engine.providers

import lang.taxi.TaxiParser
import lang.taxi.lsp.completion.TypeCompletionBuilder
import lang.taxi.lsp.completion.engine.CompletionContext
import lang.taxi.lsp.completion.engine.CompletionRuleProvider
import lang.taxi.lsp.completion.toMarkup
import lang.taxi.services.ServiceMember
import lang.taxi.types.Arrays
import lang.taxi.types.QualifiedName
import lang.taxi.types.StreamType
import lang.taxi.types.Type
import org.antlr.v4.runtime.ParserRuleContext
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.CompletionItemKind

/**
 * Completes the target of a mutating `call`:
 *
 *  - `find { Film } call <caret>`               -> the services (from the [QueryCompletionDataSource]).
 *  - `call FilmService::<caret>`                -> that service's write operations (the only operations
 *                                                  a `call` accepts), labelled by member name with the
 *                                                  signature + typedoc as detail/doc.
 *
 * An intact `call Svc::op` parses to a [TaxiParser.MutationContext], but the half-typed `Svc::<caret>`
 * reparses as an `expressionGroup memberReference`, so the provider attaches to both the mutation node
 * (service list, while no target is chosen) and the member reference node (member list), resolving the
 * service from whichever shape the LHS landed in. It also serves the member references inside
 * `using { Svc::<caret> }`, where every callable member (not just write operations) is offered.
 */
class QueryCallCompletionProvider(
   private val typeCompletionBuilder: TypeCompletionBuilder
) : CompletionRuleProvider {
   override val attachmentPoints: List<Class<out ParserRuleContext>> = listOf(
      TaxiParser.MutationContext::class.java,
      TaxiParser.MemberReferenceContext::class.java,
   )

   override fun canProvideFor(context: CompletionContext, node: ParserRuleContext): Boolean =
      when (node) {
         // `call <caret>` - still choosing the service (no member reference typed yet).
         is TaxiParser.MutationContext -> node.memberReference() == null
         // `Svc::<caret>` - the LHS resolves to a service and the caret is still typing the member.
         is TaxiParser.MemberReferenceContext ->
            context.serviceForMemberReference(node) != null && context.caretIsTypingMemberReference(node)

         else -> false
      }

   override fun provide(context: CompletionContext, node: ParserRuleContext): List<CompletionItem> =
      when (node) {
         is TaxiParser.MutationContext -> serviceItems(context)
         is TaxiParser.MemberReferenceContext ->
            context.serviceForMemberReference(node)?.let { service ->
               val members = if (context.isInsideServiceRestrictions(node)) {
                  context.queryDataSource.callableMembers(service)
               } else {
                  // Outside `using { }` / `excluding { }`, a `Svc::member` reference is the target of a
                  // `call`, which only accepts write operations.
                  context.queryDataSource.writeOperations(service)
               }
               memberItems(members)
            } ?: emptyList()

         else -> emptyList()
      }

   private fun serviceItems(context: CompletionContext): List<CompletionItem> =
      context.queryDataSource.services().map { service ->
         typeCompletionBuilder.buildCompletionItem(service, service.toQualifiedName(), context.decorators)
      }

   private fun memberItems(members: List<ServiceMember>): List<CompletionItem> =
      members.map { member ->
         CompletionItem(member.name).apply {
            kind = CompletionItemKind.Method
            insertText = member.name
            detail = memberSignature(member)
            documentation = listOfNotNull(memberSignature(member), member.typeDoc)
               .joinToString("\n\n")
               .toMarkup()
         }
      }
}

/** A readable `name(param: Type, ...): ReturnType` signature for a service member. */
internal fun memberSignature(member: ServiceMember): String {
   val params = member.parameters.joinToString(", ") { param ->
      val name = param.name.takeIf { it.isNotBlank() }
      val type = displayTypeName(param.type)
      if (name != null) "$name: $type" else type
   }
   return "${member.name}($params): ${displayTypeName(member.returnType)}"
}

/** Short type name, rendering `Foo[]` / `Foo` for array / stream wrappers (as [TypeCompletionBuilder] does). */
internal fun displayTypeName(type: Type): String {
   val name: QualifiedName = type.toQualifiedName()
   return when {
      Arrays.isArray(name) && name.parameters.isNotEmpty() -> name.parameters[0].typeName + "[]"
      StreamType.isStreamTypeName(name) && name.parameters.isNotEmpty() -> name.parameters[0].typeName
      else -> name.typeName
   }
}
