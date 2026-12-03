package lang.taxi.compiler

import arrow.core.Either
import arrow.core.flatMap
import arrow.core.left
import arrow.core.right
import lang.taxi.CompilationError
import lang.taxi.ErrorCodes
import lang.taxi.TaxiParser
import lang.taxi.accessors.ProjectionFunctionScope
import lang.taxi.compiler.fields.FieldTypeSpec
import lang.taxi.expressions.Expression
import lang.taxi.messages.Severity
import lang.taxi.ontology.Intent
import lang.taxi.policies.Policy
import lang.taxi.policies.PolicyOperationScope
import lang.taxi.policies.PolicyRule
import lang.taxi.policies.PolicyRuleKind
import lang.taxi.policies.PolicyTarget
import lang.taxi.services.Operation
import lang.taxi.services.OperationScope
import lang.taxi.services.QueryOperation
import lang.taxi.services.Service
import lang.taxi.text
import lang.taxi.toCompilationUnit
import lang.taxi.toCompilationUnits
import lang.taxi.types.ArrayType
import lang.taxi.types.Concept
import lang.taxi.types.PrimitiveType
import lang.taxi.types.Type
import lang.taxi.utils.flattenErrors
import lang.taxi.utils.invertEitherList
import org.antlr.v4.runtime.ParserRuleContext

/**
 * Compiles a policy declaration.
 *
 * A policy can target:
 *  - a type (eg: `against Trade`). Read rules shape the data returned, and write rules
 *    decide whether an instance may be written.
 *  - a service (eg: `against CustomerService`). Every rule decides whether a member of the service may be called.
 *  - a single service member (eg: `against PaymentService::transfer`). Every rule decides
 *    whether that member may be called.
 *  - an intent (eg: `against MoveMoney`). Every rule decides whether an operation that satisfies
 *    the intent may be called. Rules are written and checked as they are on a service member.
 *
 * A concept can't be targeted yet. A model that satisfies a concept isn't assignable to it, so the policy
 * would never be applied, and read rules couldn't be mapped onto each model's own fields.
 *
 * Rules that decide whether something may happen ("guards") must return a Boolean.
 */
class PolicyCompiler(private val tokenProcessor: TokenProcessor) {

   fun compilePolicy(
      name: String,
      namespace: String,
      token: TaxiParser.PolicyDeclarationContext
   ): Either<List<CompilationError>, Policy> {
      // When the target is missing, the parser has already reported a syntax error.
      val targetToken = token.policyTarget() ?: return emptyList<CompilationError>().left()
      return resolveTarget(namespace, targetToken).flatMap { target ->
         compilePolicy(name, token, target)
      }
   }

   private fun compilePolicy(
      name: String,
      token: TaxiParser.PolicyDeclarationContext,
      target: PolicyTarget
   ): Either<List<CompilationError>, Policy> {
      return compilePolicyInputs(token.expressionInputs(), target).flatMap { declaredInputs ->
         // On a type policy, "this" refers to the instance the policy is enforced against.
         // Service, member and intent policies have no "this".
         val scopedInputs = when (target) {
            is PolicyTarget.TypeTarget -> declaredInputs + ProjectionFunctionScope.implicitThis(target.type)
            else -> declaredInputs
         }
         val expressionCompiler = tokenProcessor.expressionCompiler(scopedArguments = scopedInputs)
         val docs = tokenProcessor.parseTypeDoc(token.typeDoc())
         val annotations = tokenProcessor.collateAnnotations(token.annotation())
         compileRules(token.policyBody(), target, expressionCompiler)
            .map { rules ->
               Policy(
                  name,
                  target,
                  scopedInputs.distinct(),
                  rules,
                  typeDoc = docs,
                  annotations,
                  token.toCompilationUnits()
               )
            }
      }
   }

   private fun resolveTarget(
      namespace: String,
      token: TaxiParser.PolicyTargetContext
   ): Either<List<CompilationError>, PolicyTarget> {
      val typeReference = token.typeReference()
      return if (typeReference != null) {
         resolveNamedTarget(namespace, typeReference)
      } else {
         resolveMemberTarget(token.qualifiedName(), token.identifier(), token)
      }
   }

   /**
    * Resolves a bare name as a type first, then as an intent, then as a service.
    */
   private fun resolveNamedTarget(
      namespace: String,
      typeReference: TaxiParser.TypeReferenceContext
   ): Either<List<CompilationError>, PolicyTarget> {
      val typeErrors = when (val typeResult = tokenProcessor.parseType(namespace, typeReference)) {
         is Either.Right -> return typeTarget(typeResult.value, typeReference)
         is Either.Left -> typeResult.value
      }
      val name = typeReference.qualifiedName().identifier().text()
      val target = listOf(SymbolKind.INTENT, SymbolKind.SERVICE).firstNotNullOfOrNull { kind ->
         when (val token = tokenProcessor.resolveImportableToken(typeReference.qualifiedName(), typeReference, kind).getOrNull()) {
            is Intent -> PolicyTarget.IntentTarget(token)
            is Service -> PolicyTarget.ServiceTarget(token)
            else -> null
         }
      } ?: return if (typeErrors.all { it.errorCode == ErrorCodes.UNRESOLVED_TYPE.errorCode }) {
         listOf(
            CompilationError(
               typeReference.toCompilationUnit(),
               "$name is not a type, intent or service",
               errorCode = ErrorCodes.UNRESOLVED_TYPE.errorCode
            )
         ).left()
      } else {
         // The name matched a type, but something else is wrong with it.
         typeErrors.left()
      }

      if (typeReference.typeArguments() != null || typeReference.arrayMarker() != null) {
         return listOf(
            CompilationError(
               typeReference.start,
               "${describe(target)}, so it can't be used with type arguments or as an array"
            )
         ).left()
      }
      return target.right()
   }

   /**
    * A policy against a primitive type (such as String, or String[]) is not allowed.
    * Every value of that kind would match it, so it can't be applied in a meaningful way.
    * Authors should declare a semantic type (eg: `type Title inherits String`) and target that instead.
    *
    * A policy against a concept (such as Person, or Person[]) is not allowed yet.
    * A model that satisfies a concept isn't assignable to it, so the policy would never be applied.
    */
   private fun typeTarget(
      type: Type,
      typeReference: TaxiParser.TypeReferenceContext
   ): Either<List<CompilationError>, PolicyTarget> {
      var memberType = type
      while (memberType is ArrayType) {
         memberType = memberType.memberType
      }
      if (memberType is PrimitiveType) {
         val name = memberType.toQualifiedName().typeName
         return listOf(
            CompilationError(
               typeReference.start,
               "Policies can't be declared against ${typeReference.text}, as $name is a primitive type. " +
                  "Declare a semantic type (eg: type CustomerName inherits $name), use it in your models, and declare the policy against that type instead"
            )
         ).left()
      }
      if (memberType is Concept) {
         val name = memberType.toQualifiedName().typeName
         return listOf(
            CompilationError(
               typeReference.start,
               "Policies can't be declared against ${typeReference.text} yet, as $name is a concept. " +
                  "Declare the policy against a model that satisfies $name, or against the semantic types of its members"
            )
         ).left()
      }
      return PolicyTarget.TypeTarget(type).right()
   }

   private fun resolveMemberTarget(
      serviceName: TaxiParser.QualifiedNameContext,
      memberName: TaxiParser.IdentifierContext?,
      context: ParserRuleContext
   ): Either<List<CompilationError>, PolicyTarget> {
      val requestedServiceName = serviceName.identifier().text()
      val resolved = tokenProcessor.resolveImportableToken(serviceName, context, SymbolKind.SERVICE)
      val service = resolved.getOrNull() as? Service
         ?: return listOf(
            CompilationError(
               serviceName.toCompilationUnit(),
               "$requestedServiceName is not a service. Only members of a service can be targeted using Name::member",
               // Only flag as unresolved when nothing matched the name, so tooling doesn't offer to import a type
               errorCode = if (resolved.isLeft()) ErrorCodes.UNRESOLVED_TYPE.errorCode else null
            )
         ).left()

      // When the member name is missing, the parser has already reported a syntax error.
      if (memberName == null) return emptyList<CompilationError>().left()
      val requestedMemberName = memberName.text.removeSurrounding("`")
      if (!service.containsMember(requestedMemberName)) {
         return listOf(
            CompilationError(
               memberName.start,
               "Service ${service.qualifiedName} does not have a member called $requestedMemberName"
            )
         ).left()
      }
      return PolicyTarget.MemberTarget(service, service.member(requestedMemberName)).right()
   }

   private fun compilePolicyInputs(
      expressionInputs: TaxiParser.ExpressionInputsContext?,
      target: PolicyTarget
   ): Either<List<CompilationError>, List<ProjectionFunctionScope>> {
      return when {
         target is PolicyTarget.TypeTarget -> tokenProcessor.parseProjectionScope(
            expressionInputs,
            FieldTypeSpec.forType(target.type),
            emptyList()
         )

         // Service, member and intent policies have no implicit "this", so with no declared inputs there are no inputs at all.
         expressionInputs == null || expressionInputs.expressionInput().isEmpty() -> emptyList<ProjectionFunctionScope>().right()
         else -> tokenProcessor.parseProjectionScope(expressionInputs, FieldTypeSpec.forType(PrimitiveType.ANY), emptyList())
      }
   }

   private fun compileRules(
      body: TaxiParser.PolicyBodyContext?,
      target: PolicyTarget,
      expressionCompiler: ExpressionCompiler
   ): Either<List<CompilationError>, List<PolicyRule>> {
      if (body == null) return emptyList<PolicyRule>().right()

      val bareExpression = body.expressionGroup()
      if (bareExpression != null) {
         return compileBareExpressionRule(bareExpression, target, expressionCompiler).map { listOf(it) }
      }
      val ruleTokens = body.policyRuleSet()
      tokenProcessor.errors.addAll(deprecatedScopeKeywordWarnings(ruleTokens))
      return ruleTokens.map { compilePolicyRule(it, target, expressionCompiler) }
         .invertEitherList()
         .flattenErrors()
         .map { rules -> removeRulesHiddenByExternal(rules, ruleTokens) }
   }

   private fun deprecatedScopeKeywordWarnings(ruleTokens: List<TaxiParser.PolicyRuleSetContext>): List<CompilationError> {
      return ruleTokens.mapNotNull { it.policyScope() }.map { scopeToken ->
         CompilationError(
            scopeToken.toCompilationUnit(),
            "The '${scopeToken.text}' keyword on policy rules is deprecated. It has no effect and will be removed in a future release. Remove it from this rule.",
            severity = Severity.WARNING
         )
      }
   }

   /**
    * Applies to the read rules of a policy against a type, which shape the data returned.
    *
    * Orbital currently picks the first read rule marked `external`, or the first read rule
    * if none is marked `external`.
    * Future versions will ignore the keyword and just pick the first read rule.
    *
    * So that both pick the same rule, when there is an `external` read rule we keep only the first
    * one, and drop the other read rules (they are never applied), with a warning on each.
    * Policies without an `external` rule are left as they are.
    *
    * Rules that decide whether something may happen are never dropped, as every one of them is checked.
    */
   @Suppress("DEPRECATION")
   private fun removeRulesHiddenByExternal(
      rules: List<PolicyRule>,
      ruleTokens: List<TaxiParser.PolicyRuleSetContext>
   ): List<PolicyRule> {
      val rulesWithTokens = rules.zip(ruleTokens)
      val firstExternalRule = rules.firstOrNull {
         it.kind == PolicyRuleKind.TRANSFORM && it.policyScope == PolicyOperationScope.EXTERNAL
      } ?: return rules

      val (keptRules, droppedRules) = rulesWithTokens.partition { (rule, _) ->
         rule.kind != PolicyRuleKind.TRANSFORM || rule === firstExternalRule
      }
      tokenProcessor.errors.addAll(droppedRules.map { (_, ruleToken) ->
         CompilationError(
            ruleToken.toCompilationUnit(),
            "This rule is never applied, because another read rule in this policy is marked 'external'. It has been left out of the compiled policy. Remove this rule, or remove the 'external' keyword and put the rule you want first.",
            severity = Severity.WARNING
         )
      })
      return keptRules.map { (rule, _) -> rule }
   }

   /**
    * A policy body with a single expression, and no read { } or write { } block.
    * Only allowed when the policy targets a service member or an intent, as the call is already either a read or a write.
    */
   private fun compileBareExpressionRule(
      expressionGroup: TaxiParser.ExpressionGroupContext,
      target: PolicyTarget,
      expressionCompiler: ExpressionCompiler
   ): Either<List<CompilationError>, PolicyRule> {
      if (target !is PolicyTarget.MemberTarget && target !is PolicyTarget.IntentTarget) {
         return listOf(
            CompilationError(
               expressionGroup.start,
               "${describe(target)}, so its rules must be declared in read { } or write { } blocks. " +
                  "A single expression without a block is only allowed on a policy against a service member (eg: MyService::myOperation) or an intent"
            )
         ).left()
      }
      return compileGuard(expressionGroup, target, expressionCompiler).map { expression ->
         PolicyRule(operationScope = null, policyScope = null, expression = expression, kind = PolicyRuleKind.GUARD)
      }
   }

   private fun compilePolicyRule(
      policyRule: TaxiParser.PolicyRuleSetContext,
      target: PolicyTarget,
      expressionCompiler: ExpressionCompiler
   ): Either<List<CompilationError>, PolicyRule> {
      // The deprecated internal / external keyword. It's only recorded on read rules of type policies,
      // which is the only place it was ever accepted before it was deprecated.
      @Suppress("DEPRECATION")
      val policyScope = PolicyOperationScope.parse(policyRule.policyScope()?.text)
      val declaredOperationScope = policyRule.operationScope()?.text?.let { OperationScope.forToken(it) }
      val expressionGroup = policyRule.expressionGroup()

      return when (target) {
         is PolicyTarget.TypeTarget -> {
            // On a type policy, a rule without a read or write keyword is a read rule.
            when (declaredOperationScope ?: OperationScope.READ_ONLY) {
               OperationScope.READ_ONLY -> {
                  expressionCompiler.compile(expressionGroup, targetType = target.type).map { expression ->
                     PolicyRule(OperationScope.READ_ONLY, policyScope, expression, PolicyRuleKind.TRANSFORM)
                  }
               }

               OperationScope.MUTATION -> {
                  compileGuard(expressionGroup, target, expressionCompiler).map { expression ->
                     PolicyRule(OperationScope.MUTATION, null, expression, PolicyRuleKind.GUARD)
                  }
               }
            }
         }

         is PolicyTarget.ServiceTarget, is PolicyTarget.MemberTarget, is PolicyTarget.IntentTarget -> {
            val targetScope = fixedScope(target)
            if (declaredOperationScope != null && targetScope != null && targetScope != declaredOperationScope) {
               return listOf(
                  CompilationError(
                     policyRule.operationScope().start,
                     "${describe(target)} that ${describeScope(targetScope)}, so it can't have a ${declaredOperationScope.token} rule"
                  )
               ).left()
            }
            compileGuard(expressionGroup, target, expressionCompiler).map { expression ->
               PolicyRule(declaredOperationScope, null, expression, PolicyRuleKind.GUARD)
            }
         }
      }
   }

   /**
    * Compiles a rule that decides whether something may happen, and checks it returns a Boolean.
    */
   private fun compileGuard(
      expressionGroup: TaxiParser.ExpressionGroupContext,
      target: PolicyTarget,
      expressionCompiler: ExpressionCompiler
   ): Either<List<CompilationError>, Expression> {
      val reason = when (target) {
         is PolicyTarget.TypeTarget -> "Write rules decide whether a write is permitted, so they must return Boolean (true to permit, false to deny)."
         else -> "${describe(target)}, so policy rules must return Boolean (true to permit, false to deny)."
      }
      // Passing Boolean as the expected type lets expressions such as `when` work out their return type
      return expressionCompiler.compile(expressionGroup, targetType = PrimitiveType.BOOLEAN)
         .mapLeft { errors ->
            // Some expressions (eg: literals) are type checked against Boolean while compiling.
            // Add the reason Boolean is required to those errors.
            errors.map { error ->
               if (isBooleanTypeMismatch(error)) error.copy(detailMessage = "$reason ${error.detailMessage}") else error
            }
         }
         .flatMap { expression ->
            if (expression.returnType.isAssignableTo(PrimitiveType.BOOLEAN)) {
               expression.right()
            } else {
               listOf(
                  CompilationError(
                     expressionGroup.start,
                     "$reason This rule returns ${expression.returnType.toQualifiedName().shortDisplayName}"
                  )
               ).left()
            }
         }
   }

   /**
    * Whether the target only ever reads or only ever writes, or null if it can do either.
    * Tables and streams can be read from and written to, and so can an intent declared without read or write.
    */
   private fun fixedScope(target: PolicyTarget): OperationScope? {
      return when (target) {
         is PolicyTarget.MemberTarget -> when (val member = target.member) {
            is Operation -> member.scope
            is QueryOperation -> OperationScope.READ_ONLY
            else -> null
         }

         is PolicyTarget.IntentTarget -> target.intent.scope
         is PolicyTarget.TypeTarget, is PolicyTarget.ServiceTarget -> null
      }
   }

   private fun isBooleanTypeMismatch(error: CompilationError): Boolean {
      return error.detailMessage.startsWith("Type mismatch.") &&
         error.detailMessage.endsWith("to type ${PrimitiveType.BOOLEAN.qualifiedName}")
   }

   private fun describe(target: PolicyTarget): String {
      return when (target) {
         is PolicyTarget.TypeTarget -> "${target.type.toQualifiedName().shortDisplayName} is a type"
         is PolicyTarget.ServiceTarget -> "${target.service.toQualifiedName().typeName} is a service"
         is PolicyTarget.MemberTarget -> "${target.service.toQualifiedName().typeName}::${target.member.name} is a service member"
         is PolicyTarget.IntentTarget -> "${target.intent.toQualifiedName().typeName} is an intent"
      }
   }

   private fun describeScope(scope: OperationScope): String {
      return when (scope) {
         OperationScope.READ_ONLY -> "reads"
         OperationScope.MUTATION -> "writes"
      }
   }
}
