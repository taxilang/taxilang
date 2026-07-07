# Taxi Language Design: Qualified Values

**Status:** Implemented (branch `qualified-values`). See the [ADR](../language-design-decisions/20260707-qualified-values-for-context-dependent-scalars.md) for the decision record and the [user docs](../docs2.0/src/pages/docs/language/qualified-values.mdx) for the schema-author guide. Where the implementation refined this design (notably the D1 no-generated-binder-names simplification, and query-scope residuals resolving at runtime rather than via a fourth tier), the [implementation plan](./taxi-qualified-values-implementation-plan.md) and ADR are authoritative.
**Scope:** Type system, model declarations, TaxiQL query semantics

## 1. Motivation

Some scalar values are semantically incomplete without an accompanying fact: a product name requires a language; a monetary amount requires a currency; a measurement requires a unit. We call the value a **qualified value** and the accompanying fact its **qualifier**.

Producers place qualifiers in wildly different structural positions — absent (implicit), as map keys, encoded in field names, as sibling fields, or in wrapper objects. Taxi must express both:

- the **requirement**: this type needs a qualifier of type T
- the **provision**: here is where the qualifier's value comes from in this payload

Design principles: qualifiers live outside type identity (no generic explosion); resolution follows lexical scoping; unresolved or ambiguous qualifiers are compile errors; filtering by qualifier reuses existing constraint syntax and semantics unchanged — only qualifier *assignment* is new.

## 2. Declaring the requirement

### 2.1 On scalar types

```taxi
type Language inherits String

type ProductName inherits String qualified by Language
type ProductDescription inherits String qualified by Language
```

Qualifiers are **typed, not named**. The semantic type is the name. Multiple qualifiers are comma-separated:

```taxi
type Price inherits Decimal qualified by Currency, TaxTreatment
```

**Same-typed multiple qualifiers are illegal.** `qualified by Currency, Currency` does not compile. Use semantic subtypes:

```taxi
type BaseCurrency inherits Currency
type QuoteCurrency inherits Currency
type FxRate inherits Decimal qualified by BaseCurrency, QuoteCurrency
```

### 2.2 On models

A model containing qualified types whose qualifiers are not discharged internally **must** declare them:

```taxi
model Details qualified by Language {
    name: ProductName
    description: ProductDescription
}
```

This re-raises the obligation: every usage site of `Details` must discharge `Language` under the rules in §3. Declaration is mandatory, never inferred — the qualifier set is part of the model's public contract, and inference would make adding a field a silent breaking change with errors reported at distant usage sites.

A declared-but-unused qualifier is a **warning**, not an error (permits contract-first declaration).

### 2.3 On subtypes

A qualifier may be discharged in an inheritance clause:

```taxi
type EnglishProductName inherits ProductName(Language = 'en')
```

`EnglishProductName` is assignable wherever `ProductName` is expected; its `Language` qualifier is permanently bound. Subtypes may add qualifiers; they may not remove inherited ones.

## 3. Resolution rules

For each qualifier of each qualified leaf in a model body, resolution proceeds through ordered tiers. **Exactly one binding must result.**

1. **Explicit assignment** on the field: `ProductName(Language = <expr>)` → bound.
2. **Exactly one in-scope provider**: a sibling field in the same model body whose type is (or inherits from) the qualifier type → bound.
3. **A matching `qualified by` on the enclosing model** → bound to the external obligation.
4. **Nothing resolvable** → compile error.

**Ambiguity is an error.** Two candidates within the same tier (e.g. two `Language`-typed siblings) → compile error; fix with an explicit assignment. A declared model-level qualifier coexisting with an in-scope provider of the same type is also an error unless every affected leaf is explicitly bound — silent shadowing of an external parameter is never permitted.

Model-level assignment (e.g. `Details(Language = 'en')` at a usage site) discharges **all** matching requirements within that model. Field-level assignment beats model-level (nearest wins).

### 3.1 The scoping model: local or explicit

**Resolution is local or explicit.** A model body is one flat scope in which a single named sibling provider may bind implicitly. Anything crossing a structural boundary — model nesting, map entries, service contracts — is an explicit assignment. There is no outward walk through enclosing structures: a nested model cannot implicitly capture from its surroundings, because it must declare its requirement (§2.2) and the enclosing usage site must explicitly discharge it. Each array element is its own instance of its element model's scope.

The sibling rule earns its implicitness because the provider is a named field the same author wrote in the same block — visible, anchored to a diagnostic location, and ambiguity-checked. Nothing else qualifies.

### 3.2 Map keys and binders

Map keys frequently carry a qualifier's value, but a map entry is **not** an implicit scope, and a key never binds silently. (An implicit map-entry-scope rule was considered and rejected — §9: it assumes the key semantically *is* the value's qualifier, which is unknowable from the type signature, and it converts qualifier retrofits into silent captures.) Instead, the key is exposed as a named **binder**, and binding is ordinary tier-1 assignment:

```taxi
model CompanyBProduct {
    sku: Sku
    name: Map<Language, ProductName(Language = key)>
    description: Map<Language, ProductDescription(Language = key)>
}
```

Binder rules:

- **Implicit declaration (conditional).** `Map<Language, ProductName>` desugars to `Map<key: Language, ProductName>` — **provided `key` is not already in scope.** The implicit binder is never declared under a name that clashes; where `key` is taken (a sibling field, or an enclosing map's binder), the compiler assigns a fresh generated name instead (`key0`, `key1`, ... — exact scheme is the implementation's choice, but it must be deterministic). There is therefore no shadowing and no suppression: every binder has a unique name, and an in-scope `key` always means whatever it meant before the map existed. Only the binder *declaration* is implicit — the *binding* (`Language = key`) must always be written. A bare `Map<Language, ProductName>` with an undischarged qualifier is a compile error like any other (§3, tier 4). `Map<Language, Sku>` is untouched — no qualified value, nothing to bind, no behaviour change on retrofit.
- **Explicit renaming.** The author may name the binder: `Map<lang: Language, ProductName(Language = lang)>`. This makes `key` pure syntactic sugar over an ordinary declared variable, not a magic token — precedent: Kotlin's `it`, likewise an implicitly-declared, explicitly-renameable parameter. When the implicit name would be generated (`key0`...), explicit naming is the recommended style; relying on generated names in source is brittle:

```taxi
model Foo {
    key: TenantKey
    name: Map<lang: Language, ProductName(Language = lang)>   // explicit binder; sibling `key` untouched
}
```

- **Nesting.** Nested maps cannot both claim `key`: the first (outermost) gets `key`, subsequent ones get generated names — so implicit `key` refers to the *outermost* map, and inner keys should be explicitly named. Multi-dimensional qualification is fully expressible:

```taxi
name: Map<lang: Language, Map<region: Region, ProductName(Language = lang, Region = region)>>
```

- **Judgement call for the implementation agent:** the conditional-desugar + generated-name scheme is specified behaviour, but its compiler complexity (scope-dependent desugaring, deterministic name generation, whether generated names are referenceable at all or exist only for internal bookkeeping) may not pay for itself. An acceptable simplification: on any clash or nesting, introduce *no* implicit binder and emit a diagnostic requiring an explicit name ("`key` is unavailable here; declare a named binder"). This preserves every guarantee above and trades a little ergonomics for a much simpler compiler. The implementation agent should choose based on what the existing scope machinery supports cheaply.
- **Expressions.** The binder is an ordinary identifier in assignment RHS position, so normalization works unchanged: `ProductName(Language = lowerCase(key))`.
- **Unused binders.** A declared-but-unused explicit binder is a warning (symmetric with unused model qualifiers, §2.2).

The binder mechanism generalizes: any future position exposing a structural value to expressions (e.g. array indices) should follow the same pattern — implicitly declared conventional name, explicitly renameable — rather than introducing new reserved identifiers.

**A note on type-based reference.** Idiomatic Taxi resolves by *type*, not name, and a pure type-reference form is technically expressible here: `ProductName(Language = Language)`, where the RHS `Language` resolves (fields first, then types — §4.2) to the in-scope `Language` value, i.e. the key. It works, but it reads poorly and looks like a tautology. The named binder is a deliberate, contained deviation from type-first idiom, justified by readability; the type-reference form remains legal as a consequence of §4.2 rather than a recommended style.

### 3.3 Termination

The obligation may be re-raised through any number of model layers, but must terminate in a binding: at a model usage site, a service operation contract, or query scope. There is no top level where an undischarged qualifier is dropped.

```taxi
operation getProduct(sku: Sku): CompanyAProduct(Language = 'en')
```

Here `CompanyAProduct` declares `qualified by Language` (its payload carries no language information), and the operation contract discharges that obligation by **assertion**: the producer's endpoint vouches that returned data is English. This is deliberately `=`, not `==` — the qualifier is unresolvable from the payload, so there is nothing to select or test against; `==` here would be a compile error per §4.1. (`==` in an operation's return type remains valid as a contract *constraint* where the qualifier is resolvable — e.g. an endpoint promising it only returns English variants of tagged data.)

**Invariant: if a schema compiles, every qualified value has exactly one statically-determined qualifier binding path.** Statically determined means the *path* — which assignment, provider, or declared obligation binds the qualifier — is known at compile time. The bound *value* need not be a compile-time constant: it may come from an expression evaluated per instance (§4.2).

## 4. The `Type( ... )` block

The parenthesized block after a type reference holds, comma-separated:

| Entry kind | Form | Cardinality | Positions |
|---|---|---|---|
| Qualifier assignment | `QualifierType = <expr>` | ≤ 1 per qualifier type | declarations, queries |
| Constraint | boolean `<expr>` | ≤ 1 (compound with `&&`/`\|\|`) | declarations, queries |
| Result-shaping directive | `taxi.limit(...)` etc. | per result-shaping spec | queries only |

### 4.1 `=` vs `==`

Only one of these is new syntax.

`ProductName(Language == 'en')` is the **existing constraint syntax with existing semantics**, unchanged. It states an acceptance criterion: "I will only accept `ProductName`s whose `Language` is `'en'`." How that is satisfied is the query engine's concern, exactly as with any other constraint — this feature introduces no new constraint behaviour. The only extension is vocabulary: constraint expressions may now reference a type's qualifiers by type name (§5.1).

`ProductName(Language = 'en')` is **new**: declarative assignment. "The qualifier's value *is* this." It binds a fact; it does not test one.

```taxi
name: ProductName(Language == 'en')   // constraint: accept only English-tagged values (existing semantics)
name: ProductName(Language = 'en')    // assignment: this untagged source is English (new)
```

Assignment is legal only where the qualifier is not otherwise resolvable (tiers 2–3 empty). Re-assigning an already-resolved qualifier is a compile error — relabeling tagged data is a source-schema fix, not a query-time patch. Conversely, `==` against a qualifier that can never be resolved is a compile error (it would match nothing).

Qualifier assignments form an unordered set: one per qualifier type, no assignment may reference another qualifier bound in the same block. Duplicate assignment to one qualifier type → compile error.

The constraint expression may reference `this` (the scalar value), sibling fields by name, and *resolved* qualifiers by type name. It may **not** reference a qualifier assigned in the same block (vacuously true or contradictory — same error class as `x = 5; assert x == 6`).

```taxi
name: ProductName(Language = lang, Region == 'GB', this.length <= 200)
// legal iff Region resolves from scope and Language does not
```

### 4.2 Assignment expressions

The RHS of a qualifier assignment is a full Taxi expression of the qualifier's type:

```taxi
name: ProductName(Language = lowerCase(trim(langCode)))
```

Evaluation is **forward-only**, per value, at parse/projection time. There is no inversion: when such a model is a projection target, fields populate via normal type-based discovery, then the binding expression evaluates over the populated instance. Lossy expressions normalize on round-trip by design.

**Identifier resolution in RHS position:** binders and sibling fields first (binder names are unique by construction — §3.2 — so no precedence rule is needed among them), then types. A fully-qualified name forces type reference. (How `this` participates must align with Taxi's existing `this` disambiguation semantics — flagged in §10; this spec assumes only that `this` refers to the value being constrained, per §4.1.)

**Null/failure:** a qualifier expression evaluating to null, or throwing, is a **parse failure of the instance** (standard bad-record handling), never an unqualified value. A nullable-typed expression in qualifier position is a compile warning demanding a default (`?:`) or acknowledgment.

Note for docs: expressions evaluate per instance in the hot path; keep them cheap.

## 5. Query semantics

### 5.1 Constraints over qualifiers

Qualifiers are facts attached to values, referenceable by type name in constraint expressions. Resolution against sources is standard constraint behaviour — nothing new beyond the referenceable vocabulary:

```taxi
find { Product[] } as {
    sku: Sku
    name: ProductName(Language == 'en')
    germanName: ProductName(Language == 'de')
}
```

### 5.2 Singular targets vs multi-variant sources

An unconstrained singular qualified target (`name: ProductName`) against a source holding multiple variants is non-deterministic and is rejected:

- **Compile time**, where the projection scope statically contains multiple variant candidates.
- **Runtime**, otherwise: if discovery yields multiple distinct qualifier values for a singular target, the record fails resolution (never silent first-wins). This is the one strictness check that is partially runtime — accepted deliberately, since it depends on source data.

Escape hatches: a constraint, a collection target (`ProductName[]` gathers all variants), or an explicit expression building a keyed structure (§5.3).

### 5.3 Restructuring by qualifier (no implicit grouping)

A `Map<Language, ProductName>` **projection target has no implicit grouping semantics.** The map-key rule (§3.2) applies when *reading* a source; on projection, the engine does not magically invert it. Restructuring variants into a keyed shape requires an explicit expression:

```taxi
find { CompanyDProduct[] } as {
    sku: Sku
    name: Map<Language, ProductName> = ...   // explicit grouping expression
}
```

The exact expression form (a stdlib grouping function, a lambda over discovered variants) is deferred to the expression-language surface — see §10. What this spec fixes is only the principle: multiplicity-restructuring is always written by the author, never inferred from the target type.

### 5.4 Resolved qualifiers are facts in query scope

For expressions like the above to work at all, the query engine must expose each resolved qualifier as a fact in scope during evaluation, attached to the value it qualifies (§6). This is a hard requirement on the engine, and it should be tested against cases like:

```taxi
// Source: CompanyDProduct (sibling-discriminated variants, §8-D)

// 1. Qualifier referenced in a constraint — resolved from the attached fact
find { CompanyDProduct[] } as {
    name: ProductName(Language == 'en')
}

// 2. Qualifier surfaced as data — a Language field populated from the
//    qualifier fact of a value in scope
find { CompanyDProduct[] } as (details: LocalisedDetails) -> {
    name: ProductName
    lang: Language            // resolves from name's qualifier fact
}

// 3. Qualifier used inside a projection expression
find { CompanyDProduct[] } as (details: LocalisedDetails) -> {
    label: String = Language + ': ' + ProductName
}

// 4. Assignment RHS referencing a query-scope fact
given { lang: Language = 'de' }
find { CompanyAProduct[] } as {
    name: ProductName(Language = lang)
}
```

(Case 2 and 3 syntax follows existing projection-scope conventions; the point under test is fact availability, not syntax.) Qualifier assignment RHS may reference variables in query scope (`given { }` facts, projection-scope values) under the same identifier-resolution rules as §4.2.

## 6. Runtime representation

Qualifiers ride on `TypedInstance` as attached facts, alongside lineage/provenance — same machinery. They participate in discovery (a resolved qualifier is a fact in scope for downstream projection).

**Wire representation is out of scope for v1.** Qualifiers do not appear in output JSON unless the target shape reifies them (as a field, map key, or wrapper). 

## 7. Errors and diagnostics

| Condition | Severity |
|---|---|
| Qualified type with no resolvable qualifier (tiers 1–3 empty) | Error |
| Ambiguous providers within a tier | Error |
| Model-level qualifier shadowed by in-scope provider without explicit bindings | Error |
| `qualified by T, T` (same type twice) | Error |
| Duplicate assignment to one qualifier in a block | Error |
| Assignment (`=`) to an already-resolvable qualifier | Error |
| Constraint (`==`) on a never-resolvable qualifier | Error |
| Constraint referencing a qualifier assigned in the same block | Error |
| Singular target, statically multi-variant source, no constraint | Error |
| Singular target, runtime multi-variant discovery | Runtime record failure |
| Null/thrown qualifier expression | Runtime record failure |
| Nullable-typed expression in qualifier position | Warning |
| Declared-but-unused model qualifier | Warning |
| Declared-but-unused explicit map binder | Warning |
| Reference to a generated binder name (`key0`...) in source, if permitted at all | Warning ("prefer an explicit binder") |

Error messages should report at the declaration site of the offending field, and name the missing/ambiguous qualifier type. LSP quick-fixes: "declare `qualified by T` on enclosing model"; "add explicit assignment."

**Breaking-change note:** adding `qualified by` to a published type breaks every existing usage — intentionally. Migration tooling should enumerate affected sites; each fix is mechanical.

## 8. Worked example: five producer variations, one taxonomy

```taxi
type Sku inherits String
type Language inherits String
type ProductName inherits String qualified by Language
type ProductDescription inherits String qualified by Language
```

**A — monolingual, implicit** (qualifier asserted at boundary):

```taxi
model CompanyAProduct qualified by Language {
    sku: Sku
    name: ProductName
    description: ProductDescription
}
operation getProduct(sku: Sku): CompanyAProduct(Language = 'en')
```

**B — map keyed by language** (implicit `key` binder, explicit binding):

```taxi
model CompanyBProduct {
    sku: Sku
    name: Map<Language, ProductName(Language = key)>
    description: Map<Language, ProductDescription(Language = key)>
}
```

**C — field-name convention** (assignment at usage site):

```taxi
model Details qualified by Language {
    name: ProductName
    description: ProductDescription
}
model CompanyCProduct {
    sku: Sku
    englishDetails: Details(Language = 'en')
    germanDetails:  Details(Language = 'de')
}
```

**D — sibling discriminator** (scoping resolves; zero syntax):

```taxi
model LocalisedDetails {
    language: Language
    name: ProductName
    description: ProductDescription
}
model CompanyDProduct {
    sku: Sku
    details: LocalisedDetails[]
}
```

**E — per-attribute localized arrays** (generic container + sibling scoping):

```taxi
model LocalisedValue<T> {
    language: Language
    value: T
}
model CompanyEProduct {
    sku: Sku
    name: LocalisedValue<ProductName>[]
    description: LocalisedValue<ProductDescription>[]
}
```

**Normalizing query** (any source → any shape):

```taxi
find { CompanyDProduct[] } as {
    sku: Sku
    names: ProductName[]                                  // all variants, qualifiers attached
    englishDescription: ProductDescription(Language == 'en')
    name: Map<Language, ProductName> = ...                // keyed shape: explicit expression (§5.3)
}
```

## 9. Explicitly rejected designs

- **Generics with literal/enum arguments** (`ProductName<Language.EN>`): puts the qualifier in type identity, requiring variance rules over the discovery join key; needs values-in-type-position machinery; cannot express runtime qualifiers (sibling fields) anyway.
- **Subtype-per-value explosion** without machine-readable binding: O(types × values), relationship encoded only in naming convention.
- **Qualifier inference on models**: makes the requirement set an invisible contract; errors surface at distant usage sites.
- **Defaults on type declarations** (`qualified by Language = 'en'`): silent semantic defaults propagate mislabeled data; assertions belong at source boundaries.
- **Named qualifier slots**: names add nothing — the semantic type is the name.
- **A `given (...)` provider construct**: superseded by checked assignment in the constraint block.
- **Map-entry-as-implicit-scope** (a map key silently discharging its value's qualifier): assumes the key semantically *is* the qualifier, which the type signature cannot guarantee (e.g. audience-language keys over fixed-language content); silently starts binding when a qualifier is retrofitted onto an existing value type; crosses a structural boundary implicitly, violating §3.1. Replaced by key binders with explicit assignment.
- **`key` as a reserved magic identifier** (non-renameable): clashes with `key` as a common field name, forcing precedence rules and escape hatches; cannot address outer keys in nested maps; invites proliferation of further reserved identifiers. Replaced by the implicitly-declared, explicitly-renameable binder (Kotlin `it` model).
- **Purity restrictions on assignment expressions**: no effect system exists to enforce them.
- **Invertibility tracking**: unnecessary — projection populates fields forward via discovery, then evaluates bindings forward.

## 10. Implementation notes / deferred

- Grammar: qualifier assignment reuses the existing constraint-block position; `=` vs `==` disambiguates entry kind. Expected to fit existing ANTLR grammar with the constraint rule extended.
- Grammar: named binders in type-argument position (`Map<lang: Language, ...>`) are new surface; verify no collision with anonymous-type syntax in type arguments. Implicit-binder desugaring is **conditional on `key` being free in scope**, with fresh deterministic names on clash/nesting (§3.2) — assess the compiler cost, and take the sanctioned simplification (require explicit binders on clash) if the scope-dependent desugar is expensive. Decide whether generated names are referenceable or internal-only.
- Identifier resolution (field vs type vs binder) in assignment RHS: confirm against existing scope machinery; spec order in §4.2 governs.
- **`this` semantics alignment**: §4.1 uses `this` for the scalar value under constraint; this must be reconciled with Taxi's existing `this` disambiguation semantics before implementation. Resolve once, apply consistently.
