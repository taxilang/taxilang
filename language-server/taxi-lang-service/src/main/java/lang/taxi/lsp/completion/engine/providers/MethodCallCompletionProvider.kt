package lang.taxi.lsp.completion.engine.providers

import lang.taxi.TaxiParser
import lang.taxi.functions.Function
import lang.taxi.lsp.completion.engine.CompletionContext
import lang.taxi.lsp.completion.engine.CompletionRuleProvider
import lang.taxi.lsp.completion.toMarkup
import lang.taxi.searchUpForRule
import lang.taxi.types.Arrays
import lang.taxi.types.PrimitiveType
import lang.taxi.types.Type
import lang.taxi.types.TypeArgument
import org.antlr.v4.runtime.ParserRuleContext
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.CompletionItemKind
import org.eclipse.lsp4j.InsertTextFormat

/**
 * Completes method-style extension function calls on an expression receiver:
 *
 * ```
 * given { s: String = "hello" }
 * find { s.<caret> }        -> trim / upperCase / indexOf / ... (extension functions applicable to String)
 * find { s.tr<caret> }      -> same list; the client filters by the typed `tr` prefix
 * ```
 *
 * A dot after an identifier is syntactically ambiguous with a namespace-qualified type name
 * (`demo.<caret>` wants the type list) - the two parse identically, so the tree alone cannot decide.
 * The disambiguation is semantic: this provider claims the caret only when the receiver identifier
 * resolves to a variable in scope (a named `given`-block fact), and [TypeAndFunctionCompletionProvider]
 * stands down in exactly that case (via [isMethodCallReceiverSlot]) so its full type list does not
 * drown the method list. When the receiver does not resolve, this provider declines and the generic
 * type list is served as before.
 *
 * Offered functions are the document's extension functions whose receiver (first) parameter accepts
 * the resolved type: an exact/inherited match (so `FirstName inherits String` gets the String
 * methods), an `Any` receiver, or an unresolved generic receiver (e.g. `equals(A, B)`). Array
 * receivers (`sum`, `map`, ...) are offered only when the variable's declared type is an array.
 *
 * Follow-ups (currently declined, falling back to existing behaviour): chained receivers
 * (`s.trim().<caret>` parses the receiver into a dotted function call) and projection-scope field
 * receivers (`find { Film } as { x : title.<caret> }`).
 */
class MethodCallCompletionProvider : CompletionRuleProvider {

   override val attachmentPoints: List<Class<out ParserRuleContext>> = listOf(
      TaxiParser.IdentifierContext::class.java,
      TaxiParser.QualifiedNameContext::class.java,
   )

   override fun canProvideFor(context: CompletionContext, node: ParserRuleContext): Boolean =
      context.methodCallReceiverType(node) != null

   override fun provide(context: CompletionContext, node: ParserRuleContext): List<CompletionItem> {
      val receiver = context.methodCallReceiverType(node) ?: return emptyList()
      return context.compilationResult.documentOrEmpty.functions
         .filter { function -> function.isExtension && receiver.accepts(function.receiverType!!) }
         .map { function -> buildMethodItem(function) }
   }

   private fun buildMethodItem(function: Function): CompletionItem {
      val name = function.toQualifiedName().typeName
      // The receiver binds the first parameter, so the method-style call only takes the rest.
      val remainingParams = function.parameters.drop(1)
      val signature = remainingParams.joinToString(", ") { param ->
         val paramName = param.name.takeIf { it.isNotBlank() }
         val typeName = displayTypeName(param.type)
         if (paramName != null) "$paramName: $typeName" else typeName
      }.let { params -> "$name($params): ${displayTypeName(function.returnType ?: PrimitiveType.ANY)}" }

      return CompletionItem(name).apply {
         kind = CompletionItemKind.Method
         detail = signature
         documentation = listOfNotNull(signature, function.typeDoc).joinToString("\n\n").toMarkup()
         if (remainingParams.isEmpty()) {
            insertText = "$name()"
         } else {
            insertText = "$name($0)"
            insertTextFormat = InsertTextFormat.Snippet
         }
      }
   }
}

/**
 * True when the caret sits after a `.` on a receiver that resolves to an in-scope variable - the slot
 * owned by [MethodCallCompletionProvider], where the generic type/function provider must stand down.
 */
internal fun CompletionContext.isMethodCallReceiverSlot(node: ParserRuleContext): Boolean =
   methodCallReceiverType(node) != null

/** The declared type of a method-call receiver, [isArray] tracking a `Type[]` declaration. */
internal class ReceiverType(private val type: Type, private val isArray: Boolean) {
   /** Whether an extension function whose receiver (first) parameter is [receiverParameter] applies. */
   fun accepts(receiverParameter: Type): Boolean = when {
      // An unresolved generic receiver (`declare function <A,B> equals(A, B)...`) accepts anything.
      receiverParameter is TypeArgument -> true
      isArray -> Arrays.isArray(receiverParameter.toQualifiedName()) ||
         receiverParameter.qualifiedName == PrimitiveType.ANY.qualifiedName

      else -> type.inheritsFrom(receiverParameter, considerTypeParameters = false)
   }
}

/**
 * Resolves the type of the receiver expression when the caret is in a method-call position
 * (`receiver.<caret>` / `receiver.partial<caret>`), or null when it is not.
 *
 * Mid-keystroke the dangling dot breaks the parse (the caret lands on the receiver identifier
 * itself, or on the partial name inside a dotted qualified name), so the receiver is read back from
 * the source text and resolved against the enclosing query's named `given`-block facts - the parse
 * tree around the dot cannot be trusted, but the given block is intact.
 */
internal fun CompletionContext.methodCallReceiverType(node: ParserRuleContext): ReceiverType? {
   val line = lineTextBeforeCaret ?: return null
   // `receiver.` or `receiver.partial`, anchored at the caret. The receiver must be a simple
   // identifier: a preceding `.` means a chain (`a.b.<caret>`) whose prefix this cannot resolve.
   val match = RECEIVER_BEFORE_CARET.find(line) ?: return null
   if (match.range.first > 0 && line[match.range.first - 1] == '.') return null
   val receiverName = match.groupValues[1]

   val queryBody = node.searchUpForRule<TaxiParser.QueryBodyContext>() ?: return null
   val declaredType = queryBody.givenBlock()?.factList()?.fact()
      ?.mapNotNull { it.factDeclaration() }
      ?.firstOrNull { it.variableName()?.identifier()?.text == receiverName }
      ?.typeReference() ?: return null

   val typeText = declaredType.text.trim()
   val isArray = typeText.endsWith("[]")
   val baseTypeText = typeText.removeSuffix("[]")

   val type = resolveTypeByName(baseTypeText, node) ?: return null
   return ReceiverType(type, isArray)
}

private val RECEIVER_BEFORE_CARET = Regex("""([A-Za-z_][A-Za-z0-9_]*)\s*\.\s*([A-Za-z_][A-Za-z0-9_]*)?$""")

private fun CompletionContext.resolveTypeByName(name: String, node: ParserRuleContext): Type? {
   if (PrimitiveType.isPrimitiveType(name)) {
      return PrimitiveType.fromDeclaration(name)
   }
   // Expand imports/namespace against the symbol table, then look the name up in the current
   // (possibly partially-compiled) document, falling back to the last successful compilation.
   val qualifiedName = compilationResult.compiler.lookupSymbolByName(name, node).getOrNull() ?: name
   return listOfNotNull(compilationResult.document, lastSuccessfulCompilation?.document)
      .firstOrNull { it.containsType(qualifiedName) }
      ?.type(qualifiedName)
}
