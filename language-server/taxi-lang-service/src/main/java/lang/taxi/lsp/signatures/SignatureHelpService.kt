package lang.taxi.lsp.signatures

import lang.taxi.Compiler
import lang.taxi.TaxiParser.AnnotationContext
import lang.taxi.TaxiParser.FieldTypeDeclarationContext
import lang.taxi.TaxiParser.FunctionCallContext
import lang.taxi.TaxiParser.IdentifierContext
import lang.taxi.TaxiParser.MethodCallContext
import lang.taxi.compiler.SymbolKind
import lang.taxi.expressions.Expression
import lang.taxi.functions.Function
import lang.taxi.lsp.CompilationResult
import lang.taxi.lsp.completion.toMarkupOrEmpty
import lang.taxi.searchUpForRule
import lang.taxi.types.AnnotationType
import lang.taxi.types.ArrayType
import lang.taxi.types.LambdaExpressionType
import lang.taxi.types.QualifiedName
import lang.taxi.types.Type
import lang.taxi.types.TypeArgument
import org.antlr.v4.runtime.ParserRuleContext
import org.antlr.v4.runtime.Token
import org.antlr.v4.runtime.tree.TerminalNode
import org.eclipse.lsp4j.ParameterInformation
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.SignatureHelp
import org.eclipse.lsp4j.SignatureHelpParams
import org.eclipse.lsp4j.SignatureInformation
import java.util.concurrent.CompletableFuture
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
         is Function -> getFunctionSignatureInformation(importableToken, token, callSite.parameterOffset, params.position)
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
      val activeParam = min(calculateAnnotationActiveParamIndex(token, position), params.size - 1)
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
      parameterOffset: Int,
      position: Position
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
         calculateFunctionActiveParamIndex(token, position) + parameterOffset,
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

   private fun calculateFunctionActiveParamIndex(token: ParserRuleContext, position: Position): Int {
      // The active parameter is the number of argument separators before the caret in the
      // enclosing call. Counting separators (rather than locating the argument node at the
      // caret) stays correct mid-typing, when the argument being typed hasn't parsed yet:
      // eg `left("a", <caret>)`.
      val argumentList = when (val call = token.searchUpForRule(
         listOf(FunctionCallContext::class.java, MethodCallContext::class.java)
      )) {
         is FunctionCallContext -> call.argumentList()
         is MethodCallContext -> call.argumentList()
         else -> null
      } ?: return 0
      return separatorsBeforeCaret(argumentList, position)
   }

   private fun calculateAnnotationActiveParamIndex(token: ParserRuleContext, position: Position): Int {
      val pairs = token.searchUpForRule<AnnotationContext>()?.elementValuePairs() ?: return 0
      return separatorsBeforeCaret(pairs, position)
   }

   /** Counts the `,` separators of [list] that sit before the caret. */
   private fun separatorsBeforeCaret(list: ParserRuleContext, position: Position): Int {
      return (0 until list.childCount)
         .map { list.getChild(it) }
         .filterIsInstance<TerminalNode>()
         .count { it.symbol.text == "," && it.symbol.isBefore(position) }
   }

   /** True when this token starts before [position]. LSP lines are 0-based; token lines are 1-based. */
   private fun Token.isBefore(position: Position): Boolean {
      val tokenLine = line - 1
      return tokenLine < position.line || (tokenLine == position.line && charPositionInLine < position.character)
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

      // Look the name up as the kind of symbol the call site can actually be: an annotation for
      // `@Foo(...)`, a function everywhere else. Looking a function up as a type finds nothing.
      val symbolKind = if (foundRule is AnnotationContext) SymbolKind.ANNOTATION else SymbolKind.FUNCTION

      fun resolve(text: String): String? =
         compiler.lookupSymbolByName(text, tokenWithFunctionName, symbolKind).getOrNull()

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
}
