package lang.taxi.lsp.signatures

import lang.taxi.Compiler
import lang.taxi.TaxiParser.AnnotationContext
import lang.taxi.TaxiParser.ArgumentContext
import lang.taxi.TaxiParser.ArgumentListContext
import lang.taxi.TaxiParser.ElementValuePairContext
import lang.taxi.TaxiParser.FieldTypeDeclarationContext
import lang.taxi.TaxiParser.FunctionCallContext
import lang.taxi.TaxiParser.IdentifierContext
import lang.taxi.TaxiParser.MethodCallContext
import lang.taxi.expressions.Expression
import lang.taxi.functions.Function
import lang.taxi.lsp.CompilationResult
import lang.taxi.lsp.completion.toMarkupOrEmpty
import lang.taxi.lsp.utils.asRange
import lang.taxi.lsp.utils.contains
import lang.taxi.lsp.utils.isBefore
import lang.taxi.searchUpForRule
import lang.taxi.types.AnnotationType
import lang.taxi.types.ArrayType
import lang.taxi.types.LambdaExpressionType
import lang.taxi.types.QualifiedName
import lang.taxi.types.Type
import lang.taxi.types.TypeArgument
import org.antlr.v4.runtime.ParserRuleContext
import org.eclipse.lsp4j.ParameterInformation
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.SignatureHelp
import org.eclipse.lsp4j.SignatureHelpParams
import org.eclipse.lsp4j.SignatureInformation
import java.util.concurrent.CompletableFuture
import kotlin.math.max
import kotlin.math.min

class SignatureHelpService {
   fun getSignatureHelp(
      lastCompilationResult: CompilationResult,
      lastSuccessfulCompilation: CompilationResult?,
      params: SignatureHelpParams
   ): CompletableFuture<SignatureHelp> {
      val empty = CompletableFuture.completedFuture(SignatureHelp())
      val schema = lastCompilationResult.document ?: return empty
      val token = lastCompilationResult.getEnclosingToken(params.textDocument, params.position)
         ?: return empty

      val compiler = lastCompilationResult.compiler
      val callSite = findCallSites(token, compiler)
         .firstOrNull { schema.containsImportable(it.symbolText) }
         ?: return empty
      val importableToken = schema.importableToken(callSite.symbolText)

      val (signatureInformation, activeParameter) = when (importableToken) {
         is Function -> getFunctionSignatureInformation(importableToken, token, callSite.parameterOffset)
         is AnnotationType -> getAnnotationSignatureInformation(importableToken, token, params.position)
         else -> return empty
      }

      return CompletableFuture.completedFuture(SignatureHelp(listOf(signatureInformation), 0, activeParameter))
   }

   private fun getAnnotationSignatureInformation(
      annotationType: AnnotationType,
      token: ParserRuleContext,
      position: Position
   ): Pair<SignatureInformation, Int> {

      val params = annotationType.fields.map { field ->
         val nullable = if (field.nullable) "?" else ""
         val defaultValue = when (field.accessor) {
            is Expression -> (field.accessor as Expression).asTaxi()
            else -> null
         }?.let { " = $it" } ?: ""
         val label = "${field.name}: ${field.type.toQualifiedName().typeName}$nullable$defaultValue"

         ParameterInformation(
            label,
            field.typeDoc.toMarkupOrEmpty()
         )
      }
      val label = signatureLabel(annotationType.toQualifiedName(), params)
      val activeParam = calculateAnnotationActiveParamIndex(token, position)
      return SignatureInformation(
         label,
         annotationType.typeDoc.toMarkupOrEmpty(),
         params
      ) to activeParam
   }

   private fun signatureLabel(name: QualifiedName, params: List<ParameterInformation>): String {
      return name.typeName + "(${params.joinToString(", ") { it.label.left }})"
   }

   private fun getFunctionSignatureInformation(
      function: Function,
      token: ParserRuleContext,
      parameterOffset: Int
   ): Pair<SignatureInformation, Int> {
      val parameters = function.parameters.map { param ->
         val label = if (param.name != null) {
            "${param.name}: ${typeLabel(param.type)}"
         } else {
            typeLabel(param.type)
         }

         ParameterInformation(
            label,
            param.typeDoc.toMarkupOrEmpty()
         )
      }

      val label = signatureLabel(function.toQualifiedName(), parameters)

      val activeParam = min(
         calculateFunctionActiveParamIndex(token) + parameterOffset,
         parameters.size - 1
      )
      return SignatureInformation(
         label,
         function.typeDoc.toMarkupOrEmpty(),
         parameters
      ) to activeParam
   }


   /**
    * A parameter type rendered as it would be written in a function declaration:
    * type arguments by their declared name (`T`), arrays as `T[]`, lambdas as `(T) -> A`.
    */
   private fun typeLabel(type: Type): String = when (type) {
      is TypeArgument -> type.declaredName
      is ArrayType -> "${typeLabel(type.memberType)}[]"
      is LambdaExpressionType ->
         "(${type.parameterTypes.joinToString(", ") { typeLabel(it) }}) -> ${typeLabel(type.returnType)}"

      else -> type.toQualifiedName().typeName
   }

   private fun calculateFunctionActiveParamIndex(token: ParserRuleContext): Int {
      // No argument at the cursor yet (eg., the caret is inside empty parens) means
      // the user is about to type the first argument.
      val thisArg = token.searchUpForRule<ArgumentContext>() ?: return 0
      val list = token.searchUpForRule<ArgumentListContext>() ?: return 0

      return max(0, list.argument().indexOf(thisArg))
   }

   /**
    * A candidate resolution of the call expression enclosing the cursor.
    *
    * [parameterOffset] is the number of declared parameters already bound by the call syntax:
    * a method-style call on an extension function (eg., `numbers.max(...)`) binds the
    * function's first parameter to the receiver, so parameter hints start from the second.
    */
   private data class CallSite(val symbolText: String, val parameterOffset: Int)

   private fun findCallSites(token: ParserRuleContext, compiler: Compiler): List<CallSite> {
      // We need to find the start of the function.
      // Because of the parse tree, it could be a few different things.
      // Search up until we find one of the possible valid starts.
      val foundRule = token.searchUpForRule(
         listOf(
            FunctionCallContext::class.java,
            MethodCallContext::class.java,
            AnnotationContext::class.java
         )
      )

      val tokenWithFunctionName = when (foundRule) {
         is FieldTypeDeclarationContext -> {
            // This is a function where no params are present yet.
            // eg: firstName : left()
            // The grammar doesn't know if it's a param constraint eg: `FirstName( a == b )`
            // or a function
            foundRule.typeExpression().nullableTypeReference()
         }

         is IdentifierContext -> foundRule
         is FunctionCallContext -> foundRule.qualifiedName()
         is MethodCallContext -> foundRule.identifier()
         is AnnotationContext -> foundRule.qualifiedName()
         null -> {
            // Depending on the tree, a function call can be interpreted as a constraint on a type.
            // eg:  left(a) looks a lot like Person(FirstName == 2)
            // That's why we end up here.
            token.searchUpForRule<FieldTypeDeclarationContext>()?.typeExpression()?.nullableTypeReference()
         }

         else -> null
      } ?: return emptyList()

      fun resolve(text: String): String? =
         compiler.lookupSymbolByName(text, tokenWithFunctionName).getOrNull()

      val nameText = tokenWithFunctionName.text
      val candidates = mutableListOf<CallSite>()
      resolve(nameText)?.let { symbol ->
         candidates.add(CallSite(symbol, parameterOffset = if (foundRule is MethodCallContext) 1 else 0))
      }
      // A dotted call name may be a method-style extension call, where the prefix is the
      // receiver expression: eg `numbers.max(...)` invokes max(collection, callback) with
      // `numbers` bound to `collection`. Resolve the final segment as the function name.
      if (nameText.contains(".")) {
         resolve(nameText.substringAfterLast("."))?.let { symbol ->
            candidates.add(CallSite(symbol, parameterOffset = 1))
         }
      }
      return candidates
   }

   companion object {
      fun calculateAnnotationActiveParamIndex(token: ParserRuleContext, position: Position): Int {
         val annotation = token.searchUpForRule<AnnotationContext>() ?: return -1;
         val thisParam = token.searchUpForRule<ElementValuePairContext>() ?: return  -1;
         val index = annotation.elementValuePairs().elementValuePair().indexOf(thisParam)

         val paramRange = thisParam.asRange()

         // If the cursor is just before or after the current param, then use the next one.
         // This happens if the user hasn't started typing the next param yet
         return when {
            paramRange.contains(position) -> index
            position.isBefore(paramRange.start) -> max(0, index -1)
            else -> min(annotation.elementValuePairs().elementValuePair().size, index + 1)
         }
      }
   }
}
