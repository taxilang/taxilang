# Policies: read/write segregation, and policies against services and operations

Ticket: ORBI-22
Status: Design agreed in outline. Taxi (language) work in progress. Orbital (engine) work not started.

## 1. Summary

Policies today can only target a type, and only shape data as it is read. This note extends them in two ways:

1. **Read/write segregation.** A caller can be allowed to read a `Trade`, but not to write one.
2. **Policies against services and operations.** A caller can be allowed or denied a whole service, or a single operation.

```taxi
// Type policy: shape what is read, and gate what is written
policy TradePolicy against Trade (user: UserInfo) -> {
   read {
      when {
         user.desk == this.desk -> Trade
         else -> Trade as { counterparty: CounterpartyName = null ... }
      }
   }
   write { user.groups.contains('TRADER') && user.desk == this.desk }
}

// Service policy: everyone reads, only admins write
policy CustomerServiceAccess against CustomerService (user: UserInfo) -> {
   read  { true }
   write { user.groups.contains('ADMIN') }
}

// Operation policy: arguments are available as inputs, resolved by type
policy TransferLimit against PaymentService::transfer (user: UserInfo, amount: TransferAmount) -> {
   amount <= 10000 || user.groups.contains('SENIOR_TELLER')
}
```

## 2. What exists today

### Language (taxi-lang)

| Area | State |
|---|---|
| Grammar | `policy X against <typeReference> (inputs)? -> { ruleSet* }`. A rule is `(read\|write)? (internal\|external)? { expression }` |
| Target | Types only. `Policy.targetType: Type` |
| Rule body | Any expression, compiled with the target type as the expected return type. It returns the value, a projection, `null`, or calls `throw(...)` |
| `read` / `write` | Parsed. A rule with no keyword compiles as `read` |
| `internal` / `external` | Parsed. `internal` means "internal and external" |
| Tooling | Semantic tokens only. No documentation page. `AccessPolicyTest` and half of `PolicyCompiler` are commented-out code from the 1.0 syntax |

### Engine (Orbital)

| Area | State |
|---|---|
| Where policies run | `PolicyAwareOperationInvocationServiceDecorator` filters each operation's response. `ResultStreamAuthorizationDecorator` does the same for people observing a persistent stream |
| Which policies apply | `Schema.findPoliciesForTypeAndDescendants` matches the returned type, its base types, and nested fields |
| Scope | Hard-coded to `read` + `external`. **`write` rules are never evaluated.** `internal` and `external` are never told apart |
| Write operations | The response of a write operation gets `read` rules. The data being written is never checked |
| Operation access | Not supported. The operation is always called, then its data is filtered |
| Caller identity | JWT claims become facts for any model inheriting `com.orbitalhq.auth.AuthClaims`. Policy inputs resolve by type. An input that cannot be resolved becomes null, not an error |
| Several policies on one type | Unordered. The last one wins, with a warning |
| Outcomes | A value, `null` (removed from collections), or `throw` (fails the query) |
| `policiesEnabled` toggle | Only hides the UI menu item. Policies are always enforced |

## 3. Design

### 3.1 Two kinds of rule: transforms and guards

- A **transform** shapes data. Its expression returns a value of the policy's target type. This is what `read` rules on a type do today, and it does not change.
- A **guard** decides whether something may happen. Its expression returns a `Boolean`.

| Policy target | `read` rule | `write` rule |
|---|---|---|
| Type | Transform (unchanged) | Guard on each instance passed into a write operation |
| Service or operation | Guard on read operations | Guard on write operations |

A guard has three outcomes, matching the three outcomes of a transform:

| Guard result | Meaning | Transform equivalent |
|---|---|---|
| `true` | Permit | Return the value |
| `false` | Deny. The operation is not available to this caller | Return `null` |
| `throw(...)` | Fail the query with that error | `throw(...)` |

The compiler checks that a guard returns `Boolean`, in the same way it checks today that a transform returns the target type.

### 3.2 Policy targets

```antlr
policyDeclaration : typeDoc? annotation* 'policy' identifier 'against' policyTarget expressionInputs? '{' policyBody '}';
// expressionInputs ends with '->', so with inputs this reads: against T (user: U) -> { ... }
policyTarget      : qualifiedName '::' identifier    // a member of a service
                  | typeReference;                   // a type, or a service
policyBody        : policyRuleSet* | expressionGroup;
```

- **No `service` or `operation` keyword.** The compiler already rejects a name declared as two different kinds of thing, so a bare name is either a type or a service, never both. The compiler looks for a type first, then a service, and reports "X is not a type or service" if it finds neither.
- **`Service::member`** matches the `call Service::operation` syntax in TaxiQL. The member can be an operation, a query operation, a table or a stream.
- **A bare expression as the body** (no `read { }` or `write { }` wrapper) is allowed only for a `Service::member` target, because a member is already either a read or a write.

### 3.3 Rules and scopes

| Target | Rule with no `read` / `write` keyword | Notes |
|---|---|---|
| Type | Means `read` (unchanged) | |
| Service | Applies to every member | `read` selects read members, `write` selects write members |
| Service member | Applies to that member | A keyword that contradicts the member's own scope is a compile error |

An operation is a read unless declared `write`. A query operation is always a read. Tables and streams can be read and written, so they accept either keyword.

`internal` and `external` are a compile error on service and member policies, and on `write` rules. The engine does not tell them apart yet, and this note does not change that.

### 3.4 Inputs

Inputs work as they do today: declared by name and type, and resolved by type from the facts available.

- For a type policy's `write` guard, `this` is the instance being written.
- For service and member policies there is no `this`. The engine adds the call's arguments to the available facts, so an input such as `amount: TransferAmount` resolves to the argument of that type. No new binding syntax is needed.

### 3.5 Semantics (engine)

- **Combining guards.** Every guard that applies must permit: the service policy, the member policy, and any type `write` guards. A narrower policy cannot loosen a broader one.
- **Default.** If no rule matches, the call is permitted, as today. A service policy with only `read` rules does not restrict writes. To block them, write `write { false }`. Denying by default would break existing type policies.
- **Deny on a discovered operation.** `false` makes the operation a failed path, so the engine may use another permitted source of the same data. If no other source exists, an enriched field is null (as it is today when an operation fails), and a root `find` fails with `NotAuthorizedError`.
- **Deny on an explicit `call`.** `false` fails the query with `NotAuthorizedError`.
- **Deny on a type `write` guard.** Always fails the query with `NotAuthorizedError`. Rows are never silently dropped from a batch.
- **Fail closed.** A guard whose inputs cannot be resolved (no claims, anonymous caller) denies.
- **Lineage.** A denial is recorded with the policy name, as `ModifiedByDataPolicySource` does for transforms today.

## 4. Implementation

### 4.1 Taxi

`Policy.targetType` is replaced by a sealed `PolicyTarget`. The wrapper is thin: each case holds the existing compiled object.

```kotlin
sealed interface PolicyTarget {
   data class TypeTarget(val type: Type) : PolicyTarget
   data class ServiceTarget(val service: Service) : PolicyTarget
   data class MemberTarget(val service: Service, val member: ServiceMember) : PolicyTarget
}
```

An existing interface such as `ImportableToken` was considered and rejected:

- `Type` and `Service` are both `ImportableToken`, but a `ServiceMember` is not, does not know its parent service, and has a `qualifiedName` that is only its bare name. A member target needs the (service, member) pair whichever way we go.
- `Function` and `TaxiQlQuery` are also `ImportableToken`, so the field would allow targets the compiler rejects.
- A sealed type gives exhaustive `when` checks in the compiler and in Orbital.

Other changes:

- `Policy.targetType` stays as a deprecated, nullable accessor, so existing callers fail to compile where they need attention.
- `PolicyRule` gains a `kind` (`Transform` or `Guard`). `PolicyRule.operationScope` becomes genuinely nullable, where null means "any member" on service and member policies.
- Policies must compile after services. They already do.
- New compile errors: unknown type or service, unknown member, a guard that does not return `Boolean`, a scope that contradicts the member, a bare body on a type or service policy, `internal` / `external` where not allowed.
- Remove the commented-out 1.0 code (`AccessPolicyTest`, and the dead half of `PolicyCompiler`).
- Language server: completion after `against`, and semantic tokens for service and member targets.
- Documentation page for policies in `docs2.0`.

### 4.2 Orbital

All enforcement stays in `PolicyAwareOperationInvocationServiceDecorator.invokeOperation`, which already has the service, operation, arguments and query context:

1. Before the call: run service and member guards, selected by `operation.operationType`.
2. Before a write call: run type `write` guards over the arguments.
3. After the call: run the existing `read` transforms.

Also:

- Add `Schema.policiesForOperation(service, operation)`. Cache it, and `policiesForType`.
- `PolicyDto` needs the kind of target. The UI assumes a type.
- Later: a guard that only reads caller claims can be evaluated once per query, and used to remove operations from the graph before planning.

## 5. Open questions

1. **Soft deny.** Should `false` on a discovered operation let the engine use another source (proposed), or always fail the query?
2. **Transforms on write.** Guards only (proposed), or allow a `write` rule to change the data being written, for example to stamp `createdBy`? Changing data on the way in can null out fields on an update.
3. **Bulk targets.** Targeting by annotation or namespace (for example every operation annotated `@Sensitive`) would save repetition. Left out for now.
4. **Persistent streams and scheduled queries.** They run with no caller, so a fail-closed guard denies them. They need a system identity, or an explicit exemption.
5. **`internal` / `external`.** Implement properly, or deprecate?
6. **`policiesEnabled`.** Should it turn enforcement on and off, or be renamed to say it only controls the UI?
7. **To verify in Orbital.** That table, stream and query-operation calls all pass through the policy decorator.
