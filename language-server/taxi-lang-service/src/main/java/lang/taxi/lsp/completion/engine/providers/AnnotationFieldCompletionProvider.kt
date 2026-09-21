package lang.taxi.lsp.completion.engine.providers

import lang.taxi.TaxiParser
import lang.taxi.compiler.SymbolKind
import lang.taxi.expressions.Expression
import lang.taxi.lsp.CompilationResult
import lang.taxi.lsp.completion.CompilationResultTypeRepository
import lang.taxi.lsp.completion.CompletionDecorator
import lang.taxi.lsp.completion.TypeCompletionBuilder
import lang.taxi.lsp.completion.TypeRepository
import lang.taxi.lsp.completion.toMarkup
import lang.taxi.lsp.completion.engine.CompletionContext
import lang.taxi.lsp.completion.engine.CompletionRuleProvider
import lang.taxi.searchUpForRule
import lang.taxi.types.EnumType
import lang.taxi.types.PrimitiveType
import lang.taxi.types.Type
import org.antlr.v4.runtime.ParserRuleContext
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.CompletionItemKind
import org.eclipse.lsp4j.InsertTextFormat

/**
 * Completes inside an annotation's argument list:
 *
 *  - `@Foo(<caret>)`        -> the annotation's field names (with a `name = ` insert affordance)
 *  - `@Foo(bar = <caret>)`  -> the values valid for that field's type (enum values / booleans)
 *
 * `ElementValuePairContext` is always a field-name position, accepted unconditionally. For the other
 * generic positions ([DEFAULT_GENERIC_CONTEXT_CLASSES]) the provider accepts only when the caret is
 * inside the annotation's parentheses ([isInsideAnnotationParens]).
 *
 * A field VALUE position is detected by an enclosing [TaxiParser.ElementValueContext] rather than by
 * matching the cursor node's exact class: mid-typing a value (`bar = U<caret>`) the innermost node is
 * an identifier nested inside the element value, not the element value itself.
 */
class AnnotationFieldCompletionProvider(
   private val typeCompletionBuilder: TypeCompletionBuilder
) : CompletionRuleProvider {
   override val attachmentPoints: List<Class<out ParserRuleContext>> =
      listOf(TaxiParser.ElementValuePairContext::class.java) + DEFAULT_GENERIC_CONTEXT_CLASSES

   override fun canProvideFor(context: CompletionContext, node: ParserRuleContext): Boolean {
      if (node is TaxiParser.ElementValuePairContext) return true
      return context.isInsideAnnotationParens(node)
   }

   override fun provide(context: CompletionContext, node: ParserRuleContext): List<CompletionItem> {
      val elementValue = node.searchUpForRule<TaxiParser.ElementValueContext>()
      return if (elementValue != null) {
         provideAnnotationFieldValueCompletions(elementValue, context.decorators, context.compilationResult)
      } else {
         provideAnnotationFieldCompletions(node, context.compilationResult)
      }
   }

   /**
    * The field names of the annotation being applied, each offered with a trailing " = " (a `"$0"`
    * snippet for STRING fields).
    */
   private fun provideAnnotationFieldCompletions(
      node: ParserRuleContext,
      compilationResult: CompilationResult
   ): List<CompletionItem> {
      val annotationCtx = node.searchUpForRule<TaxiParser.AnnotationContext>() ?: return emptyList()
      return compilationResult.compiler.lookupSymbolByName(
         annotationCtx.qualifiedName().text,
         annotationCtx.qualifiedName(),
         SymbolKind.ANNOTATION
      ).map { annotationName ->
         val annotationType = compilationResult.document?.annotation(annotationName)
            ?: return emptyList()
         annotationType.fields.map { field ->
            val completionText = field.name + " = "
            CompletionItem(completionText).apply {
               insertText = when (field.type.basePrimitive) {
                  PrimitiveType.STRING -> """${field.name} =  "$0" """
                  else -> completionText
               }
               insertTextFormat = InsertTextFormat.Snippet
               val optionalPrefix = if (field.nullable) "(Optional) " else ""
               val defaultPrefix = if (field.accessor != null && field.accessor is Expression) {
                  val default = (field.accessor as Expression).asTaxi()
                  "Default: $default "
               } else ""
               detail = optionalPrefix + defaultPrefix + field.type.toQualifiedName().typeName
               // The field's typedoc (markdown), mirroring how signature help renders parameter docs.
               documentation = field.typeDoc.toMarkup()
            }
         }
      }.getOrNull() ?: emptyList()
   }

   /**
    * The values valid for the field currently being assigned inside an annotation (enum values for
    * an enum-typed field, `true`/`false` for a boolean one).
    */
   private fun provideAnnotationFieldValueCompletions(
      node: TaxiParser.ElementValueContext,
      decorators: List<CompletionDecorator>,
      compilationResult: CompilationResult
   ): List<CompletionItem> {
      val typeRepository = CompilationResultTypeRepository(compilationResult, null)
      val annotationContext = node.searchUpForRule<TaxiParser.AnnotationContext>() ?: return emptyList()
      val annotationName = compilationResult.compiler.lookupSymbolByName(
         annotationContext.qualifiedName().text,
         annotationContext.qualifiedName(),
         SymbolKind.ANNOTATION
      ).getOrNull() ?: return emptyList()
      if (compilationResult.document?.containsType(annotationName) != true) {
         return emptyList()
      }
      val annotation = compilationResult.document!!.annotation(annotationName)
      val fieldBeingDeclared =
         node.searchUpForRule<TaxiParser.ElementValuePairContext>()?.identifier()?.text ?: return emptyList()
      val field = annotation.fields.firstOrNull { it.name == fieldBeingDeclared } ?: return emptyList()
      return completionsForType(typeRepository, field.type, decorators)
   }

   private fun completionsForType(
      typeRepository: TypeRepository,
      type: Type,
      decorators: List<CompletionDecorator>
   ): List<CompletionItem> {
      return when (type) {
         is EnumType -> provideEnumCompletions(typeRepository, type.qualifiedName, decorators)
         PrimitiveType.BOOLEAN -> listOf(true, false).map {
            CompletionItem(it.toString()).apply {
               kind = CompletionItemKind.Value
               insertText = it.toString()
            }
         }

         else -> emptyList()
      }
   }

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
