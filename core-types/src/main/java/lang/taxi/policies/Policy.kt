package lang.taxi.policies

import lang.taxi.accessors.ProjectionFunctionScope
import lang.taxi.expressions.Expression
import lang.taxi.ontology.Intent
import lang.taxi.services.OperationScope
import lang.taxi.services.Service
import lang.taxi.services.ServiceMember
import lang.taxi.types.*
import lang.taxi.types.Annotation

data class Policy(
   override val qualifiedName: String,
   val target: PolicyTarget,
   val inputs: List<ProjectionFunctionScope>,
   val rules: List<PolicyRule>,
   override val typeDoc: String?,
   override val annotations: List<Annotation>,
   override val compilationUnits: List<CompilationUnit>
) : Annotatable, Named, Compiled, Documented {

   /**
    * The type this policy applies to, or null if the policy applies to a service, a service member or an intent.
    */
   @Deprecated("Policies can target services, service members and intents as well as types. Use target instead.")
   val targetType: Type?
      get() = (target as? PolicyTarget.TypeTarget)?.type

   /**
    * True if this policy has a rule that applies when data is read.
    *
    * That's a `read` rule, or a rule with no `read` or `write` keyword.
    * (On a type policy, a rule with no keyword is a read rule. On a service, member or intent policy,
    * a rule with no keyword applies to both reads and writes.)
    */
   val appliesToReads: Boolean
      get() = rules.any { it.operationScope == null || it.operationScope == OperationScope.READ_ONLY }

   /**
    * True if this policy has a rule that applies when data is written.
    *
    * That's a `write` rule, or - on a service, member or intent policy only - a rule with no
    * `read` or `write` keyword, as those apply to both reads and writes.
    */
   val appliesToWrites: Boolean
      get() = rules.any { rule ->
         when (rule.operationScope) {
            OperationScope.MUTATION -> true
            OperationScope.READ_ONLY -> false
            null -> target !is PolicyTarget.TypeTarget
         }
      }
}

/**
 * What a policy applies to: a type, a whole service, a single member of a service
 * (an operation, query operation, table or stream), or an intent.
 */
sealed interface PolicyTarget {
   data class TypeTarget(val type: Type) : PolicyTarget
   data class ServiceTarget(val service: Service) : PolicyTarget

   /**
    * A single member of a service.
    * The service is held alongside the member, as a member does not know which service declares it.
    */
   data class MemberTarget(val service: Service, val member: ServiceMember) : PolicyTarget

   /**
    * An intent. The policy decides whether an operation that satisfies the intent may be called,
    * and applies to every such operation, in any service.
    *
    * An operation satisfies an intent by declaring it, eg:
    * `write operation transfer(...): Payment satisfies MoveMoney`.
    * So the intents a policy like this applies to are an operation's [lang.taxi.services.Operation.satisfiedIntents],
    * and the operations it applies to are [lang.taxi.ontology.Satisfaction.providers].
    */
   data class IntentTarget(val intent: Intent) : PolicyTarget
}

data class PolicyRule(
   /**
    * Whether the rule applies to reads or writes.
    *
    * On a type policy, a rule with no read or write keyword applies to reads.
    * On a service, member or intent policy, null means the rule applies whether the call reads or writes.
    */
   val operationScope: OperationScope?,
   @Deprecated("The internal and external keywords on policy rules have no effect and will be removed in a future release.")
   val policyScope: PolicyOperationScope?,
   val expression: Expression,
   val kind: PolicyRuleKind
)

enum class PolicyRuleKind {
   /**
    * Shapes data. The expression returns a value of the policy's target type
    * (or null to remove it, or throws an error).
    */
   TRANSFORM,

   /**
    * Decides whether something may happen. The expression returns a Boolean:
    * true permits, false denies, and throwing an error fails the query.
    */
   GUARD
}


/**
 * The optional `internal` / `external` keyword on a policy rule.
 *
 * These were meant to separate data collected while running a query from
 * data returned to the caller, but that was never implemented: both keywords
 * apply to every call. They are kept only so existing schemas still compile.
 */
@Deprecated("The internal and external keywords on policy rules have no effect and will be removed in a future release.")
enum class PolicyOperationScope(val symbol: String) {
   INTERNAL_AND_EXTERNAL("internal"),

   EXTERNAL("external");

   companion object {
      private val bySymbol = PolicyOperationScope.values().associateBy { it.symbol }
      fun parse(input: String?): PolicyOperationScope? {
         return if (input == null) null else
            bySymbol[input] ?: error("Unknown scope - $input")
      }

   }
}

