# Qualified values for context-dependent scalars

- Status: accepted
- Deciders: Marty Pitt
- Date: 2026-07-07
- Tags: type-system, models, taxiql, constraints

Technical Story: qualified values design — see [`design-notes/taxi-qualified-values.md`](../design-notes/taxi-qualified-values.md) and the [implementation plan](../design-notes/taxi-qualified-values-implementation-plan.md). User-facing docs: [`/docs/language/qualified-values`](../docs2.0/src/pages/docs/language/qualified-values.mdx).

## Context and Problem Statement

Some scalar values are semantically incomplete without an accompanying fact. A product name means little without a **language**; a monetary amount needs a **currency**; a measurement needs a **unit**. Today a bare `type ProductName inherits String` carries no way to say "this value is meaningless until you also know its language", and no way to say where that language comes from in a given payload.

Producers place the accompanying fact in wildly different structural positions — absent (asserted at the API boundary), as a map key, encoded in a field name, as a sibling field, or in a wrapper object. Taxi needs to express two independent things:

- the **requirement**: this type needs a qualifier of type `T`, and
- the **provision**: here is where the qualifier's value comes from in *this* payload.

Crucially, a value's requirements should be part of the taxonomy (shared, semantic), while its provision is per-model and per-producer — and the two must be checked together at compile time so that a schema which compiles has no ambiguous or unresolved qualifiers.

## Decision Drivers

- Requirements belong in the taxonomy; provisions are per-producer and structurally diverse.
- A compiling schema must guarantee that every qualified value has exactly one statically-determined binding path — no silent first-wins, no ambiguity.
- Qualifiers must **not** enter type identity (a `ProductName` is still a `ProductName`, assignable as one, regardless of language) — otherwise discovery/assignability need variance rules.
- Filtering by a qualifier should reuse existing constraint syntax and semantics unchanged; only qualifier *assignment* should be new.
- The feature must be retrofit-safe: adding qualifier machinery to the language must not change the meaning of existing schemas (`Map<Language, Sku>`, a field named `key`, etc.).
- Keep the compiler honest about what it can prove statically versus what the query engine must enforce at runtime.

## Considered Options

The core question — *how do you attach "needs a language" to a type, and discharge it per producer?* — admits several designs. Each was considered and rejected in favour of **typed qualifiers with local-or-explicit scoping** (design §9):

- **Generics with literal/enum arguments** — `ProductName<Language.EN>`.
- **Subtype-per-value explosion** — `EnglishProductName`, `GermanProductName`, … as the primary mechanism.
- **Qualifier inference on models** — derive a model's requirements from its fields.
- **Defaults on type declarations** — `qualified by Language = 'en'`.
- **Named qualifier slots** — `qualified by lang: Language`.
- **A `given (...)` provider construct** on models.
- **Map-entry-as-implicit-scope** — a map key silently discharging its value's qualifier.
- **`key` as a reserved magic identifier** — non-renameable.

## Decision Outcome

Chosen design: **typed (not named) qualifiers, declared on types with `qualified by`, discharged by local-or-explicit resolution, using `=` for assignment against the existing `==` constraint syntax, with map keys exposed as renameable binders.**

### The requirement

```taxi
type ProductName inherits String qualified by Language     // scalar requirement
model Details qualified by Language { ... }                 // re-raised model requirement
type EnglishProductName inherits ProductName(Language = 'en')  // discharged in a subtype
```

Qualifiers are identified by their semantic **type**, not a slot name — the type is the name. Same-type-twice (`qualified by Currency, Currency`) is an error; use semantic subtypes (`BaseCurrency`, `QuoteCurrency`). Model requirements are declared, never inferred. A declared-but-unused requirement is a warning (contract-first is allowed).

### The provision — `=` vs `==`

Only one thing is new syntax. `Type(Q == v)` is the **existing constraint**, unchanged — an acceptance criterion satisfied by the query engine. `Type(Q = v)` is **new** — a declarative assignment binding a fact. Assignment is legal only where the qualifier isn't otherwise resolvable; re-assigning an already-resolvable qualifier, or testing (`==`) one that can never be resolved, are both compile errors.

### Resolution — local or explicit

Per qualifier per qualified leaf in a model body, resolution runs ordered tiers, and **exactly one binding must result**:

1. explicit assignment on the field;
2. exactly one in-scope sibling provider (a field whose type is/inherits the qualifier type; collections excluded);
3. a matching `qualified by` on the enclosing model (re-raises to usage sites);
4. otherwise → compile error.

Ambiguity is an error. A model-level requirement shadowed by an in-scope provider is an error unless every affected leaf is explicitly bound. Anything crossing a structural boundary — model nesting, map entries, service contracts — must be explicit; there is no outward walk. The obligation terminates at a usage site, an operation contract, or query scope.

### Map keys as binders

A map entry is **not** an implicit scope. The key is exposed as a named binder and bound with ordinary tier-1 assignment: `Map<Language, ProductName(Language = key)>`. `key` is implicitly declared only in the simple, unambiguous case; it is explicitly renameable (`Map<lang: Language, ...>`), following Kotlin's `it` model.

### Positive Consequences

- A compiling schema has, for every qualified value, exactly one statically-known binding path — the design's central invariant.
- Qualifiers stay out of type identity, so assignability and discovery are unaffected: a `ProductName` is a `ProductName`.
- Filtering reuses existing constraints verbatim — no new runtime constraint behaviour, only new vocabulary (referencing a type's qualifiers by name).
- Retrofit-safe: `Map<Language, Sku>` and existing `key` fields are untouched; the *bound value* can be a per-instance expression while the *binding path* is static.
- All five producer patterns (§8 A–D; E via the sibling stand-in) are expressible with one taxonomy.

### Negative Consequences

- Adding `qualified by` to a published type is a breaking change for every usage — intentional, but requires migration tooling to enumerate affected sites.
- One strictness check (singular target vs multi-variant source) is *partially* runtime, because it depends on source data — accepted deliberately.
- Case E (generic containers) is not statically resolvable, because Taxi has no generic models (see Limitations).

## Pros and Cons of the Options

### Generics with literal/enum arguments (`ProductName<Language.EN>`)

- Bad, because it puts the qualifier into type identity, forcing variance rules over the discovery join key.
- Bad, because it needs values-in-type-position machinery Taxi doesn't have.
- Bad, because it can't express runtime qualifiers (a sibling field's value) at all.

### Subtype-per-value explosion (`EnglishProductName`, …)

- Bad, because it's O(types × values) and the value↔type relationship is encoded only in a naming convention, not machine-readable.
- Note: subtype discharge is *retained* as a targeted tool (§2.3) — `type EnglishProductName inherits ProductName(Language = 'en')` — just not as the primary mechanism.

### Qualifier inference on models

- Bad, because it makes a model's requirement set an invisible contract; adding a field becomes a silent breaking change with errors at distant usage sites.

### Defaults on type declarations (`qualified by Language = 'en'`)

- Bad, because a silent semantic default propagates mislabelled data. Assertions belong at source boundaries (operation contracts, usage-site assignments), where a human vouches for them.

### Named qualifier slots (`qualified by lang: Language`)

- Bad, because the name adds nothing — the semantic type already *is* the name, and idiomatic Taxi resolves by type.

### A `given (...)` provider construct

- Bad, because it's superseded by checked assignment in the constraint block, which reuses existing plumbing and diagnostics.

### Map-entry-as-implicit-scope

- Bad, because it assumes the key semantically *is* the value's qualifier, which the type signature cannot guarantee (e.g. audience-language keys over fixed-language content).
- Bad, because it silently starts binding the moment a qualifier is retrofitted onto an existing value type.
- Bad, because it crosses a structural boundary implicitly, violating local-or-explicit scoping. Replaced by explicit key binders.

### `key` as a reserved magic identifier (non-renameable)

- Bad, because it clashes with `key` as a common field name, forcing precedence rules and escape hatches.
- Bad, because it can't address outer keys in nested maps, and invites more reserved identifiers. Replaced by the implicitly-declared, explicitly-renameable binder.

## Implementation decisions that refined the design

The implementation (branch `qualified-values`, phases 1–6) made several concrete choices where the design delegated, or where it proved simpler to draw the line differently:

- **D1 — No generated binder names (sanctioned simplification).** The design floated deterministic generated names (`key0`, `key1`, …) on clash/nesting. The implementation takes the design's own sanctioned simplification: the implicit `key` binder exists **only** in the simple case (value type has an undischarged qualifier, `key` is free, map is outermost); on any clash or nesting there is **no** implicit binder and no generated names — the compiler requires an explicit named binder. This preserves every guarantee (no shadowing, no silent capture) with far less compiler machinery.
- **`==`-legality is scoped to where it matters.** The "`==` on a never-resolvable qualifier is an error" check lives at operation return contracts (where assertion via `=` is the intended tool, and the diagnostic suggests it); it is not a blanket ban that would trip resolvable cases.
- **Projections resolve residual qualifiers at runtime, not via a fourth tier.** Rather than inventing a tier-4 for query scope, projections attach qualifier facts as records are discovered and let downstream expressions/constraints read them. The compiler keeps only a conservative static guard: a singular unconstrained qualified target against a statically multi-variant source is an error.
- **Explicit-binder normalisation on write.** `SchemaWriter` round-trips everything; an implicit `key` is re-emitted explicitly (`Map<key: Language, ...>`). The regenerated form is fully explicit and recompiles to identical bindings.
- **`this` semantics unchanged (D4);** `qualified` is a soft keyword (D6); `qualified by` is admitted only on `type`/`model` declarations (D7). Qualifier assignments are modelled as a new `Constraint` subtype riding existing plumbing (D2), with resolved bindings materialised on `Field` (D3) and map binders stored on `MapType` (D5).

## Limitations

- **Generic containers (design §8-E) are not statically resolvable.** Taxi models don't support generic type parameters today (`model LocalisedValue<T> { value: T }` doesn't compile — pre-existing, independent of this feature). The non-generic **sibling-discriminator** pattern (case D) covers the same ground. If Taxi gains generic models, Case E would resolve against the instantiated member type exactly like Case D.
- **Map-valued qualified types in operation return/parameter positions** are not yet supported; the compiler reports a clear error.
- **Wire representation is out of scope for v1** — qualifiers ride as attached facts and don't appear in output JSON unless the target shape reifies them.
- **Grouping expressions** (`Map<Q, V>` projection targets, §5.3) are deferred to the expression-language surface.
- **Runtime behaviours** — multi-variant record failure and null/thrown qualifier expressions — are enforced by the query engine, not the compiler.

## Links

- Design: [`design-notes/taxi-qualified-values.md`](../design-notes/taxi-qualified-values.md)
- Implementation plan and decisions D1–D7: [`design-notes/taxi-qualified-values-implementation-plan.md`](../design-notes/taxi-qualified-values-implementation-plan.md)
- User documentation: [`docs2.0/src/pages/docs/language/qualified-values.mdx`](../docs2.0/src/pages/docs/language/qualified-values.mdx)
