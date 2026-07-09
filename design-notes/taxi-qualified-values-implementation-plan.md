# Qualified Values — Implementation Plan

**Companion to:** [taxi-qualified-values.md](./taxi-qualified-values.md)
**Status:** Complete — implemented on branch `qualified-values`. Decision record: [ADR 20260707](../language-design-decisions/20260707-qualified-values-for-context-dependent-scalars.md). User docs: [`/docs/language/qualified-values`](../docs2.0/src/pages/docs/language/qualified-values.mdx).

## Delivery summary

All seven phases landed with tests green (full suite: **1103 tests**).

| Phase | Scope | Commit |
|-------|-------|--------|
| 1 | Grammar + parse tests (all five grammar changes; regressions) | `92f5da19` |
| 2 | core-types + declaration-side compile (`qualified by`, subtype resolution, `QualifierAssignment`) | `997324ae` |
| 3 | Resolution pass + diagnostics (tiers, ambiguity, shadowing, `=`/`==` legality, warnings) | `38680385` |
| 4 | Key names (implicit `key`, explicit naming, nesting, clash diagnostics — D1) | `0aa630a4` |
| 5 | Services + queries (operation-return resolution, given-fact assignments, static multi-variant check) | `65d99576` |
| 6 | SchemaWriter round-trip + §8 five-producer worked-example integration test | `d82e7d69` |
| 7 | Docs (`docs2.0`) + ADR + design-note close-out | *(this change)* |

Deferred to the query engine (separate repo), unchanged from the scope split below: runtime qualifier facts on `TypedInstance` (§6), runtime multi-variant record failure (§5.2), runtime null/thrown qualifier expressions (§4.2), and the grouping-expression stdlib surface (§5.3).

## Scope split

This repo (taxi-lang) owns: grammar, the compiled type/query model (`core-types`),
compile-time resolution and diagnostics, and `SchemaWriter` round-tripping.

Deferred to the query engine (separate repo): runtime representation of qualifiers as
facts on `TypedInstance` (§6), runtime multi-variant record failure (§5.2), runtime
null/thrown qualifier expression handling (§4.2), and the grouping-expression stdlib
surface (§5.3). The compiler's job is to materialize enough binding information in the
AST that the engine can implement those without re-deriving resolution.

## Decisions on points the design delegates

**D1 — Key name scheme (§3.2 judgement call): take the sanctioned simplification.**
The implicit `key` key name is declared only when all of these hold:
- the map's value type has at least one unresolved qualifier (i.e. `Map<Language, Sku>`
  is untouched — retrofit-safe), and
- no sibling field or enclosing key name named `key` is in scope, and
- the map is not nested inside another map that already claimed `key`.

On any clash or nesting there is **no** implicit key name and no generated names
(`key0`…). If the author references `key` where it is unavailable, the diagnostic is:
"`key` is unavailable here; declare a named key name (e.g. `Map<lang: Language, ...>`)".
This preserves every guarantee in §3.2 (no shadowing, no silent capture, `key` always
means what it meant before the map existed) and avoids scope-dependent name generation
entirely.

**D2 — AST home for qualifier assignments: a new `Constraint` subtype.**
`QualifierAssignment(qualifierType: Type, expression: Expression)` in
`lang.taxi.services.operations.constraints`. It rides the existing plumbing
(`Field.constraints`, `TypeExpression.constraints`, operation contracts) and is
distinguishable by class. `asTaxi()` renders `Language = 'en'` so the writer
round-trips it via the existing `constraintString(...)` path.

**D3 — Resolved bindings are materialized on the model.**
A sealed `QualifierBinding` records the statically-determined binding path per
qualifier per qualified leaf:
- `ExplicitAssignment` (tier 1 — field-level or model-level-at-usage-site)
- `SiblingProvider(fieldName)` (tier 2)
- `ModelObligation` (tier 3 — re-raised via the enclosing model's `qualified by`)
- `InheritedResolution` (bound in an `inherits` clause, §2.3)

Stored on `Field` (default empty, so existing equality/round-trip diffing is
unaffected; recompiling written source re-derives identical bindings).

**D4 — `this` semantics (§10): no change.** `this` in constraint blocks keeps the
existing `propertyFieldNameQualifier` behaviour (refers to the value under
constraint). No new `this` machinery in v1.

**D5 — Map key name storage: on `MapType`.**
`MapType` instances are already per-usage (the `source: CompilationUnit` participates
in data-class equality), so adding `keyName: String?` and
`valueConstraints: List<Constraint>` is safe and naturally recursive for nested maps.
Assignability does not rely on `MapType.equals`.

**D6 — `qualified` stays a soft keyword.** Following the repo's documented pattern
(see the `parameterConstraint` comment in Taxi.g4 about `limit`/`orderBy`): `qualified`
is introduced as a literal in the grammar rule, not a reserved `K_` token, so existing
schemas using `qualified` as an identifier keep compiling. `by` is already a literal.

**D7 — Which declarations may be `qualified by`.** Only `type`/`model` declarations
(the shared `typeDeclaration` rule). Enums, type aliases, and annotation types get no
grammar surface for it.

## Grammar changes (Taxi.g4)

1. `typeDeclaration`: optional `('qualified' 'by' listOfQualifiedByTypes)?` clause after
   the `inherits` clause. Comma-separated `typeReference` list.
2. `parameterConstraint`: admit qualifier-assignment entries alongside the existing
   predicate + collection options. New entry `qualifierAssignment: typeReference '=' expressionGroup`,
   any number, comma-separated, mixed with ≤1 predicate `expressionGroup` and the
   collection-option list. Cardinality/ordering rules enforced in the compiler, not the
   grammar (house style).
3. `listOfInheritedTypes` entries: `typeReference parameterConstraint?` so
   `type EnglishProductName inherits ProductName(Language = 'en')` parses. Compiler
   validates that only qualifier assignments appear in that position.
4. `typeArguments`: entries become `typeArgument: (identifier ':')? typeReference parameterConstraint?`
   so `Map<lang: Language, ProductName(Language = lang)>` parses. Compiler validates
   key names/constraints only where meaningful (Map value/key positions; error elsewhere,
   e.g. generic *declaration* parameters `model Foo<T>`).
5. `operationReturnType`: admit qualifier assignments in the return-contract block
   (`operation getProduct(sku: Sku): CompanyAProduct(Language = 'en')`).

Risk watch: ANTLR ambiguity between `typeReference '='` and `expressionGroup` starting
with a qualified name — resolved by alternative ordering + lookahead to `=` (vs `==`
tokenized as `EQ`). Verified against `ConstraintsSpec` regression tests.

## core-types model changes

- `ObjectTypeDefinition.qualifiedBy: List<Type>` (default empty; add to
  `ImmutableEquality` via type names to avoid recursion, mirroring `inheritsFrom`).
- `Type` helpers: `declaredQualifiers`, `inheritedQualifiers`,
  `resolvedQualifiers` (from inherits-clause assignments), and
  `effectiveQualifiers` = declared ∪ inherited − resolved.
- `ObjectTypeDefinition.resolvedQualifiers: List<QualifierAssignment>` for §2.3
  subtype resolution.
- New `QualifierAssignment : Constraint` (D2).
- New sealed `QualifierBinding` + `Field.qualifierBindings` (D3).
- `MapType.keyName` / `MapType.valueConstraints` (D5).

## Compiler changes

- **TokenProcessor.compileType**: parse the `qualified by` clause (mirror
  `parseTypeInheritance`); validations: same-type-twice error (§2.1), qualifier types
  must resolve, subtype add-only.
- **Constraint compilation**: teach `ConstraintBuilder` / the `parameterConstraint`
  path to split entries into predicate / collection options / qualifier assignments;
  compile assignment RHS with `ExpressionCompiler` under the right scopes (key names +
  sibling fields via `FieldCompiler`, then types; query `given` facts via
  `withParameters`). Type-check RHS against the qualifier type.
- **Key name machinery**: when compiling a Map-typed field whose value type is
  qualified, introduce the implicit `key` key name per D1 (an `Argument` in the
  `ExpressionCompiler` scopes), or the explicitly-named key name; diagnostics on clash.
- **Resolution pass (the core of §3)**: at the end of each model body compilation
  (all facts are local by design — §3.1), for each qualified leaf × each effective
  qualifier, run tiers 1→3, producing exactly one `QualifierBinding` or an error:
  - tier-2 ambiguity (two same-typed siblings) → error
  - model-obligation shadowed by in-scope provider without explicit field bindings → error
  - assignment to an already-resolvable qualifier (tiers 2–3 non-empty and unambiguous) → error
  - duplicate assignment in one block → error
  - constraint (`==`) referencing a qualifier assigned in the same block → error
  - `==` on a never-resolvable qualifier → error
  - model-level assignment at usage site (`Details(Language = 'en')`) resolves all
    matching obligations; field-level beats model-level
  - warnings: declared-but-unused model qualifier, unused explicit key name,
    nullable-typed RHS in qualifier position
- **Service compilation**: operation return contracts may resolve (`=`) a returned
  model's obligation; `==` stays a constraint and is only legal where resolvable.
- **Query compilation**: projections reuse the same field-compilation path, so
  assignments/constraints work in anonymous projection bodies; assignment RHS may
  reference `given`-facts and projection scopes; §5.2 static multi-variant check
  (conservative: error only when the source tree statically shows ≥2 distinct
  resolved bindings for the target's qualifier and the singular target is
  unconstrained). No implicit grouping for `Map<Q, V>` targets (§5.3).

## SchemaWriter

Emit `qualified by A, B` on type/model declarations; `QualifierAssignment.asTaxi()`
covers constraint blocks; render Map key names + value constraints from `MapType`.
Round-trip tests via `shouldCompileTheSameAs`.

## Phases (each lands with its tests green)

1. **Grammar + parse tests** — all five grammar changes; `QualifiedValuesGrammarSpec`
   parse-level tests incl. regressions on existing constraint/option syntax.
2. **core-types + declaration-side compile** — `qualified by` on types/models,
   subtype resolution, `QualifierAssignment` compilation in field constraint blocks.
3. **Resolution pass + diagnostics** — tiers, ambiguity, shadowing, `=`/`==`
   legality, warnings. The bulk of edge-case tests (`QualifierResolutionSpec`).
4. **Key names** — implicit `key`, explicit naming, nesting, clash diagnostics
   (`MapKeyNameSpec`).
5. **Services + queries** — operation-return resolution, query assignments with
   given-facts, static multi-variant check (`QualifiedValuesQuerySpec`).
6. **SchemaWriter round-trip** + worked-example integration test (§8's five
   producer variations compile as one document).
7. **Docs + ADR + changelog** — docs2.0 pages, `language-design-decisions` ADR,
   conventional commits throughout.

## Test conventions

Kotest `DescribeSpec`; `"src".compiled()` for success paths, `"src".validated()` +
`shouldContainMessage` / `severity shouldBe Severity.WARNING` for diagnostics;
`compiledWithQuery` for TaxiQL; `shouldCompileTheSameAs` for writer round-trips.

## Known limitations

**Case E (generic containers, design §8-E) is not statically resolvable.**
The design's §8-E producer variation relies on a generic container model:

```taxi
model LocalisedValue<T> {
   language : Language
   value : T
}
model CompanyEProduct {
   name : LocalisedValue<ProductName>[]
}
```

Investigated in Phase 3 (see `QualifierResolutionSpec` › "case E"). Taxi models do
**not** support generic type parameters today — this is a pre-existing limitation
independent of qualified values. `model LocalisedValue<T> { ... value : T }` fails to
compile with `T is not defined` (the type parameter is not resolvable as a field
type), and a parameterized usage `LocalisedValue<ProductName>` fails with
`Type LocalisedValue does not permit type arguments`.

Consequences for qualifier resolution:
- The qualifier pass adds **no** error of its own on the generic declaration (`value`'s
  type `T` is not a qualified value, so there is nothing to resolve), and does not crash
  or loop on the parameterized usage — it simply never sees a concrete `value : ProductName`.
- Because there is no per-instantiation concrete type, there is no point at which the
  `value` leaf's `Language` qualifier could be statically resolved from the `language`
  sibling. **Static resolution through generic instantiation is therefore not achievable**
  until Taxi grows generic-model support. If/when that lands, the resolution pass would
  need to run against the *instantiated* member type (where `value : ProductName`), at
  which point Case E resolves exactly like Case D (sibling discriminator).
