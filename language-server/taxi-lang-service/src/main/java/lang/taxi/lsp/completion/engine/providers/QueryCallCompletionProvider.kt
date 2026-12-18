package lang.taxi.lsp.completion.engine.providers

import lang.taxi.TaxiParser
import lang.taxi.lsp.completion.TypeCompletionBuilder
import lang.taxi.lsp.completion.engine.CompletionContext
import lang.taxi.lsp.completion.engine.CompletionRuleProvider
import lang.taxi.lsp.completion.toMarkup
import lang.taxi.ontology.Intent
import lang.taxi.ontology.Relationship
import lang.taxi.services.Parameter
import lang.taxi.services.Service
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
 *  - `find { Film } call <caret>`               -> the services and intents (from the [QueryCompletionDataSource]).
 *  - `call FilmService::<caret>`                -> that service's callable members (operations, query
 *                                                  operations, streams, tables), labelled by member
 *                                                  name with the signature + typedoc as detail/doc.
 *
 * An intact `call Svc::op` parses to a [TaxiParser.MutationContext], but the half-typed `Svc::<caret>`
 * reparses as an `expressionGroup memberReference`, so the provider attaches to both the mutation node
 * (service list, while no target is chosen) and the member reference node (member list), resolving the
 * service from whichever shape the LHS landed in. It also serves the member references inside
 * `using { Svc::<caret> }`.
 */
class QueryCallCompletionProvider(
   private val typeCompletionBuilder: TypeCompletionBuilder
) : CompletionRuleProvider {
   override val attachmentPoints: List<Class<out ParserRuleContext>> = listOf(
      TaxiParser.MutationContext::class.java,
      TaxiParser.MemberReferenceContext::class.java,
      TaxiParser.OperationInvocationContext::class.java,
   )

   override fun canProvideFor(context: CompletionContext, node: ParserRuleContext): Boolean =
      when (node) {
         // `call <caret>` - still choosing the service or intent (no member reference typed yet).
         is TaxiParser.MutationContext -> node.memberReference() == null
         // `Svc::<caret>` - the LHS resolves to a service and the caret is still typing the member.
         // `Svc::op<caret>(args)` - a complete call, with the caret on the operation's name.
         is TaxiParser.MemberReferenceContext, is TaxiParser.OperationInvocationContext ->
            context.serviceForMemberReference(node) != null && context.caretIsTypingMemberReference(node)

         else -> false
      }

   override fun provide(context: CompletionContext, node: ParserRuleContext): List<CompletionItem> =
      when (node) {
         is TaxiParser.MutationContext -> serviceItems(context) + intentItems(context)
         is TaxiParser.MemberReferenceContext, is TaxiParser.OperationInvocationContext ->
            context.serviceForMemberReference(node)?.let { memberItems(context, it) } ?: emptyList()

         else -> emptyList()
      }

   private fun serviceItems(context: CompletionContext): List<CompletionItem> =
      context.queryDataSource.services().map { service ->
         typeCompletionBuilder.buildCompletionItem(service, service.toQualifiedName(), context.decorators)
      }

   private fun intentItems(context: CompletionContext): List<CompletionItem> =
      context.queryDataSource.intents().map { intent ->
         typeCompletionBuilder.buildCompletionItem(intent, intent.toQualifiedName(), context.decorators)
      }

   private fun memberItems(context: CompletionContext, service: Service): List<CompletionItem> =
      context.queryDataSource.callableMembers(service).map { serviceMemberCompletionItem(it) }
}

/** A completion item for a service member, labelled by its name, with its signature and docs. */
internal fun serviceMemberCompletionItem(member: ServiceMember): CompletionItem =
   CompletionItem(member.name).apply {
      kind = CompletionItemKind.Method
      insertText = member.name
      detail = memberSignature(member)
      documentation = listOfNotNull(memberSignature(member), member.typeDoc)
         .joinToString("\n\n")
         .toMarkup()
   }

/** A readable `name(param: Type, ...): ReturnType` signature for a service member. */
internal fun memberSignature(member: ServiceMember): String {
   return "${member.name}(${parameterList(member.parameters)}): ${displayTypeName(member.returnType)}"
}

/** A readable `write intent Purchase(request: ProductRequest): Confirmation` signature for an intent. */
internal fun intentSignature(intent: Intent): String {
   val scope = intent.scope?.let { "${it.token} " } ?: ""
   val returnType = intent.returnType?.let { ": ${displayTypeName(it)}" } ?: ""
   return "${scope}intent ${intent.toQualifiedName().typeName}(${parameterList(intent.parameters)})$returnType"
}

/**
 * A readable `relationship worksFor: Person -> LegalEntity?` signature for a relationship.
 * The source and target are left out when the relationship doesn't declare them (eg: `relationship isIssuedBy -> Issuer[]`).
 */
internal fun relationshipSignature(relationship: Relationship): String {
   val source = relationship.source?.let { ": " + displayTypeName(it) } ?: ""
   val target = relationship.declaredTarget?.let { " -> $it" } ?: ""
   return "relationship ${relationship.toQualifiedName().typeName}$source$target"
}

private fun parameterList(parameters: List<Parameter>): String {
   return parameters.joinToString(", ") { param ->
      val name = param.name.takeIf { it.isNotBlank() }
      val type = displayTypeName(param.type)
      if (name != null) "$name: $type" else type
   }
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
