package lang.taxi.compiler.ontology

import arrow.core.Either
import arrow.core.flatMap
import arrow.core.left
import arrow.core.right
import lang.taxi.CompilationError
import lang.taxi.ErrorCodes
import lang.taxi.Errors
import lang.taxi.Namespace
import lang.taxi.TaxiParser.IntentDeclarationContext
import lang.taxi.TaxiParser.OperationParameterContext
import lang.taxi.compiler.TokenProcessor
import lang.taxi.compiler.reportAndRemoveErrorList
import lang.taxi.ontology.Intent
import lang.taxi.ontology.IntentDefinition
import lang.taxi.parameters
import lang.taxi.services.OperationScope
import lang.taxi.services.Parameter
import lang.taxi.toCompilationUnit
import lang.taxi.types.Type
import lang.taxi.utils.createCompilationError

/**
 * Compiles an `intent` declaration, eg: `write intent Purchase(request: ProductRequest): PurchaseConfirmation`
 *
 * An intent is written like an operation without a service, and is compiled with the same
 * parameter and contract parsing as operations.
 */
class IntentCompiler(private val tokenProcessor: TokenProcessor) {

   fun compileIntent(
      namespace: Namespace,
      qualifiedName: String,
      ctx: IntentDeclarationContext
   ): Either<List<CompilationError>, Intent> {
      val signature = ctx.operationSignature()
      if (signature.typeArguments() != null) {
         return signature.typeArguments().createCompilationError("Intents do not support type arguments")
      }
      val intentName = signature.identifier().text

      val parameters = signature.parameters().mapIndexed { index, parameterContext ->
         requireSupportedParameterForm(intentName, parameterContext).flatMap {
            tokenProcessor.parseParameter(
               namespace,
               parameterContext,
               paramIndex = index,
               activeScopes = emptyList(),
               permitConcepts = true
            )
         }.flatMap { parameter -> requireValidInputType(intentName, parameter, parameterContext) }
      }.reportAndRemoveErrorList(tokenProcessor.errors)
      tokenProcessor.errors.addAll(duplicateInputErrors(intentName, parameters, ctx))

      val returnTypeReference = signature.operationReturnType()?.typeReference()
      val returnType: Either<List<CompilationError>, Type?> = if (returnTypeReference == null) {
         null.right()
      } else {
         tokenProcessor.parseType(namespace, returnTypeReference).flatMap { returnType ->
            if (isScalarEnumOrConcept(returnType)) {
               returnType.right()
            } else {
               listOf(
                  Errors.withCode(
                     ErrorCodes.INTENT_OUTPUT_INVALID_TYPE,
                     "Intent $intentName returns ${returnType.toQualifiedName().shortDisplayName}, which isn't permitted. Intents must return a scalar type, an enum or a concept, or return nothing",
                     returnTypeReference.toCompilationUnit()
                  )
               ).left()
            }
         }
      }

      return returnType.flatMap { resolvedReturnType ->
         val contract = if (resolvedReturnType == null) {
            null.right()
         } else {
            tokenProcessor.parseOperationContract(signature, parameters, resolvedReturnType)
         }
         contract.map { resolvedContract ->
            val definition = IntentDefinition(
               scope = ctx.operationScope()?.let { OperationScope.forToken(it.text) },
               parameters = parameters,
               returnType = resolvedReturnType,
               contract = resolvedContract,
               annotations = tokenProcessor.collateAnnotations(ctx.annotation() + signature.annotation()),
               typeDoc = tokenProcessor.parseTypeDoc(ctx.typeDoc()),
               compilationUnit = ctx.toCompilationUnit()
            )
            tokenProcessor.typeSystem.register(Intent(qualifiedName, definition))
         }
      }
   }

   /**
    * Intent parameters are just types.  Lambdas, varargs, default values and constraints aren't supported.
    */
   private fun requireSupportedParameterForm(
      intentName: String,
      parameterContext: OperationParameterContext
   ): Either<List<CompilationError>, OperationParameterContext> {
      val unsupportedForm = when {
         parameterContext.lambdaSignature() != null -> "lambda parameters"
         parameterContext.varargMarker() != null -> "varargs"
         parameterContext.parameterDefaultValue() != null -> "default values"
         parameterContext.expressionGroup() != null -> "parameter constraints"
         else -> null
      }
      if (unsupportedForm != null) {
         return listOf(
            Errors.withCode(
               ErrorCodes.INTENT_UNSUPPORTED_PARAMETER_FORM,
               "Intent $intentName declares a parameter using $unsupportedForm, which intents don't support. Intent parameters must be a type, optionally with a name",
               parameterContext.toCompilationUnit()
            )
         ).left()
      }
      // Unions and intersections aren't permitted as intent inputs
      if (parameterContext.nullableTypeReference()?.typeReference() == null) {
         return invalidInputType(intentName, parameterContext.nullableTypeReference().text, parameterContext)
      }
      return parameterContext.right()
   }

   private fun requireValidInputType(
      intentName: String,
      parameter: Parameter,
      parameterContext: OperationParameterContext
   ): Either<List<CompilationError>, Parameter> {
      return if (isScalarEnumOrConcept(parameter.type)) {
         parameter.right()
      } else {
         invalidInputType(intentName, parameter.type.toQualifiedName().shortDisplayName, parameterContext)
      }
   }

   private fun invalidInputType(
      intentName: String,
      typeName: String,
      parameterContext: OperationParameterContext
   ): Either<List<CompilationError>, Nothing> {
      return listOf(
         Errors.withCode(
            ErrorCodes.INTENT_INPUT_INVALID_TYPE,
            "Intent $intentName has a parameter of type $typeName, which isn't permitted. Intent parameters must be scalar types, enums or concepts. Models, unions and intersections can't be used",
            parameterContext.toCompilationUnit()
         )
      ).left()
   }

   /**
    * Each parameter of an intent must have a different type, and no parameter's type may inherit from another's.
    */
   private fun duplicateInputErrors(
      intentName: String,
      parameters: List<Parameter>,
      ctx: IntentDeclarationContext
   ): List<CompilationError> {
      return parameters.flatMapIndexed { index, parameter ->
         parameters.take(index)
            .filter { earlier -> parameter.type.inheritsFrom(earlier.type) || earlier.type.inheritsFrom(parameter.type) }
            .map { earlier ->
               Errors.withCode(
                  ErrorCodes.INTENT_DUPLICATE_INPUT_TYPE,
                  "Intent $intentName has parameters ${earlier.name} (${earlier.type.toQualifiedName().shortDisplayName}) and ${parameter.name} (${parameter.type.toQualifiedName().shortDisplayName}) with the same or related types. Each parameter of an intent must have a distinct type, and no parameter's type may inherit from another's",
                  ctx.toCompilationUnit()
               )
            }
      }
   }
}
