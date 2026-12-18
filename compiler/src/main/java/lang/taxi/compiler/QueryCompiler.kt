package lang.taxi.compiler

import arrow.core.*
import com.google.common.base.Throwables
import lang.taxi.*
import lang.taxi.TaxiParser.ServiceOrMemberReferenceContext
import lang.taxi.TaxiParser.TypeReferenceContext
import lang.taxi.accessors.Argument
import lang.taxi.accessors.ProjectionFunctionScope
import lang.taxi.compiler.fields.FieldTypeSpec
import lang.taxi.compiler.ontology.requireNotConcept
import lang.taxi.expressions.Expression
import lang.taxi.expressions.TypeExpression
import lang.taxi.mutations.Mutation
import lang.taxi.ontology.Intent
import lang.taxi.query.*
import lang.taxi.services.Operation
import lang.taxi.services.OperationScope
import lang.taxi.services.Service
import lang.taxi.services.ServiceMember
import lang.taxi.types.*
import lang.taxi.types.Annotation
import lang.taxi.utils.createInternalError
import lang.taxi.utils.flattenErrors
import lang.taxi.utils.invertEitherList
import org.antlr.v4.runtime.ParserRuleContext

internal class QueryCompiler(
   private val tokenProcessor: TokenProcessor,
   private val expressionCompiler: ExpressionCompiler
) {
   fun parseQueryBody(
      name: QualifiedName,
      parameters: List<Parameter>,
      annotations: List<Annotation>,
      docs: String?,
      ctx: TaxiParser.QueryBodyContext,
      compilationUnit: CompilationUnit
   ): Either<List<CompilationError>, TaxiQlQuery> {
      val queryDirective = when {
         ctx.queryOrMutation().queryDirective() == null && ctx.queryOrMutation().mutation() != null -> QueryMode.MUTATE

//         ctx.queryDirective().FindAll() != null -> QueryMode.FIND_ALL
//         ctx.queryDirective().FindOne() != null -> QueryMode.FIND_ONE
         //Deprecating FindAll/FindOne in favour of Find which behaves the same as FindAll
         ctx.queryOrMutation().queryDirective()?.K_Find() != null -> QueryMode.FIND_ALL
         ctx.queryOrMutation().queryDirective()?.K_Stream() != null -> QueryMode.STREAM
         ctx.queryOrMutation().queryDirective()?.K_Map() != null -> QueryMode.MAP
         else -> error("Unhandled Query Directive")
      }
      val factsOrErrors = ctx.givenBlock()?.let { parseFacts(it, parameters) } ?: emptyList<Parameter>().right()
      val queryOrErrors = factsOrErrors.flatMap { facts ->

         parseQueryBody(ctx, facts + parameters, queryDirective).flatMap { typesToDiscover ->
            parseProjectionExpression(
               ctx.queryOrMutation()?.expressionGroup(),
               typesToDiscover,
               facts + parameters
            ).flatMap { projectionExpression ->
               parseMutation(ctx.queryOrMutation().mutation()).flatMap { mutation ->
                  parseServiceRestrictions(ctx.queryOrMutation().serviceRestrictions()).map { serviceRestrictions ->
                     TaxiQlQuery(
                        name = name,
                        facts = facts,
                        queryMode = queryDirective,
                        parameters = parameters,
                        discoveryType = typesToDiscover,
                        projection = projectionExpression,
                        typeDoc = docs,
                        annotations = annotations,
                        mutation = mutation,
                        serviceRestrictions = serviceRestrictions,
                        compilationUnits = listOf(compilationUnit)
                     )
                  }
               }
            }
//            parseTypeToProject(
//               ctx.queryOrMutation()?.typeProjection(),
//               typesToDiscover,
//               facts + parameters
//            ).flatMap { typeToProject ->
//               parseMutation(ctx.queryOrMutation().mutation()).flatMap { mutation ->
//                  parseServiceRestrictions(ctx.queryOrMutation().serviceRestrictions()).map { serviceRestrictions ->
//                     TaxiQlQuery(
//                        name = name,
//                        facts = facts,
//                        queryMode = queryDirective,
//                        parameters = parameters,
//                        discoveryType = typesToDiscover,
//                        projectedType = typeToProject?.first,
//                        projectionScopeVars = typeToProject?.second ?: emptyList(),
//                        typeDoc = docs,
//                        annotations = annotations,
//                        mutation = mutation,
//                        serviceRestrictions = serviceRestrictions,
//                        compilationUnits = listOf(compilationUnit),
//                        projectingExpression = null
//                     )
//                  }
//               }
//            }
         }
      }
      return queryOrErrors
   }

   private fun parseMutation(mutationCtx: TaxiParser.MutationContext?): Either<List<CompilationError>, Mutation?> {
      if (mutationCtx == null) return Either.Right(null)
      // The call target is written as Service::operation, Service::operation(args),
      // or as a bare name (call Purchase), which calls an intent.
      val operationInvocation = mutationCtx.operationInvocation()
      val serviceReference = operationInvocation?.typeReference() ?: mutationCtx.typeReference()
      val memberReference: ParserRuleContext? = operationInvocation?.identifier() ?: mutationCtx.memberReference()
      val operationName = operationInvocation?.identifier()?.text ?: mutationCtx.memberReference()?.typeReference()?.text

      val callTarget: Either<List<CompilationError>, Triple<Service, ServiceMember?, Intent?>> =
         if (memberReference == null) {
            resolveIntentProvider(serviceReference, mutationCtx)
         } else {
            resolveServiceAndOperation(
               serviceReference,
               operationName,
               operationTokenRequired = true,
               memberReference
            ).map { (service, operation) -> Triple(service, operation, null) }
         }
      return callTarget
         .flatMap { (service, operation, intent) ->
            fun compilationError(message: String): Either<List<CompilationError>, Nothing> {
               return listOf(CompilationError((memberReference ?: mutationCtx).start, message)).left()
            }
            if (operation !is Operation) return@flatMap compilationError("Mutations are only supported on operations")

            if (operation.scope != OperationScope.MUTATION) return@flatMap compilationError("Call statements are only valid with write operations.  Operation ${service.qualifiedName}::${operation.name} is not a write operation")
            if (operation.typeArguments.isNotEmpty()) return@flatMap compilationError("Operation ${service.qualifiedName}::${operation.name} takes type arguments, so can't be used in a call statement")
            if (operationInvocation != null) return@flatMap compilationError("Call statements do not accept arguments. Use call ${service.qualifiedName}::${operation.name}, and provide inputs in a given clause")
            Triple(service, operation, intent).right()
         }.flatMap { (service, operation, intent) ->
            when (val mutationProjection = mutationCtx.typeProjection()) {
               null -> Mutation(service, operation, null, mutationCtx.toCompilationUnits(), intent).right()
               else -> {
                  val mutationOperationResultExpression =
                     TypeExpression(operation.returnType, emptyList(), mutationProjection.toCompilationUnits())
                  parseTypeToProject(
                     mutationProjection,
                     DiscoveryType(mutationOperationResultExpression, emptyList()),
                     emptyList()
                  ).map { typeToProject ->
                     Mutation(service, operation, typeToProject, mutationCtx.toCompilationUnits(), intent)
                  }
               }
            }
         }
   }

   /**
    * Finds the operation to call for `call Purchase`: the one operation that satisfies the intent.
    *
    * A service named without an operation (`call PurchasingApi`) keeps the error that explains
    * how to name the operation, rather than being told it isn't an intent.
    */
   private fun resolveIntentProvider(
      reference: TypeReferenceContext,
      context: ParserRuleContext
   ): Either<List<CompilationError>, Triple<Service, Operation, Intent>> {
      fun error(code: ErrorCodes, message: String): Either<List<CompilationError>, Nothing> {
         return listOf(Errors.withCode(code, message, reference.toCompilationUnit())).left()
      }

      val name = reference.qualifiedName()
      val intent = tokenProcessor.resolveImportableToken(name, reference, SymbolKind.INTENT).getOrNull() as? Intent
      if (intent == null) {
         if (tokenProcessor.resolveImportableToken(name, reference, SymbolKind.SERVICE).getOrNull() is Service) {
            // Reports that no operation was named
            return resolveServiceAndOperation(reference, null, operationTokenRequired = true, context)
               .flatMap { error("Expected an operation to call on ${reference.text}") }
         }
         return error(
            ErrorCodes.QUERY_CALL_TARGET_NOT_INTENT,
            "${reference.text} is not an intent. Use call with the name of an intent (eg: call Purchase), or with a service and operation (eg: call PurchasingApi::purchase)"
         )
      }
      val providers = tokenProcessor.ontology.providers(intent)
      return when (providers.size) {
         0 -> error(
            ErrorCodes.QUERY_INTENT_NO_PROVIDER,
            "No operation satisfies ${intent.qualifiedName}, so it can't be called. Declare 'satisfies ${reference.text}' on the operation that performs it"
         )

         1 -> providers.single().let { (service, operation) -> Triple(service, operation, intent).right() }
         else -> error(
            ErrorCodes.QUERY_INTENT_AMBIGUOUS,
            "More than one operation satisfies ${intent.qualifiedName}: ${providers.joinToString { (service, operation) -> "${service.qualifiedName}::${operation.name}" }}. Call the one you want by name (eg: call ${providers.first().let { (service, operation) -> "${service.qualifiedName}::${operation.name}" }})"
         )
      }
   }

   /**
    * Given a service + operation call reference in the form of
    * ServiceName::OperationName or, just a service reference in the form of ServiceName,
    * will resolve both service and operation, returning compilation errors if encountered
    */
   private fun resolveServiceAndOperation(
      serviceToken: TypeReferenceContext,
      operationName: String?,
      operationTokenRequired: Boolean,
      context: ParserRuleContext
   ): Either<List<CompilationError>, Pair<Service, ServiceMember?>> {
      return tokenProcessor.resolveServiceAndOperation(
         serviceToken,
         operationName,
         operationTokenRequired,
         context
      )
   }

   private fun parseQueryBody(
      queryBodyContext: TaxiParser.QueryBodyContext,
      parameters: List<Parameter>,
      queryDirective: QueryMode
   ): Either<List<CompilationError>, DiscoveryType?> {
      val namespace = tokenProcessor.namespaceOf(queryBodyContext)
      val constraintBuilder =
         ConstraintBuilder(expressionCompiler.withParameters(parameters))

      /**
       * A query body can either be a concrete type:
       * findAll { foo.bar.Order[] }
       *
       * or an anonymous type
       *
       * findAll {
       *    field1: Type1
       *    field2: Type2
       * }
       */
      val typeExpression: Either<List<CompilationError>, Expression> = when {
         queryBodyContext.queryOrMutation().queryInputExpressionGroup()?.expressionGroup() != null -> {
            expressionCompiler
               // wrap stream { Foo } so that Foo becomes Stream<Foo>
               .withTypedExpressionBuilder(StreamDecoratingTypedExpressionBuilder)
               .withParameters(parameters)
               .compile(
                  queryBodyContext.queryOrMutation().queryInputExpressionGroup().expressionGroup()
//                  MP: 9-Aug-25:
                  // Not specifying the target type here, in an attempt to let the type inference engine
                  // work out the type by looking at the return type of the compiled expression.
                  // Previously, this would use ANY.
//                  , targetType = PrimitiveType.ANY

               )
         }

         queryBodyContext.queryOrMutation()?.anonymousTypeDefinition() != null -> parseAnonymousTypesIfPresent(
            namespace,
            queryBodyContext.queryOrMutation().anonymousTypeDefinition(),
            constraintBuilder,
            parameters
         )

         queryBodyContext.queryOrMutation()?.expressionGroup() != null -> {
            TODO()
         }

         queryBodyContext.queryOrMutation().mutation() != null -> {
            // at this stage, it's just a mutation, with no discovery types, so return null
            return (null).right()
         }


         else -> error("Unhandled code branch - expected to create a type expression by parsing query block")
      }
      return typeExpression
//         .map { expression ->
//            if (queryDirective == QueryMode.STREAM) {
//               // Wrap stream queries as Stream<T>
//               when (expression) {
//                  is TypeExpression -> expression.copy(type = StreamType.of(expression.type))
//                  is ExtensionFunctionExpression -> {
//                     if (expression.receiverValue is TypeExpression) {
//                        val receiverTypeExpression = expression.receiverValue as TypeExpression
//                        expression.copy(
//                           receiverValue = receiverTypeExpression.copy(
//                              type = StreamType.of(
//                                 receiverTypeExpression.type
//                              )
//                           )
//                        )
//                     } else {
//                        return listOf(
//                           CompilationError(
//                              expression.compilationUnits.first(),
//                              "This expression cannot be streamed."
//                           )
//                        )
//                           .left()
//                     }
//                  }
//
//                  else -> error("Unhandled branch in wrapping stream queries")
//               }
//            } else expression
//         }
         .map { expression ->
            DiscoveryType(
               expression, parameters
            )
         }
   }

   private fun parseAnonymousTypesIfPresent(
      namespace: String,
      anonymousTypeDefinition: TaxiParser.AnonymousTypeDefinitionContext,
      constraintBuilder: ConstraintBuilder,
      parameters: List<Parameter>
   ): Either<List<CompilationError>, TypeExpression> {

      return tokenProcessor.parseAnonymousType(
         namespace,
         anonymousTypeDefinition,
         resolutionContext = ResolutionContext(parameters = parameters)
      ).flatMap { anonymousType ->
         constraintBuilder.build(anonymousTypeDefinition.parameterConstraint(), anonymousType)
            .flatMap { constraints ->
               constraintBuilder.buildCollectionOptions(anonymousTypeDefinition.parameterConstraint(), anonymousType)
                  .map { collectionOptions ->
                     TypeExpression(
                        anonymousType,
                        constraints,
                        anonymousTypeDefinition.toCompilationUnits(),
                        collectionOptions
                     )
                  }
            }

      }
   }


   private fun parseFacts(
      givenBlock: TaxiParser.GivenBlockContext,
      parameters: List<Parameter>
   ): Either<List<CompilationError>, List<Parameter>> {
      val original: Either<List<CompilationError>, List<Parameter>> = parameters.right()
      return givenBlock.factList().fact().foldIndexed(original) { idx, paramsOrErrors, factCtx ->
         paramsOrErrors.flatMap { params ->
            parseFact(idx, factCtx, params).map {
               params + it
            }
         }
      }

   }

   private fun parseFact(
      index: Int,
      factCtx: TaxiParser.FactContext,
      parameters: List<Parameter>
   ): Either<List<CompilationError>, Parameter> {
      val variableName = factCtx.factDeclaration()?.variableName()?.identifier()?.text ?: "fact$index"
      val namespace = tokenProcessor.namespaceOf(factCtx)

      return when {
         factCtx.variableName() != null && factCtx.factDeclaration() == null -> parseFactVariableReference(
            factCtx.variableName(),
            parameters
         )

         factCtx.variableName() == null && factCtx.factDeclaration() != null -> parseFactValueDeclaration(
            factCtx,
            namespace,
            variableName,
            parameters
         )

         else -> error("Expected either a variable name reference, or a fact declaration with a value, but got both (or neither): ${factCtx.parent.text}")
      }
   }

   private fun parseFactValueDeclaration(
      factCtx: TaxiParser.FactContext,
      namespace: String,
      variableName: String,
      parameters: List<Parameter>
   ): Either<List<CompilationError>, Parameter> {
      require(factCtx.factDeclaration() != null) { "Expected the declared fact to have a value" }
      val factDeclaration = factCtx.factDeclaration()
      return tokenProcessor.typeOrError(namespace, factDeclaration.typeReference()).flatMap { declaredType ->
         requireNotConcept(declaredType, factDeclaration.typeReference(), "a fact in a given clause")
      }.flatMap { factType ->
         try {
            tokenProcessor.expressionCompiler(scopedArguments = parameters)
               .compile(factDeclaration.expressionGroup(), factType)
               .map { factValue ->
                  when {
                     factValue is Expression -> Parameter(
                        name = variableName,
                        value = FactValue.Expression(factType, factValue),
                        annotations = emptyList()
                     )

//                     factValue != null -> Parameter(
//                        name = variableName,
//                        value = FactValue.Constant(TypedValue(factType, factValue)),
//                        annotations = emptyList()
//                     )

                     // You should never hit here.
                     // Everything is an expression now.
                     // TODO : Clean this up before merge
                     else -> {
                        error("It is illegal in the grammar to not decalre a factValue. You shouldn't hit this part")

                     }
                  }
               }
         } catch (e: Exception) {
            val rootCause = Throwables.getRootCause(e)
            listOf(
               CompilationError(
                  factCtx.start,
                  "Failed to create TypedInstance - ${rootCause::class.simpleName} ${rootCause.message}"
               )
            ).left()
         }
      }
   }

   private fun parseFactVariableReference(
      variableName: TaxiParser.VariableNameContext,
      parameters: List<Parameter>
   ): Either<List<CompilationError>, Parameter> {
      val resolved = parameters.firstOrNull { it.name == variableName.identifier().text }
      @Suppress("IfThenToElvis")
      return if (resolved == null) {
         listOf(
            CompilationError(
               variableName.toCompilationUnit(),
               "Cannot resolve variable ${variableName.identifier().text}"
            )
         ).left()
      } else {
         resolved.right()
      }
   }

   private fun parseProjectionExpression(
      expressionGroup: TaxiParser.ExpressionGroupContext?,
      typesToDiscover: DiscoveryType?,
      parameters: List<Argument>
   ): Either<List<CompilationError>, Expression?> {
      if (expressionGroup == null) {
         return null.right()
      }
      if (typesToDiscover == null) {
         return expressionGroup.createInternalError("Expected a discoveryType, but none was found")
      }
      val expression = expressionCompiler.withParameters(parameters)
         .forDiscoveryType(typesToDiscover)
         .compile(expressionGroup, null)
      return expression
   }

   private fun parseTypeToProject(
      queryProjection: TaxiParser.TypeProjectionContext?,
      typesToDiscover: DiscoveryType?,
      scopedArguments: List<Argument>
   ): Either<List<CompilationError>, Pair<Type, List<ProjectionFunctionScope>>?> {
      if (queryProjection == null || typesToDiscover == null) {
         return null.right()
      }

      val concreteProjectionTypeType = queryProjection.typeReference()
      val anonymousProjectionType = queryProjection.anonymousTypeDefinition()

      if (concreteProjectionTypeType != null && concreteProjectionTypeType.arrayMarker() == null && anonymousProjectionType == null && typesToDiscover.typeName.parameters.isNotEmpty()) {
         return listOf(
            CompilationError(
               queryProjection.start,
               "projection type is a list but the type to discover is not, both should either be list or single entity."
            )
         ).left()
      }


      if (anonymousProjectionType != null && anonymousProjectionType.arrayMarker() == null && typesToDiscover.typeName.parameters.isNotEmpty()) {
         return listOf(
            CompilationError(
               queryProjection.start,
               "projection type is a list but the type to discover is not, both should either be list or single entity."
            )
         ).left()
      }

      val baseTypeOrErrors =
         if (concreteProjectionTypeType != null) {
            this.tokenProcessor.parseType(tokenProcessor.namespaceOf(queryProjection), concreteProjectionTypeType)
         } else null.right()

      val projectionType = baseTypeOrErrors.flatMap { possibleBaseType: Type? ->

         tokenProcessor.parseProjectionScope(
            queryProjection.expressionInputs(),
            FieldTypeSpec.forDiscoveryTypes(typesToDiscover),
            scopedArguments
         ).flatMap { projectionScopedVariables ->
            if (possibleBaseType != null && anonymousProjectionType == null) {
               (possibleBaseType to projectionScopedVariables).right()
            } else {
               // Parse the anonymous projection type
               anonymousProjectionType.let { anonymousTypeDef ->
                  this
                     .tokenProcessor
                     .parseAnonymousType(
                        namespace = tokenProcessor.namespaceOf(anonymousProjectionType),
                        resolutionContext = ResolutionContext(
                           listOf(typesToDiscover),
                           concreteProjectionTypeType,
                           possibleBaseType,
                           projectionScopedVariables,
                           scopedArguments
                        ),
                        anonymousTypeDefinition = anonymousProjectionType
                     ).map { createdType ->
                        createdType to projectionScopedVariables
                     }
               }
            }
         }
      }

      return projectionType
   }

   private fun parseServiceRestrictions(serviceRestrictions: TaxiParser.ServiceRestrictionsContext?): Either<List<CompilationError>, ServiceRestrictions> {
      if (serviceRestrictions == null) {
         return ServiceRestrictions.EMPTY.right()
      }
      return serviceRestrictions.serviceOrMemberReferenceList().serviceOrMemberReference()
         .map { serviceOrMemberReferenceContext ->
            parseServiceOrMemberReference(serviceOrMemberReferenceContext)
         }
         .invertEitherList()
         .flattenErrors()
         .map { parsedRestrictions: List<ServiceRestriction> ->
            // Collapse the individual restrictions, so they're grouped by
            // the service they're restricting.

            val grouped = parsedRestrictions.groupBy { it.service }
               .map { (service, restrictions) ->
                  val allOperations = restrictions.flatMap { it.members }
                  ServiceRestriction(service, allOperations)
               }

            if (serviceRestrictions.K_Using() != null) {
               ServiceRestrictions(inclusions = grouped, exclusions = emptyList())
            } else {
               ServiceRestrictions(inclusions = emptyList(), exclusions = grouped)
            }
         }
   }

   private fun parseServiceOrMemberReference(serviceOrOperationContext: ServiceOrMemberReferenceContext): Either<List<CompilationError>, ServiceRestriction> {
      return if (serviceOrOperationContext.memberReference() != null) {
         // This is a call in the form of Service::Operation
         resolveServiceAndOperation(
            serviceToken = serviceOrOperationContext.typeReference(),
            operationName = serviceOrOperationContext.memberReference().typeReference().text,
            operationTokenRequired = true,
            context = serviceOrOperationContext
         )
      } else {
         // This is just a service name
         resolveServiceAndOperation(
            serviceToken = serviceOrOperationContext.typeReference()!!,
            operationName = null,
            operationTokenRequired = false,
            context = serviceOrOperationContext
         )
      }.map { (service, operation) ->
         ServiceRestriction(service, listOfNotNull(operation))
      }

   }
}

// Was called AnonymousTypesResolutionContext.
// Basically, things that will help us resolve tokens
// that are contextual (eg., "this" or similar in a function scope).
data class ResolutionContext(
   val typesToDiscover: List<DiscoveryType> = emptyList(),
   val concreteProjectionTypeContext: TaxiParser.TypeReferenceContext? = null,
   val baseType: Type? = null,
   val activeScopes: List<ProjectionFunctionScope> = emptyList(),
   val parameters: List<Argument> = emptyList()
) {
   fun appendScope(projectionScope: List<ProjectionFunctionScope>): ResolutionContext {
      return this.copy(activeScopes = activeScopes + projectionScope)
   }

   val argumentsInScope = activeScopes + parameters

}

