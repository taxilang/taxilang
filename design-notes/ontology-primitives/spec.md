# Taxi Language Spec: `concept`, `intent`, `relationship`

**Status:** Draft v0.8 — implementation-ready (D8 confirmed and refined)
**Scope:** Three new top-level declarations and the `satisfies` clause that binds existing declarations to them.

This revision favours existing grammar productions over new ones. Net new grammar is: three `toplevelObject` alternatives, one keyword-introduced clause (`satisfies`) at three sites, one `conceptBody` production, and a one-token relaxation of `mutation`. Everything else reuses `typeReference`, `nullableTypeReference`, `memberReference`, `serviceOrMemberReference`, `listOfInheritedTypes`, `operationSignature`, `operationReturnType` (contracts), `operationScope`, `annotation`, and `typeDoc`.

Keywords are provisional. Rename before public release.

---

## 0. Design principles (normative — resolve ambiguities against these)

1. **Satisfaction is projection.** A model satisfies a concept iff the compiler can statically and unambiguously project the model onto the concept. An operation satisfies an intent iff the intent's inputs can be projected onto the operation's parameters and the operation's return can be projected onto the intent's output. One set of resolution rules (§1.4), shared by all three primitives.
2. **Everything is explicit in v1.** No inferred satisfaction. A model, operation, or field satisfies something only if it says so. Inference (duck typing) is Phase 2, introduced uniformly for concepts and relationships, and never for intents (§7).
3. **Ambiguity is an error, never a guess.** The compiler names every candidate. The author resolves by binding (§1.5) or by introducing a more specific type.
4. **Concepts and intents are not constructible.** No fields, no runtime representation. Anything that "returns a concept" returns a concrete model that satisfies it.
5. **Intents do not affect discovery.** `find { }` and type-based planning are unchanged. Intents only add a name to `call`.
6. **Cardinality follows the existing `::` semantics.** `T` = exactly one, unambiguous. `T?` = zero or one, unambiguous. `T[]` = gather: all `T`s and `T[]`s reachable, flattened. After a gather, everything downstream is a gather.
7. **Concepts are `Type`s in the compiler, but never supertypes of models.** A concept compiles to a new `Type` subclass (`Concept`, alongside `ObjectType`, `EnumType`, `TypeAlias`). Every existing `typeReference` site therefore resolves concepts for free; the compiler enforces where they are *not* permitted (§1.3 C9). *(Spike: this was a close call against making concepts a separate, non-`Type` element; revisit if the separation below leaks.)*
8. **Satisfaction is not inheritance.** `inherits` relates types to types and concepts to concepts. `satisfies` relates models to concepts. The two never mix: `M.satisfies(C)` is true while `M.inheritsFrom(C)` and `M.isAssignableTo(C)` are false. Assignability, common-type inference and inheritance walks never see a concept as a model's supertype. Where these rules need "is this model a `C`?", the question is always *satisfies*, never *assignable*.

---

## 1. `concept`

### 1.1 Purpose

A concept names a set of things that belong together, without prescribing structure. Maps to `owl:Class`. Concepts are the unit of shared ontology: what industry bodies publish, what models declare themselves to satisfy, what intents and relationships are declared in terms of.

### 1.2 Grammar

```antlr
toplevelObject
    : ...
    | conceptDeclaration
    | intentDeclaration
    | relationshipDeclaration
    ;

conceptDeclaration
    : typeDoc? annotation* K_Concept identifier
        (K_Inherits listOfInheritedTypes)?
        conceptBody
    ;

// Members are type references, not field declarations: no names.
// nullableTypeReference already gives us T, T?, T[] (and union/intersection,
// which the compiler rejects in v1).
conceptBody
    : '{' (conceptMember (',')?)* '}'
    ;

conceptMember
    : typeDoc? annotation* nullableTypeReference                          // data member
    | typeDoc? annotation* identifier '->' nullableTypeReference          // relationship restriction (§1.8)
    ;

K_Concept : 'concept';
```

Concept extension uses `inherits`, not a new keyword: `listOfInheritedTypes` already supports multiple inheritance, and concept-to-concept inheritance reuses the existing inheritance graph (so `Employee` is a sub-concept of `Person`). Models never inherit from concepts (C9); they satisfy them (§1.5).

```taxi
[[ A natural person. ]]
concept Person {
    FirstName,
    LastName,
    DateOfBirth,
    EmailAddress?,
    PhoneNumber[]
}

concept Employee inherits Person {
    EmployeeId,
    LegalEntityName
}
```

Add `K_Concept` to the `identifier` alternatives so `concept` remains usable as a field name, unless it breaks parsing as `K_Extension` did.

### 1.3 Static rules

| Rule | Diagnostic |
|---|---|
| C1. A member type MUST be a scalar type, enum, or concept. MUST NOT be a model, union, or intersection (v1). | `CONCEPT_MEMBER_INVALID_TYPE` |
| C2. A member type MUST NOT appear more than once in a concept body. | `CONCEPT_DUPLICATE_MEMBER` |
| C3. Name collisions with any other type are errors, as today. | existing |
| C4. `inherits` MAY list multiple concepts. Inherited types MUST be concepts. Members merge by type. | `CONCEPT_INHERITS_NON_CONCEPT` |
| C5. Two parents contributing the same member type with **identical** cardinality merge into one member. | — |
| C6. Two parents contributing the same member type with **different** cardinality is an error **unless** the child restates that member. The child's declaration wins. | `CONCEPT_MEMBER_CARDINALITY_CONFLICT` |
| C7. A child MAY restate a parent member to narrow cardinality (`[]` → `?` → bare). Widening is an error. | `CONCEPT_MEMBER_WIDENED` |
| C8. `inherits` MUST NOT be cyclic (existing check). | existing |
| C9. A `Concept` MUST NOT be used as: a model field type, an operation/query/function parameter type, an operation return type, a `given` fact type, a `typeArguments` argument, or an `inherits` target of a `model`/`type`. Permitted as: intent parameter/return, relationship source/target, `find`/`stream`/`map` target, `satisfies` target, criteria on a concept target. | `CONCEPT_NOT_CONSTRUCTIBLE` |
| C10. `type extension` does not apply to concepts. | `CONCEPT_NOT_EXTENSIBLE` |
| C11. `typeArguments` are not permitted on concepts (v1). | `CONCEPT_GENERICS_UNSUPPORTED` |

The **effective member set** of a concept is its own members plus merged inherited members after C5–C7.

### 1.4 Satisfaction — resolution rules

A model `M` **satisfies** a concept `C` when, for every member `T` in `C`'s effective member set, a **binding** from `T` to field path(s) in `M` exists per the rules below.

**Definitions.**

- A *field path* in `M` is a sequence of field selections from `M`, descending through nested object types (inline anonymous types or named models), including fields inherited via `inherits`. A path *crosses a collection* if any field in it is collection-typed.
- A field of declared type `T'` is *assignable* to a scalar or enum member type `T` iff `T'` is assignable to `T` under existing rules (`T' == T` or `T'` inherits `T`). For a concept member type, see *Nested concept members* below: the test is satisfaction, not assignability.
- A field is *optional* if its `nullableTypeReference` carries `?`.
- A *candidate* for member `T` is a field path whose terminal field is assignable to `T`, subject to the cardinality rules.

**Cardinality rules.**

| Member form | Candidates counted | Satisfied when |
|---|---|---|
| `T` | Paths not crossing a collection; terminal field **not** optional | Exactly one candidate |
| `T?` | Paths not crossing a collection; terminal field optional **or** required | Zero or one candidate |
| `T[]` | All paths, including through collections; terminal `T`, `T?`, or `T[]` | At least one candidate (all are gathered) |

- Bare `T` is **not** satisfied by an optional field, nor by a field reachable only through a collection.
- `T?` **is** satisfied by a required field.
- `T[]` with multiple candidates is not ambiguous; it is the gather. (D1: "at least one" vs "zero or more".)
- Assignability via inheritance creates ambiguity like anything else: `first: FirstName` and `last: LastName` where both inherit `Name` are two candidates for member `Name`.

**Nested concept members (v1 restriction).** A member whose type is a concept `C'` is satisfied by a field path whose terminal field's declared type is a model that satisfies `C'` (declares `satisfies C'` or a sub-concept of it, §1.5), under the same cardinality rules. Satisfying `C'` from scattered fields of the enclosing model is **not** supported in v1.

**Ambiguity.** More than one candidate for a bare or `?` member → `CONCEPT_MEMBER_AMBIGUOUS`, naming concept, member type, and every candidate path.

### 1.5 Declaring satisfaction and resolving ambiguity

```antlr
typeDeclaration
    : typeDoc? annotation* typeModifier* typeKind identifier
        typeArguments?
        (K_Inherits listOfInheritedTypes)?
        (K_Satisfies listOfInheritedTypes)?        // NEW — reuses the list production
        (typeBody | expressionTypeDeclaration)?
    ;

// Field-level member binding. Reuses serviceOrMemberReference,
// which already parses `Person::DateOfBirth`.
fieldTypeDeclaration
    : typeExpression? inlineInheritedType? memberBinding? accessor?   // memberBinding NEW
    ;

memberBinding
    : K_Satisfies serviceOrMemberReferenceList    // each entry: Concept::Member, or a bare relationship name (§3.4.1)
    ;

K_Satisfies : 'satisfies';
```

> **Alternative considered — overload `inherits`.** `model Human inherits Person` with `Person` a concept is zero grammar change, Rejected because (a) satisfaction is not inheritance (§0 principle 8), nothing is inherited — no fields flow down — and the word will mislead readers, and (b) the field-level binding needs a keyword regardless, so `satisfies` exists anyway. Use it at both sites. If reversed, only §1.5's `typeDeclaration` line changes.

Example:

```taxi
model Human satisfies Person {
    names: {
        first: FirstName
        surname: LastName
    }
    dob: DateOfBirth
    contact: EmailAddress?
    phones: PhoneNumber[]
}
```

Ambiguity and resolution:

```taxi
model Contact satisfies Person {
    first: FirstName
    last: LastName
    dob: DateOfBirth
    primary: EmailAddress satisfies Person::EmailAddress
    secondary: EmailAddress
    phones: PhoneNumber[]
}
```

| Rule | Diagnostic |
|---|---|
| S1. A model MUST satisfy every concept in its `satisfies` list, per §1.4. | `CONCEPT_NOT_SATISFIED` (per-member detail) |
| S2. Every entry in a model's `satisfies` list MUST be a concept or a relationship (§3.4). | `SATISFIES_INVALID_TARGET` |
| S3. A member binding selects that field as **the** candidate for the referenced member; all other candidates for that member are excluded. | — |
| S4. A member binding MUST reference a concept that the enclosing model lists in `satisfies`, or an ancestor of one. `Employee::EmailAddress`, `Person::EmailAddress`, `Contactable::EmailAddress` all refer to the same merged member if `Employee inherits Person, Contactable`. | `MEMBER_BINDING_UNDECLARED_CONCEPT` |
| S5. The bound field MUST be assignable to the member type and meet its cardinality rule. | `MEMBER_BINDING_TYPE_MISMATCH` |
| S6. The same member MUST NOT be bound by more than one field. | `MEMBER_BINDING_DUPLICATE` |
| S7. A binding MAY list several members (from different concepts). | — |
| S8. A model that does not list `satisfies C` never satisfies `C`, regardless of structure. | — |
| S9. `satisfies` and `inherits` MAY both appear. Inherited fields participate in satisfaction. | — |
| S10. Member bindings are only valid inside models with a `satisfies` list. | `MEMBER_BINDING_WITHOUT_SATISFIES` |
| S11. Binding a `[]` member is an error (gather is never ambiguous). A `memberReference` with `arrayMarker` in a binding is likewise an error. | `MEMBER_BINDING_ON_GATHER` |
| S13. A `memberBinding` entry MAY be a bare relationship name instead of `Concept::Member`; it disambiguates the target end of a relationship the model realises (§3.4.1). Any other bare name is an error. | `MEMBER_BINDING_INVALID_TARGET` |
| S12. `satisfies` is permitted on `model` only, not `type` (v1). | `SATISFIES_ON_SCALAR` |

### 1.6 Compiler representation — satisfaction is late-bound

Satisfaction is a relation between a model and a concept. It is computed from the schema by a single resolver, not recorded as a supertype edge and not stored on the model.

- `M.satisfies(C)` is true iff `M` declares `satisfies C` (or a sub-concept of `C`) **and** the §1.4 projection succeeds. In v1 the declaration is required (§0 principle 2); in Phase 2 (§7) the declaration becomes optional, and only this policy changes.
- `M.inheritsFrom(C)` and `M.isAssignableTo(C)` are false. No fields are inherited from `C` (a `Concept` has none).
- `find { C }`, intent output checks and relationship checks ask `satisfies`, never `isAssignableTo`.

The resolver is pure over the schema and cached per schema. The compiler calls it for every declared `satisfies` to produce diagnostics, and the planner and projection engine call the same resolver. Nobody re-derives the bindings.

```
ConceptSatisfaction {
    model: QualifiedName
    concept: QualifiedName
    bindings: Map<MemberType, List<FieldPath>>   // one path for bare/?, one-or-more for []
}
```

`ObjectType` carries only what was declared: its `satisfies` list and any field-level member bindings (§1.5). *(Decide-then-test: that satisfaction is late-bound and schema-cached, rather than stored on the type, is a deliberate bet to be validated against Orbital and the language server.)*

### 1.7 Concepts in TaxiQL

Because a concept is a `Type`, it appears in `find`/`stream`/`map` targets with **no grammar change**: `queryInputExpressionGroup → expressionGroup → typeExpression → typeReference` already resolves it, and `parameterConstraint` already gives criteria.

```taxi
find { Person }
find { Person[] }
find { Person( FirstName == 'Jane' ) }
find { Person } as { name: FirstName, born: DateOfBirth }
```

Semantics:

1. The target resolves to the set of models that satisfy `Person` (declaring `satisfies Person` or a sub-concept of it).
2. The planner treats each satisfying model as an ordinary type target and discovers as it does today. Concepts are not supertypes, so there is no supertype discovery. Existing `using { }` / `excluding { }` restrictions apply.
3. If planning yields **more than one** distinct satisfying model reachable from the query's facts, the query fails with `QUERY_CONCEPT_AMBIGUOUS`, listing the candidates. Zero → `QUERY_CONCEPT_NO_SATISFIER`. (D7: ambiguity is judged at planning time over *reachable* models, not over every satisfier in the schema — otherwise any shared concept with two implementations is unqueryable.)
4. The result is the satisfying model, unprojected. Projections and criteria operate on it as normal. Criteria MAY reference any type in the concept's effective member set, or the type of a value in scope; any other type is `CONCEPT_MEMBER_NOT_FOUND`. The same code applies to the first `::` member after a relationship traversal that is not a member of the effective target (e.g. `hasIssuer::CreditRating` from a `Security` scope).

`given { Person = ... }` is `CONCEPT_NOT_CONSTRUCTIBLE`.

### 1.8 Relationship restrictions in concepts

A concept MAY restrict a relationship declared on it or on an ancestor, narrowing the target concept and/or cardinality. This is `owl:allValuesFrom` plus cardinality restriction, and is how layered ontologies specialise shared relationships without the base ontology anticipating it.

```taxi
// fbc (shared, upstream)
relationship hasIssuer: Security -> Issuer?

// sec (downstream)
concept Bond inherits Security {
    Isin, CouponRate,
    hasIssuer -> BondIssuer          // narrows Issuer? to exactly one BondIssuer
}
```

The source is implicit (the enclosing concept). The arrow is the same arrow as the top-level declaration.

| Rule | Diagnostic |
|---|---|
| C12. The restricted name MUST be a relationship whose source is the enclosing concept or an ancestor of it. | `CONCEPT_RESTRICTION_NOT_APPLICABLE` |
| C13. The new target MUST be the relationship's current effective target or a sub-concept of it. | `CONCEPT_RESTRICTION_WIDENS_TARGET` |
| C14. Cardinality MAY narrow (`[]` → `?` → bare) and MUST NOT widen. Mirror of C7. | `CONCEPT_RESTRICTION_WIDENS_CARDINALITY` |
| C15. Two parents restricting the same relationship differently is an error unless the child restates the restriction. Mirror of C6. | `CONCEPT_RESTRICTION_CONFLICT` |
| C16. A bare relationship name as a member (`hasIssuer` with no `->`) is an error. A restriction constrains what the target *is* when one exists; it never requires a satisfying model to contain one. There is no closed-world analogue of OWL's existential restriction, and none is provided. | `CONCEPT_RELATIONSHIP_MEMBER_NEEDS_TARGET` |
| C17. Restrictions are not data members: they take no part in concept satisfaction (§1.4) and are not projected. | — |

**Effective signature.** For a model `M`, the *effective signature* of a relationship `R` is `R`'s declaration narrowed by every restriction of `R` found on any concept in `M`'s `satisfies` list or their ancestors. Where several apply, the effective target must satisfy all of them; where they form a chain, the most specific is used for static typing. The effective signature is what §3.4's realisation check and §3.5's traversal use. For a *scope* in a projection, the same computation runs over the **declared** scope type in the query — `find { Bond }` → `Bond`'s restrictions; `find { PricedBond }` → the concepts `PricedBond` satisfies — never over the model the planner later resolves for a concept target (D7). Static typing is therefore fixed at query compile time.

A restriction never requires a model to realise the relationship. `model BondSummary satisfies Bond { isin: Isin, coupon: CouponRate }` is a valid `Bond` with no issuer in it; asking it for `hasIssuer::LegalName` sends the planner to find a realiser whose target satisfies `BondIssuer`.

---

## 2. `intent`

### 2.1 Purpose

An intent names an action, decoupled from the operation(s) that perform it. It is an interface for `call`.

### 2.2 Grammar

An intent is, syntactically, an operation signature without a service. It reuses `operationSignature` wholesale, which brings parameters (optionally named), `nullableTypeReference` for `?`/`[]`, and `operationReturnType` including the existing contract syntax. It also reuses `operationScope`.

```antlr
intentDeclaration
    : typeDoc? annotation* operationScope? K_Intent operationSignature
    ;

K_Intent : 'intent';
```

```taxi
concept ProductRequest      { ProductSku, CustomerId, Quantity }
concept PurchaseConfirmation { OrderId, ProductSku, Quantity, TotalPrice }

[[ Purchase a product on behalf of a customer. ]]
write intent Purchase(request: ProductRequest): PurchaseConfirmation( ProductSku == request::ProductSku )
```

Parameter names follow the existing rule: optional, but required to reference the parameter in a return contract. Names play **no part** in satisfaction (§2.4).

### 2.3 Static rules

| Rule | Diagnostic |
|---|---|
| I1. Each parameter type MUST be a scalar type, enum, or concept. Models are not permitted. | `INTENT_INPUT_INVALID_TYPE` |
| I2. The return type, if present, MUST be a scalar type, enum, or concept. Models are not permitted. Return is optional (void intents allowed, as for operations). | `INTENT_OUTPUT_INVALID_TYPE` |
| I3. No two parameters MAY have the same type, nor may one inherit from another. (Distinct types, not named parameters. May be relaxed later.) | `INTENT_DUPLICATE_INPUT_TYPE` |
| I4. Zero parameters permitted. | — |
| I5. Lambda parameters, varargs, and default values (all parseable via `operationParameter`) are rejected in v1. Parameter constraints (`Quantity(this > 0)`) are rejected in v1. | `INTENT_UNSUPPORTED_PARAMETER_FORM` |
| I6. Return contract uses existing contract grammar; `from param` and expressions referencing `param::Member` are validated as for operations. | existing |
| I7. `operationScope` (`read`/`write`) is optional. If present, satisfying operations MUST declare a compatible scope (§2.4). | `INTENT_SCOPE_MISMATCH` |
| I8. Name collisions are errors, as today. | existing |

### 2.4 Operations satisfying intents

```antlr
serviceOperationDeclaration
    : typeDoc? annotation* operationScope? 'operation' operationSignature satisfiesClause?   // satisfiesClause NEW
    ;

satisfiesClause
    : K_Satisfies listOfInheritedTypes
    ;
```

Every entry MUST be an intent (`SATISFIES_NON_INTENT` otherwise; relationships are realised structurally, §3.4, never by operations). v1 attaches `satisfiesClause` to `serviceOperationDeclaration` only, not `queryOperationDeclaration`, `tableDeclaration`, or `streamDeclaration`.

```taxi
service PurchasingApi {
    write operation doPurchase(CustomerPurchaseOrder, Quantity): PurchaseResponse satisfies Purchase
}
```

**The input set** of an intent is the union over its parameters of: a scalar/enum type → itself with its cardinality; a concept → its effective member set, recursively expanded for nested concept members, each with its cardinality.

**Input satisfaction.** For every parameter `P` of the operation:

- `P` is a scalar/enum type → the input set MUST contain exactly one entry assignable to `P` with compatible cardinality.
- `P` is a `parameter` model (the `K_Parameter` type modifier — the existing signal that frameworks may construct the type from known values) → for every **required** field path in `P` (recursive, not crossing collections; optional fields skipped), the input set MUST contain exactly one entry assignable to that field's type with compatible cardinality. Collection-typed fields require a `[]` entry.
- Nested models inside a `parameter` model's required fields: a non-`closed` model is recursed into (the planner builds it from its fields). A `closed`, non-`parameter` model is **not satisfiable**, as below.
- `P` is a non-`parameter` model → **not satisfiable** in v1 (the planner would have to discover it rather than construct it, which cannot be checked statically). Use `@UncheckedContract`. (D8.)
- Input set entries not consumed by any parameter are permitted.

Cardinality compatibility: entry `T` fills `T` or `T?`; `T?` fills only `T?`; `T[]` fills only `T[]`.

**Output satisfaction.** Let `O` be the intent's return type and `R` the operation's.

- `O` is a scalar/enum → `R` MUST be assignable to `O`, **or** `R` MUST be a model with exactly one field path (bare rules) assignable to `O`. Cardinality MUST match (`O[]` ↔ `R[]` or a gather in `R`).
- `O` is a concept → `R` MUST satisfy `O`, or be `R[]` of such if `O` is `O[]`.
- No `O` → `R` unconstrained.
- The intent's contract is **not** statically compared to the operation's in v1 (D3); the planner applies it at call time.

**Scope.** If the intent declares `write`, the operation MUST declare `write`. If the intent declares `read`, the operation MUST declare `read` or nothing. An undeclared intent scope imposes nothing.

**Failure** → `INTENT_NOT_SATISFIED`, e.g.:

```
Operation PurchasingApi::doPurchase does not satisfy intent Purchase:
  parameter CustomerPurchaseOrder requires ShippingAddress (field shipTo),
  not present in Purchase's inputs (ProductRequest: ProductSku, CustomerId, Quantity)
```

### 2.5 Overriding the check

Declared in the standard library using the existing `annotationTypeDeclaration`:

```taxi
annotation UncheckedContract {
    reason: String?   // nullable so a missing reason reaches U2 with its own code, rather than a generic annotation error
}
```

```taxi
service PurchasingApi {
    @UncheckedContract(reason = "Legacy API; ShippingAddress is defaulted server-side")
    write operation doPurchase(CustomerPurchaseOrder, Quantity): PurchaseResponse satisfies Purchase
}
```

| Rule | Diagnostic |
|---|---|
| U1. Disables input and output satisfaction checks (not scope checks) for every intent in the operation's `satisfies` list. | — |
| U2. `reason` is mandatory and non-empty. | `UNCHECKED_CONTRACT_REASON_REQUIRED` |
| U3. Compiler emits one warning per skipped intent (covering its input and output checks), reported on the operation declaration. | `UNCHECKED_CONTRACT_WARNING` |
| U4. Only valid on an operation with a `satisfies` clause. | `UNCHECKED_CONTRACT_WITHOUT_SATISFIES` |

At query time an unchecked operation is invoked like any other; the planner still constructs parameters from facts and fails normally if it cannot.

`@UncheckedContract` has no meaning on models or fields; there is nothing to override in structural satisfaction, which is a pure static check.

### 2.6 Intents in TaxiQL

`mutation` currently requires `typeReference memberReference` (`Service::op`). Relax `memberReference` to optional:

```antlr
mutation
    : K_Call (operationInvocation | typeReference memberReference?) typeProjection?   // memberReference? was mandatory
    ;
```

```taxi
given { ProductSku = 'ABC-123', CustomerId = 'C-9', Quantity = 2 }
call Purchase
```

Resolution at query compile time:

1. `typeReference` without `memberReference` MUST resolve to an intent (`QUERY_CALL_TARGET_NOT_INTENT` otherwise).
2. Collect every operation whose `satisfies` list names the intent. Zero → `QUERY_INTENT_NO_PROVIDER`. More than one → `QUERY_INTENT_AMBIGUOUS`, listing providers.
3. Exactly one → compile exactly as if `call Service::operation` had been written.

The result type is the operation's return type; `typeProjection` applies as normal. The intent's contract, if any, is enforced on the response as an operation contract would be.

Provider selection is deferred; when added it should reuse `serviceRestrictions` (`call Purchase using { PurchasingApi }`) rather than a new `via` keyword. `call Purchase(...)` with inline arguments is not supported in v1; facts come from `given`.

**Invariant:** intents never participate in `find` discovery.

### 2.7 Compiler representation

```
Intent {                                   // top-level, alongside types, services, functions
    name: QualifiedName
    scope: OperationScope?
    parameters: List<Parameter>            // reuse the existing operation Parameter model
    returnType: Type?
    contract: OperationContract?           // reuse
    docs, annotations
}

Operation.satisfiedIntents: List<QualifiedName>
Operation.uncheckedContract: UncheckedContract?
```

---

## 3. `relationship`

### 3.1 Purpose

A relationship names a directed, typed edge between two concepts. Maps to `owl:ObjectProperty`. It is realised by models that compose both ends, in any structure (§3.4), and traversed by name in projections (§3.5). A relationship is not a function and is never invoked: traversal is field navigation within a realiser, or a planner target for one. It is not a type either; it is its own kind of schema element (§3.6).

### 3.2 Grammar

```antlr
relationshipDeclaration
    : typeDoc? annotation* K_Relationship identifier ':' typeReference '->' nullableTypeReference relationshipBody?
    ;

// Reserved for attributes (inverse, characteristics). Empty in v1.
relationshipBody
    : '{' '}'
    ;

K_Relationship : 'relationship';
```

No new keywords. `name : ...` after a keyword follows `table foo : Type` and `stream foo : Type`; `->` is the existing token used for input → output in `lambdaSignature` and `functionExpression`. `nullableTypeReference` on the right supplies `?`/`[]`; `typeReference` on the left forbids them.

```taxi
concept Person      { FirstName, LastName, PersonId }
concept LegalEntity { LegalEntityName, LegalEntityId }

[[ The legal entity a person is employed by. ]]
relationship worksFor: Person -> LegalEntity?

relationship employs: LegalEntity -> Person[]
```

Direction is left → right. Cardinality is the right-hand `?`/`[]`. Left-side cardinality is what `inverse` will carry and is deferred with it. The optional body is the extension point for later attributes, following the `model X inherits Y { ... }` split between the declaration and its details:

```taxi
// future, not v1
relationship worksFor: Person -> LegalEntity? {
    inverse employs
}
```

`employs` is independent in v1. The parser MUST accept an empty body and reject any content (`RELATIONSHIP_BODY_UNSUPPORTED`).

The arrow declares a mapping between concepts, not something that is called. The compiler representation (§3.6) is a distinct element, not a `Function`.

### 3.3 Static rules

| Rule | Diagnostic |
|---|---|
| R1. The source (left of `->`) MUST be a concept, with no `?` or `[]`. | `RELATIONSHIP_INVALID_SOURCE` |
| R2. The target (right of `->`) MUST be a concept, optionally `?` or `[]`. Union/intersection rejected. | `RELATIONSHIP_INVALID_TARGET` |
| R3. Name collisions with types, functions, or relationships in scope are errors. | existing |

### 3.4 Realisation

A relationship is realised by a **model**, declared with `satisfies <relationship>` in the model's `satisfies` list. An instance of a realising model is one `(source, target)` pair. Structure is not prescribed: the model may embed the target under a field, hold both ends flat at one level, or anything else the projection rule accepts. Operations are never declared as realising a relationship; any read operation returning a realising model is a provider, by the same reasoning that intents never touch discovery.

```taxi
relationship worksFor: Person -> LegalEntity?

model Employer satisfies LegalEntity { legalName: LegalEntityName, lei: LegalEntityId }

// nested: target embedded under a field
model Employee satisfies Person, worksFor {
    first: FirstName
    last:  LastName
    employer: Employer?
}

// flat: both ends at one level (a CSV row, a join result)
model EmploymentRecord satisfies worksFor {
    first:     FirstName
    last:      LastName
    legalName: LegalEntityName
    lei:       LegalEntityId
}
```

**Realisation check.** `M satisfies R` where `R: S -> T` is `R`'s **effective signature for `M`** (§1.8 — the declaration, narrowed by any restrictions on concepts `M` satisfies; `T` carries cardinality `T`, `T?`, or `T[]`) holds when:

1. `M` satisfies `S` per §1.4 (declared or implied — see R4).
2. `M` satisfies `T` with `R`'s target cardinality, by exactly one of:
   - **flat** — `M` satisfies `T` directly per §1.4 (target cardinality MUST be bare or `?`; a flat row cannot hold a gather); or
   - **nested** — `M` has exactly one field path, under the cardinality rules of §1.4 for a member of type `T`/`T?`/`T[]`, whose terminal field's type is a model that satisfies `T`. Inline anonymous types cannot satisfy concepts in v1.
3. If both flat and nested apply, or more than one nested path applies, the realisation is ambiguous and MUST be resolved by a field-level binding (§3.4.1).

| Rule | Diagnostic |
|---|---|
| R4. `satisfies R` implies `satisfies S`. Listing `S` (or `T`) explicitly alongside `R` is permitted and redundant. The source check is performed regardless. | — |
| R5. Failure of step 1. | `RELATIONSHIP_SOURCE_NOT_SATISFIED` |
| R6. Failure of step 2. When the failure is against a narrowed target or cardinality, the diagnostic MUST name the concept whose restriction applied. | `RELATIONSHIP_TARGET_NOT_SATISFIED` |
| R7. Cardinality compatibility for nested paths is the concept-member rule (§1.4): field `T` satisfies target `T` or `T?`; `T?` satisfies only `T?`; `T[]` satisfies only `T[]`. | `RELATIONSHIP_TARGET_CARDINALITY_MISMATCH` |
| R8. Ambiguity per step 3. | `RELATIONSHIP_TARGET_AMBIGUOUS` |
| R9. A model MAY realise several relationships. | — |
| R10. Realisation is explicit in v1 (Phase 2, §7). A model that structurally composes both ends but does not list `R` does **not** realise `R`. | — |

#### 3.4.1 Disambiguating the target end

Field-level `satisfies <relationship>` reuses `memberBinding` (§1.5) and has exactly the role `satisfies Concept::Member` has: it selects the target end when step 2 is ambiguous. It is not a realisation on its own.

```taxi
model Employee satisfies Person, worksFor, banksWith {
    first: FirstName
    last:  LastName
    employer: Employer? satisfies worksFor
    bank:     Bank?     satisfies banksWith
}
```

| Rule | Diagnostic |
|---|---|
| R11. A field binding to `R` is only valid inside a model whose `satisfies` list includes `R`. | `RELATIONSHIP_BINDING_WITHOUT_SATISFIES` |
| R12. The bound field's type MUST be a model that satisfies `R`'s target concept, with cardinality compatible per R7. Scalar-typed fields are rejected (reference-by-key realisation is deferred). | `RELATIONSHIP_BINDING_TARGET_MISMATCH` |
| R13. The same relationship MUST NOT be bound on more than one field. | `RELATIONSHIP_BINDING_DUPLICATE` |
| R14. A field MAY bind several relationships. | — |

**Reserved: reference realisation.** `employerId: LegalEntityId satisfies worksFor` — realising by key rather than by composition — depends on the concept-identity design and is deferred (covered by R12).

### 3.5 Traversal in TaxiQL expressions

**No grammar change.** `employs::FirstName[]` already parses: `expressionGroup memberReference` where the left-hand `expressionGroup → expressionAtom → typeExpression → typeReference` is the `qualifiedName` `employs`. The change is in **name resolution**: when a `typeReference` in expression position resolves to a relationship rather than a type, it denotes the target end of that relationship for the in-scope instance.

A realising model is the unit of traversal; where the target lives inside it (a field, or the same level) is resolved by the compiler from the realisation check (§3.4) and is invisible to the query author.

```taxi
find { LegalEntity } as {
    name:  LegalEntityName
    staff: FirstName[] = employs::FirstName[]
}

find { Person } as {
    name:     FirstName
    employer: LegalEntityName? = worksFor::LegalEntityName
}
```

Resolution:

1. `worksFor` is in scope iff the current projection scope's type is the relationship's source concept, a sub-concept of it, or a model that satisfies it. The expression's static type and cardinality come from the relationship's effective signature for the scope type (§1.8): from a `Bond` scope, `hasIssuer::LegalName` is `LegalName`; from a `Security` scope it is `LegalName?`.
2. If the scope's model realises `worksFor`, the expression resolves within that instance: against the bound or unique nested target path, or against the model itself if realised flat. Nothing is invoked.
3. Otherwise the expression is a planner target: *a model that realises `worksFor`, reachable from the scope's facts*. This is the existing discovery mechanism with a new kind of target (the set of realising models, per §3.6) rather than a type. An operation is an eligible provider iff its parameters are constructible from the scope's facts under the existing rules **and** it returns a single realiser (or `realiser[]` only when the relationship's target is `[]`). The planner does not post-filter a collection of realisers by identity; that requires the deferred concept-identity design. The planner invokes read operations as it does for any projected field; it cannot invoke mutations because traversal only occurs inside `find`/`stream`/`map`. Only realisers whose target end satisfies the effective target for the scope are eligible. More than one eligible realiser reachable → `RELATIONSHIP_TRAVERSAL_AMBIGUOUS` (narrow with `using { }`); none → `RELATIONSHIP_NO_REALISATION`.
4. A relationship is never invoked and takes no arguments. `worksFor(...)` in any form is `RELATIONSHIP_NOT_CALLABLE`. Where the intended source is not the current projection scope, the existing scoped-projection mechanisms apply; no relationship-specific syntax is provided in v1.
5. `::` after a relationship follows existing member-reference semantics on the target model: it reads from inside the target end only, and never searches for a value the target end doesn't hold. A missing value is a null with a reason, as `::` on a model gives today. To look a value up starting from the target end, project it with `as` (§3.5.1). After a `[]` relationship every subsequent segment MUST carry `[]` (`TRAVERSAL_SCALAR_AFTER_COLLECTION`). Gathers flatten.
6. The expression's resolved type MUST be assignable to the field's declared type including cardinality (`TRAVERSAL_CARDINALITY_MISMATCH`).

Traversal is only defined on the right-hand side of a projection field in v1. Not as a `find` target, not in criteria.

#### 3.5.1 Projecting the target end with `as`

:status[implemented]

`rel::T` only reads. When the target end doesn't hold `T`, the query can ask for it to be looked up instead, by projecting the target end with `as`. This reuses the existing `expressionGroup typeProjection` production, so there's no grammar change:

```taxi
find { Bond[] } as {
    isin:       Isin
    issuerName: LegalEntityName? = isIssuedBy::LegalEntityName   // read from the issuer, never searched
    issuerLei:  Lei?             = isIssuedBy as Lei              // the issuer, projected to a Lei
    issuer:     isIssuedBy as { name: LegalEntityName, lei: Lei } // the issuer, projected to a new shape
}
```

Rules:

1. The input to `as` can be a relationship (`isIssuedBy as T`), or a traversal that ends in one (`isInsuredBy::hasAddress as T`). The scope rules are those of steps 1 and 4, with the same errors: the relationship must be in scope, and a later step must be one the previous step's target takes part in.
2. The traversal gives the target end: the value a realiser binds (§3.4). A relationship with no target is allowed here, since the projection says what to build. On its own, with no `::` and no `as`, it's still `RELATIONSHIP_TRAVERSAL_UNTYPED`.
3. The planner builds `T` from the target end, and may search from it, using **the target end as the only starting fact**. It doesn't add the facts of the projection scope the field sits in.

   Orbital's ordinary `as` projection passes the outer scope's facts down into the projection. Here that would give wrong answers: projecting a bond's issuer to `LegalEntityName` must not return a `LegalEntityName` the bond itself holds (eg: its trustee's), or one found from the bond's `Isin`. The value has to come from the issuer, or from what can be found starting from the issuer. If nothing can be found from the target end, the value is a null with a reason.
4. Cardinality comes from the traversal, as in step 1:
   - When the traversal gives at most one value, the result is optional (`T?`), and a bare `T` field is `TRAVERSAL_CARDINALITY_MISMATCH`. When it always gives one, the result is `T`.
   - After a `[]` relationship, each target end is projected in turn, so the projection must build a collection: `holders as LegalEntityName[]`, or `as { ... }[]`. This is the existing iteration form of `as` (`Input[] as Output[]`). Building a single value from the whole collection (the existing aggregation form, `Input[] as Output`) isn't supported here, and is `TRAVERSAL_SCALAR_AFTER_COLLECTION`, consistent with step 5.
   - Projecting a single target end to a collection (`isIssuedBy as Lei[]`) is allowed, and gives many values.
5. Projection is allowed wherever traversal is: the right-hand side of a projection field (`field: T? = rel as T`), or the field's type (`field: rel as { ... }`). Not as a `find` target, not in criteria, not in a model's fields.

The compiler emits a `ProjectingExpression` whose input is the `RelationshipTraversal` (§3.6). That's how the planner tells this apart from an ordinary projection, and knows to start from the target end alone.

### 3.6 Compiler representation

A relationship is its own top-level schema element — alongside types, services, functions, and intents — and is neither a `Type` nor a `Function`. It is not assignable, not constructible, and not invocable.

```
Relationship {
    name: QualifiedName
    source: Concept
    target: Type                             // Concept, possibly nullable / array
    realisers: List<RelationshipRealisation> // computed: every model listing this relationship in `satisfies`
    docs, annotations
}

RelationshipRealisation {
    model: QualifiedName
    targetPath: FieldPath?                   // nested: the (bound or unique) target field; flat: absent
}
```

**Expression compilation.** When a `typeReference` in expression position resolves, by name, to a `Relationship` rather than a `Type`, the compiler emits a `RelationshipTraversal` expression node — a new node kind, not a `FunctionCall` — carrying the relationship, the effective signature for the declared scope type (§1.8), and the trailing `memberReference` chain. Its static type is the effective target with the chain applied. The planner consumes the node as described in §3.5: navigate within the scope's realisation if there is one, otherwise resolve a realiser as a target.

A traversal projected with `as` (§3.5.1) is a `ProjectingExpression` whose input is the `RelationshipTraversal` (the last step, when it's a chain), and whose projection is the type to build. The traversal has no `::` member, so it gives the target end itself.

`realisers` is derived at compile time and is what the planner queries in §3.5 step 3.

### 3.7 Worked examples

These are illustrative, not normative; where they disagree with §3.4–3.5, the rules win.

#### Example A — one relationship, three systems, no structure in common

```taxi
concept Person      { PersonId, FirstName, LastName }
concept LegalEntity { LegalEntityId, LegalEntityName }

relationship worksFor: Person -> LegalEntity?
```

Three systems expose the edge three different ways, and none of them knows about the others:

```taxi
// HR system: employee record embeds the employer
model HrEmployer satisfies LegalEntity { id: LegalEntityId, name: LegalEntityName }
model HrEmployee satisfies Person, worksFor {
    id:       PersonId
    first:    FirstName
    last:     LastName
    employer: HrEmployer?
}
service HrApi {
    operation employee(PersonId): HrEmployee
}

// Payroll export: one flat CSV row per employment
model PayrollRow satisfies worksFor {
    personId:   PersonId
    first:      FirstName
    last:       LastName
    entityId:   LegalEntityId
    entityName: LegalEntityName
}
service PayrollFeed {
    operation rows(): PayrollRow[]
}

// CRM: knows people, knows nothing about employers
model CrmContact satisfies Person { id: PersonId, first: FirstName, last: LastName, email: EmailAddress }
service CrmApi {
    operation contact(PersonId): CrmContact
}
```

Compiler output: `worksFor.realisers = [HrEmployee (targetPath: employer), PayrollRow (flat)]`. `CrmContact` satisfies `Person` but is not a realiser.

Query 1 — the scope already holds the edge:

```taxi
given { PersonId = 'p-1' }
find { HrEmployee } as {
    name:     FirstName
    employer: LegalEntityName? = worksFor::LegalEntityName
}
```

`HrEmployee` realises `worksFor`; the expression resolves to `employer.name` in-place. One call to `HrApi::employee`, nothing else.

Query 2 — the scope does not hold the edge:

```taxi
given { PersonId = 'p-1' }
find { CrmContact } as {
    name:     FirstName
    employer: LegalEntityName? = worksFor::LegalEntityName
}
```

`CrmContact` doesn't realise `worksFor`, so the expression becomes a planner target: *a realiser of `worksFor` reachable from `{ PersonId }`*. `HrApi::employee` is eligible (takes `PersonId`, returns one realiser). `PayrollFeed::rows` is **not**: it returns `PayrollRow[]` for a `?` target and the planner has no way to pick the row for this person (post-filtering by identity is deferred with concept identity). So the planner calls `HrApi::employee` and takes `employer.name`. The query author never named `HrEmployee`, `employer`, or `employee()`.

Had the payroll system instead exposed `operation employment(PersonId): PayrollRow`, two eligible realisers would be reachable → `RELATIONSHIP_TRAVERSAL_AMBIGUOUS`, and the author narrows:

```taxi
given { PersonId = 'p-1' }
find { CrmContact } as {
    name:     FirstName
    employer: LegalEntityName? = worksFor::LegalEntityName
} using { HrApi }
```

Now one realiser.

Query 3 — the same edge, asked of the concept rather than a model:

```taxi
given { PersonId = 'p-1' }
find { Person } as {
    name:     FirstName
    employer: LegalEntityName? = worksFor::LegalEntityName
} using { HrApi }
```

`find { Person }` resolves to the single reachable `Person` satisfier under the `using` restriction (`HrEmployee`), and the traversal resolves in-place. Nothing in this query mentions a system or a structure.

#### Example B — two relationships between the same concepts

```taxi
relationship worksFor:  Person -> LegalEntity?
relationship banksWith: Person -> LegalEntity[]

model Bank satisfies LegalEntity { ... }

model KycProfile satisfies Person, worksFor, banksWith {
    id:       PersonId
    first:    FirstName
    last:     LastName
    employer: HrEmployer? satisfies worksFor      // two LegalEntity-satisfying fields:
    banks:    Bank[]      satisfies banksWith     // bind, or RELATIONSHIP_TARGET_AMBIGUOUS
}
```

Without the bindings, both `employer` and `banks` are candidate target ends for both relationships (cardinality would rule `banks` out for `worksFor`, but `employer` alone can't distinguish `worksFor` from a would-be single-bank `banksWith`). The bindings make the compiler's choice explicit, and `worksFor::LegalEntityName` versus `banksWith::LegalEntityName[]` now pick different fields by name — which plain projection of `LegalEntityName` from `KycProfile` could not do.

#### Example C — layered ontology with narrowing (FIBO-shaped)

```taxi
// package fbc (upstream, shared)
concept Security { Isin, SecurityName }
concept Issuer   { LegalEntityId, LegalEntityName }
relationship hasIssuer: Security -> Issuer?

// package sec (downstream)
concept BondIssuer inherits Issuer { CreditRating }
concept Bond inherits Security {
    CouponRate, MaturityDate,
    hasIssuer -> BondIssuer               // every Bond's issuer is a rated BondIssuer, exactly one
}
```

`fbc` is untouched. `sec` restricts the range and drops the optionality.

```taxi
// Reference-data system: bond record embeds the issuer
model RefDataIssuer satisfies BondIssuer { id: LegalEntityId, name: LegalEntityName, rating: CreditRating }
model RefDataBond   satisfies Bond, hasIssuer {
    isin:     Isin
    name:     SecurityName
    coupon:   CouponRate
    maturity: MaturityDate
    issuer:   RefDataIssuer                // checked against the effective signature: BondIssuer, exactly one
}

// Pricing system: knows bonds, has no issuer data
model PricedBond satisfies Bond {
    isin: Isin, name: SecurityName, coupon: CouponRate, maturity: MaturityDate, price: Price
}

// Legacy system: a Security-level realiser with a plain Issuer
model LegacyIssuance satisfies hasIssuer {
    isin: Isin, name: SecurityName, issuerId: LegalEntityId, issuerName: LegalEntityName
}
```

What the compiler does:

- `RefDataBond` passes: its `issuer` field is a bare `RefDataIssuer`, which satisfies `BondIssuer`. Had it been `RefDataIssuer?`, or a model satisfying only `Issuer`, the error would be `RELATIONSHIP_TARGET_NOT_SATISFIED … restricted by sec.Bond to BondIssuer`.
- `PricedBond` passes: a valid `Bond` with no issuer in it. Nothing is required of it.
- `LegacyIssuance` passes: it realises `hasIssuer` at `Security` level (flat, target `Issuer?` satisfied by a plain issuer). It is *not* eligible as a target for traversals from a `Bond` scope, because its target end does not satisfy `BondIssuer`.

What the query author sees:

```taxi
given { Isin = 'XS123' }
find { PricedBond } as {
    price:  Price
    issuer: LegalEntityName = hasIssuer::LegalEntityName     // static type LegalEntityName — no ? — because scope is a Bond
    rating: CreditRating    = hasIssuer::CreditRating        // available because the effective target is BondIssuer
}
```

`PricedBond` doesn't realise `hasIssuer`; the planner looks for a realiser reachable from `{ Isin }` whose target satisfies `BondIssuer`. `RefDataBond` qualifies; `LegacyIssuance` is filtered out. From a `Security` scope the same expression would be `LegalEntityName?`, `CreditRating` would be unavailable, and `LegacyIssuance` would be eligible.

#### Example D — what is deliberately not expressible

- "Every `Bond` model must contain its issuer" — no (C16). Realisers are opt-in; concepts constrain what an issuer *is*, not that one is present.
- "This operation is the way to get an issuer" — no. Operations return realisers; the planner finds them. Restricting with `using { }` is the query author's tool, not the schema author's.
- "`hasIssuer` realised by an `IssuerId` field" — not yet (R12). Reference-by-key waits on concept identity.

---

## 4. Grammar delta — summary

| Site | Change |
|---|---|
| `toplevelObject` | `+ conceptDeclaration \| intentDeclaration \| relationshipDeclaration` |
| new | `conceptDeclaration`, `conceptBody`, `conceptMember` (§1.2) — `conceptMember` has a second alternative `identifier '->' nullableTypeReference` for restrictions (§1.8) |
| new | `intentDeclaration : typeDoc? annotation* operationScope? K_Intent operationSignature` |
| new | `relationshipDeclaration : typeDoc? annotation* K_Relationship identifier ':' typeReference '->' nullableTypeReference relationshipBody?`; `relationshipBody : '{' '}'` |
| `typeDeclaration` | `+ (K_Satisfies listOfInheritedTypes)?` after `inherits` (entries are concepts or relationships) |
| `fieldTypeDeclaration` | `+ memberBinding?` before `accessor?`; `memberBinding : K_Satisfies serviceOrMemberReferenceList` (entries are `Concept::Member` or a relationship name, the latter as a disambiguator only) |
| `serviceOperationDeclaration` | `+ satisfiesClause?`; `satisfiesClause : K_Satisfies listOfInheritedTypes` |
| `mutation` | `memberReference` → `memberReference?` on the `typeReference` alternative |
| lexer | `K_Concept`, `K_Intent`, `K_Relationship`, `K_Satisfies` |
| `identifier` | add the four new keywords if it does not break parsing |

Unchanged and reused: `typeReference`, `nullableTypeReference`, `listOfInheritedTypes`, `memberReference`, `serviceOrMemberReference(List)`, `operationSignature`, `operationParameter(List)`, `operationReturnType` (contracts), `operationScope`, `annotation`, `annotationTypeDeclaration`, `typeDoc`, `parameterConstraint`, `typeProjection`, `serviceRestrictions`, `functionCall`.

---

## 5. Diagnostics — required content

Every satisfaction failure MUST report the declaring element, the target, and the specific member/parameter/field that failed. Ambiguity errors MUST list every candidate path and hint `resolve with 'satisfies <Concept>::<Type>' on the intended field, or introduce a more specific type`. Missing-member errors MUST state the required type and cardinality and the types that were available.

Ambiguity on `::` against a statically known model type SHOULD become a compile error, consistent with concept satisfaction; runtime null-on-ambiguity is retained where the scope type is not statically resolvable (D4).

---

## 6. Decisions taken and open

**Taken:**

- Concepts are `Type`s (spike, §0 principle 7) but never supertypes of models. Satisfaction is a late-bound relation computed by one schema-cached resolver (§1.6), separate from inheritance and assignability.
- Explicit-only satisfaction for all three primitives in v1.
- `inherits` for concept extension; `satisfies` for model→concept and operation→intent/relationship; `satisfies Concept::Member` for field-level binding.
- Intent = `operationSignature` with optional `operationScope`; relationship = `name: Source -> Target` with cardinality on the target and an optional (empty, v1) body for future attributes. No new contract or cardinality syntax anywhere.
- `@UncheckedContract(reason)` as a stdlib annotation type.
- `call Intent` via relaxed `mutation`; `find { Concept }` via existing type resolution.
- Relationships realised by models (`model X satisfies worksFor` — an instance is one pair, any structure), never by declared operations; providers fall out of discovery. Field-level `satisfies worksFor` only disambiguates the target end.
- A relationship is neither a `Type` nor a `Function` in the compiler: its own schema element, with a dedicated `RelationshipTraversal` expression node. It is never invoked. Traversal via existing `expressionGroup memberReference`; only name resolution changes.
- Concept-member cardinality conflicts on inheritance are errors unless restated. Duplicate intent input types are errors.
- Relationship narrowing lives on the concept (`hasIssuer -> BondIssuer` in the body), never as generics on the relationship. Restrictions narrow target and cardinality only; they never require a model to realise the relationship. Bare relationship names as concept members are rejected.

**Open — implement the stated default, flag for review:**

- **D1.** `T[]` member requires ≥1 candidate. *Default: yes.*
- **D2.** Nested concept members satisfied only by a field whose model satisfies the concept. *Default: yes (v1).*
- **D3.** Intent contract not statically compared to operation contract. *Default: applied at call time.*
- **D4.** `::` ambiguity on a statically known model → compile error. *Default: yes.*
- **D5.** `A::B[]::C` — map or error. *Default: error.* Revisit separately.
- **D6.** Keywords (`concept`, `intent`, `relationship`, `satisfies`) are placeholders.
- **D7.** `find { Concept }` ambiguity judged over *reachable* models at planning time, not all satisfiers in the schema. *Default: reachable.*
- **D8.** Non-`parameter` model parameters cannot be statically satisfied by an intent. *Default: error; `@UncheckedContract` to override.*

---

## 7. Phasing and non-goals

**Phase 2 — inference (duck typing), introduced uniformly:**

- A model that structurally satisfies a concept (per §1.4, unambiguously) is treated as satisfying it without declaring `satisfies`.
- A model that passes the realisation check (§3.4) for a relationship realises it without declaring `satisfies <relationship>` — **iff** exactly one relationship between that source and that target with compatible cardinality exists. Two or more → the model realises nothing and the compiler warns; the explicit declaration disambiguates.
- Compiler/IDE hints for inferred matches; inlay display of satisfied concepts and realised relationships.
- **Never** for intents. Operation→intent satisfaction remains explicit in every phase.
- Break-at-distance policy: adding a field or a relationship that newly creates ambiguity in an *inferred* satisfaction is a warning naming the affected concepts/relationships; in a *declared* satisfaction it is an error.

**Deferred, no phase assigned:**

- Provider selection on `call Intent` (reuse `using { }`).
- Relationship inverse, source-side cardinality, hierarchy (`rdfs:subPropertyOf` — complementary to, not replaced by, §1.8 restrictions), characteristics (the empty body is reserved for these).
- Reference realisation by key (`employerId: LegalEntityId satisfies worksFor`) — depends on concept identity.
- OWL/RDF import/export and `@Iri`.
- `satisfies` on `query`/`table`/`stream` declarations or on scalar `type`s.
- Generic concepts; union/intersection concept members.
- Traversal in criteria or as a `find` target; `call Intent(...)` with inline arguments.
- `A::B[]::C` semantics (D5).
- A concept-level common type (`closestCommonConcept`). `closestCommonType` stays type-only and never returns a concept.

---

## 8. Implementation notes

**Step zero.** Add `K_Concept`, `K_Intent`, `K_Relationship`, `K_Satisfies` to the `identifier` alternatives and run the full existing schema corpus. `intent` and `concept` are plausible field names in the wild; nothing else lands until this is green.

**Suggested cut.** The Taxi compiler side is self-contained and fully testable without Orbital: grammar, `Concept`, satisfaction checks (§1.4–1.5), restrictions (§1.8), intent checks (§2.4), schema model (§1.6, §2.7, §3.6). Query-time work — D7 resolution of `find { Concept }`, traversal via the planner (§3.5 step 3), the `call Intent` rewrite (§2.6) — lives in Orbital's query compiler and planner and can follow.

**Planner target for traversal.** Implement "a realiser of `R` reachable from these facts" naively: filter `R.realisers` by the effective target for the scope, try each as an ordinary type target, and treat more than one success as ambiguous. Do not teach the search a new target kind.

**Result type of `find { Concept }`.** At compile time it is the `Concept`; at runtime the instances are models. Anything downstream that assumes a query's result type is an `ObjectType` (serialisation, schema-driven UI) needs to accept a `Concept` and read the instance's actual type.

**D8 (confirmed).** For top-level operation parameters, Orbital constructs only scalars and `parameter` models (`ParameterFactory.canConstructType`). Inside a parameter model, nested fields are constructed unless the model is `closed`. §2.4 reflects both.

---

## 9. Test matrix (minimum)

**Grammar**
1. Each of `concept`, `intent`, `relationship` parses at top level inside and outside `namespace { }` blocks.
2. `concept` body accepts `T`, `T?`, `T[]`, trailing commas, docs and annotations on members.
3. `satisfies` on model after `inherits`; on field before `=`; on operation after return contract.
4. `call Purchase` and `call Service::op` both parse; `call Purchase as { ... }` parses.
5. Existing test corpus passes unchanged (no regressions from relaxed `mutation` or new keywords).

**Concept**
6. Model satisfies concept with nested fields — bindings recorded with nested paths.
7. Two required same-typed fields, bare member — `CONCEPT_MEMBER_AMBIGUOUS`; binding resolves; other field excluded.
8. Optional field vs bare member — fails; vs `?` — passes. Required field vs `?` — passes.
9. Field through collection vs bare — fails; vs `[]` — gathered.
10. Single `T` field vs `T[]` member — passes.
11. Inheritance-based assignability creating ambiguity — fails; binding resolves.
12. `inherits` merge: identical merges; cardinality conflict errors; restated in child passes; widened errors.
13. Binding to undeclared concept — `MEMBER_BINDING_UNDECLARED_CONCEPT`; binding on `[]` — `MEMBER_BINDING_ON_GATHER`.
14. Concept as model field / operation param / `given` fact / `model inherits` — `CONCEPT_NOT_CONSTRUCTIBLE`.
15. `Human.satisfies(Person)` true after `satisfies`; `Human.isAssignableTo(Person)` and `Human.inheritsFrom(Person)` false; no fields inherited; `closestCommonType` of two `Person`-satisfying models is not `Person`.
16. `find { Person }` with 0 / 1 / 2 reachable satisfiers; `using { }` narrows to one.
17. Structurally matching model without `satisfies` — is **not** a satisfier.
17a. Restriction `hasIssuer -> BondIssuer` on a concept inheriting `Security` — accepted; on an unrelated concept — `CONCEPT_RESTRICTION_NOT_APPLICABLE`; to a non-sub-concept target — `_WIDENS_TARGET`; `?` → `[]` — `_WIDENS_CARDINALITY`; conflicting parent restrictions — `_CONFLICT` unless restated; bare `hasIssuer` member — `CONCEPT_RELATIONSHIP_MEMBER_NEEDS_TARGET`.
17b. Restrictions take no part in concept satisfaction: a model with no issuer satisfies `Bond`.

**Intent**
18. Params spread across a `parameter` model and a scalar satisfy a one-concept intent.
19. `parameter` model with a required field absent from the input set — `INTENT_NOT_SATISFIED` naming the field.
20. Non-`parameter` model param — error; `@UncheckedContract(reason)` — warning; no `reason` — error.
21. Scalar output, return model contains it unambiguously — passes; ambiguously — fails.
22. Concept output, return model does not satisfy it — fails.
23. Duplicate input types — `INTENT_DUPLICATE_INPUT_TYPE`. Named params used in contract — passes; names ignored for satisfaction.
24. `write intent` satisfied by `read operation` — `INTENT_SCOPE_MISMATCH`.
25. `call Intent` with 0 / 1 / 2 providers; `call NotAnIntent` — `QUERY_CALL_TARGET_NOT_INTENT`.
26. `find { Price }` invokes an operation returning `Price` irrespective of intents.

**Relationship**
27. Declaration with `?` / `[]` / bare target; `Person[] -> ...` — `RELATIONSHIP_INVALID_SOURCE`; model target — `RELATIONSHIP_INVALID_TARGET`; empty `{ }` accepted; `{ inverse x }` — `RELATIONSHIP_BODY_UNSUPPORTED`.
28. Nested realiser: `model Employee satisfies Person, worksFor { employer: Employer? }` — recorded with `targetPath = employer`.
29. Flat realiser: `model EmploymentRecord satisfies worksFor { FirstName, LastName, LegalEntityName, LegalEntityId }` — recorded with no `targetPath`; source satisfaction implied by R4.
30. Source not satisfied — `RELATIONSHIP_SOURCE_NOT_SATISFIED`; target not satisfied — `_TARGET_NOT_SATISFIED`; `employer: Employer` vs `LegalEntity[]` target — `_TARGET_CARDINALITY_MISMATCH`; flat realiser vs `[]` target — `_TARGET_NOT_SATISFIED`.
31. Two nested target paths (`employer`, `bank`) — `RELATIONSHIP_TARGET_AMBIGUOUS`; field binding resolves; binding without model-level `satisfies` — `_BINDING_WITHOUT_SATISFIES`; scalar-typed binding — `_BINDING_TARGET_MISMATCH`; bound twice — `_BINDING_DUPLICATE`.
32. Model that structurally composes both ends without listing the relationship is **not** a realiser (v1).
33. `worksFor::LegalEntityName` where the scope model realises `worksFor` (nested and flat variants) — resolves within the instance, invokes nothing.
33a. Same, where the scope model does not realise it but a read operation returns a realiser reachable from the scope's facts — planner invokes it. Two such realisers reachable — `RELATIONSHIP_TRAVERSAL_AMBIGUOUS`; none — `RELATIONSHIP_NO_REALISATION`.
33b. A `write` operation returning a realiser is never invoked by traversal.
33c. Effective signature: `model X satisfies Bond, hasIssuer { issuer: PlainIssuer? }` — `RELATIONSHIP_TARGET_NOT_SATISFIED` naming `Bond`; with `issuer: RatedIssuer` (satisfies `BondIssuer`) — passes.
33d. From a `Bond` scope, `hasIssuer::LegalEntityName` has static type `LegalEntityName`; from a `Security` scope, `LegalEntityName?`. A `Security`-level realiser with a plain `Issuer` target is eligible from the `Security` scope and filtered out from the `Bond` scope.
34. `employs::FirstName` after a `[]` relationship — `TRAVERSAL_SCALAR_AFTER_COLLECTION`; `employs::FirstName[]` — flattened.
35. `worksFor(this.id)::LegalEntityName` and `worksFor()` — `RELATIONSHIP_NOT_CALLABLE`. (`worksFor(this)` does not parse: a bare `this` is not a valid argument.)
36. Scope type neither is nor satisfies the relationship's source — symbol not in scope.
