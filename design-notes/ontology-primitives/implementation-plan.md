# Implementation plan: `concept`, `intent`, `relationship`

**Spec:** [spec.md](spec.md) (Draft v0.8)
**Branch:** `feature/ontology-primitives`
**Status:** In progress. Decisions are listed in §5. Tracking: ORB-1245.

Paths are relative to the repo root. `CT` = `core-types/src/main/java/lang/taxi`, `C` = `compiler/src/main/java/lang/taxi`. Line numbers were checked on 2026-09-26 against `develop` @ `fddea5c8` and will drift.

---

## 1. Shape of the work

The spec's suggested cut (§8) holds: everything up to and including query *compilation* lives in this repo and can be tested without Orbital. Query *execution* (planning `find { Concept }`, traversing relationships through the planner, enforcing intent contracts at call time) lives in Orbital (`~/dev/vyne`) and comes last.

| Phase | Scope | Spec | Repo |
|---|---|---|---|
| 0 | Keyword safety check, plus fixing a crash in `call` that already exists | §8 step zero | taxi |
| 1 | Grammar only; parse tests | §4, tests 1–5 | taxi |
| 2 | Compiled model and declaration checks for all three primitives | §1.2–1.3, §2.3, §3.3, §2.7, §3.6 | taxi |
| 3 | Models `satisfies` concepts | §1.4–1.6, tests 6–17 | taxi |
| 4 | Relationship realisation and concept restrictions | §1.8, §3.4, tests 17a–b, 27–32, 33c | taxi |
| 5 | Operations `satisfies` intents, `@UncheckedContract` | §2.4–2.5, tests 18–24 | taxi |
| 6 | Query compilation: `find { Concept }`, `call Intent`, relationship traversal typing | §1.7, §2.6, §3.5, tests 25, 33d–36 | taxi |
| 7 | Tooling: schema writer, language server, editor grammars, codegen guards | — | taxi |
| 8 | Docs | — | taxi (`docs2.0`) |
| 9 | Execution in Orbital | §1.7, §2.6, §3.5 step 3, D7 | vyne |

Phases 3, 4 and 5 are independent of each other once phase 2 lands. Phase 4 depends on the field-path walker from phase 3.

---

## 2. Cross-cutting decisions

### 2.1 Concepts and satisfaction

**Principle:** satisfaction and inheritance are different relations and never mix. `A.satisfies(B) && !A.inheritsFrom(B)` is the normal case for a model `A` and a concept `B`. Nothing type-level (assignability, `closestCommonType`, inheritance walks, annotation inheritance, codegen) ever treats a concept as a supertype of a model.

#### 2.1.1 `Concept` is a subtype of `Type` — a spike (decision D-A)

> **Recorded uncertainty.** Instinctively, concepts are a separate kind of element from types. But making `Concept` a `Type` means the places that already carry a `Type` can carry a concept without parallel variants: `Parameter` (intent inputs), `find` targets (`DiscoveryType` → `TypeExpression`), query return types, intent returns, relationship ends and `Concept::Member` references. Most of the `Type` interface applies to a concept: name, docs, annotations, `inheritsFrom`, `typeKind`, `compilationUnits`. The main exception is `basePrimitive`, which is nullable anyway. We were on the fence, so we are **trying `Concept` as a `Type` subclass** and will revisit it if the walls in this section leak. If it's reversed, `Concept` becomes a top-level element like `Relationship`, and the sites above need a concept-aware variant.

The class is `Concept`, not `ConceptType`. It implements `UserType<ConceptDefinition, Nothing>`, so `SymbolKind.matches` (`TokenProcessor.kt:3224`) resolves it by name. The definition holds its members and restrictions.

The separation from models falls out of existing machinery, with no special cases:
- **Concept → concept inheritance reuses `inheritsFrom`.** `concept Employee inherits Person` *is* inheritance, so `Concept.inheritsFrom` holds parent concepts and `isSubConceptOf` is just `inheritsFrom(other)`. There is no separate `superConcepts` list.
- **Models never inherit from concepts.** C9 forbids a concept as a `model`/`type` `inherits` target, and C4 forbids a concept inheriting a non-concept. So a concept can never enter a model's inheritance graph. As a result, `Model.isAssignableTo(Concept)` is false and `closestCommonType` over models never returns a concept, without any `TypeChecker` change. `StructuralTypeChecker` already requires both sides to be `ObjectType`. Tests assert all of this, so a regression is caught.
- **C9 is one helper.** A single `requireNotConcept(type, ctx)` check is called at each prohibited site: model field type, operation/query/function parameter and return, `given` fact, `typeArguments`, and `model`/`type` `inherits`. There's no resolution flag threaded through `typeOrError`.

#### 2.1.2 Satisfaction is late-bound and cached per schema — decide, then test (decision D-B)

> **Recorded uncertainty.** We believe satisfaction is a late-bound, structural (duck-typed) relation that can be cached per schema. It is not a property baked into a type's definition. We are not certain. This is decide-then-test: build it this way, and see whether it holds up in Orbital and the language server.

- **One resolver.** A single `Satisfaction` resolver in `core-types` answers `satisfies(type, concept)`, `satisfactionOf(type, concept) → ConceptSatisfaction` (the bindings), `satisfiers(concept)`, `realisers(relationship)` and `realisationOf(type, relationship)`. It is pure over a schema and memoised, and it is held on `TaxiDocument`.
- **The compiler uses the same resolver.** It calls it for every *declared* `satisfies` to produce diagnostics (2.4), and Orbital calls the same code. There's no second implementation and no bindings copied onto `ObjectType`.
- **Declared vs inferred.** In v1 the resolver only answers "yes" for declared `satisfies`, as the spec requires. The structural check itself doesn't depend on the declaration, so phase 2 inference is a policy change in one place.
- **Definitions keep only what was declared.** `ObjectTypeDefinition` keeps the declared `satisfies` list (for the schema writer and the v1 policy), and `Field` keeps its declared member bindings. The spec's `ObjectType.satisfiedConcepts` is dropped, in line with v0.7 dropping `realisedRelationships`.

#### 2.1.3 A concept-level common type (not in v1)

If "what do these share?" is ever needed at concept level, it should be a separate function, `closestCommonConcept`. `closestCommonType` stays type-only. Nothing in v1 needs this, so it is listed in the spec's deferred items.

### 2.2 `Relationship` is its own schema element

This is as spec v0.7 §3.6 describes: not a `Type`, not a `Function`.

- It is a top-level `ImportableToken` / `DefinableToken` / `Documented` / `Annotatable`, held in `TaxiDocument.relationships`.
- In the expression compiler, a relationship name on the left of `::` compiles to a new `RelationshipTraversal` expression node. The node carries the relationship, the effective signature for the declared scope type, and the member-reference chain.
- Any call form (`worksFor(...)`) gives `RELATIONSHIP_NOT_CALLABLE`.

### 2.3 Diagnostics codes (agreed)

- Add every spec code to `ErrorCodes` (`C/ErrorMessages.kt:14`), using `UPPER_SNAKE` for both the enum name and the string.
- Add `Errors.*` factory functions per family, and set `CompilationError.errorCode` on each.
- Tests assert on `errorCode`, not on message text.
- Messages follow §5.

### 2.4 Satisfaction checks run as a late-binding post-pass (agreed)

Add an `OntologyValidator` under `C/compiler/ontology/`. It runs in `TokenProcessor.compile()` after `compileServices`, once every type, concept, relationship, intent and operation has been compiled:

1. Resolve concept effective member sets (C4–C7) and restrictions (§1.8).
2. Check model→concept satisfaction.
3. Check model→relationship realisation.
4. Check operation→intent satisfaction.
All of these go through the single `Satisfaction` resolver (2.1.2); the validator only turns its answers into diagnostics.

Types are compiled with `satisfies` resolved to references only. Nothing about satisfaction is decided while a single type is being compiled. That is also the hook for duck typing later.

### 2.5 Field-path walker (agreed)

Add a `FieldPath` value type (a list of `Field`, plus `crossesCollection` and `terminalOptional`) and a walker over `allFields`. The walker recurses into nested and anonymous object types, is cycle-safe, and includes inherited fields. It goes in `core-types`, so Orbital can consume the resolved bindings.

The existing helpers don't fit:
- `fieldReferencesAssignableTo` (`CT/types/ObjectTypes.kt:378`) skips inherited fields and arrays.
- `getDescendantPathsOfType` (:449) returns strings.

### 2.6 D8 (agreed)

This was confirmed against `~/dev/vyne`. Top-level operation parameters: only scalars and `parameter` models are constructed (`ParameterFactory.canConstructType`). Nested fields inside a parameter model are constructed unless `closed` (`TypedObjectFactory.kt:518`).

**Rule for §2.4:** when recursing into a `parameter` model's required fields, recurse into nested non-`closed` models. A nested `closed` non-`parameter` model is not satisfiable, the same as a top-level non-`parameter` model. **The spec's §2.4 and D8 text needs this added.**

---

## 3. Phases

Each phase ends with `./mvnw test -pl compiler` green (plus the other modules it touches), and one or more conventional commits (`feat(compiler): …`).

### Phase 0 — Safety net

1. **Keywords.** Add `K_Concept`, `K_Intent`, `K_Relationship` and `K_Satisfies` to the lexer (`compiler/src/main/antlr4/lang/taxi/Taxi.g4`, before `IdentifierToken` at about line 914) and to the `identifier` alternatives (:835). Don't use them in any rule yet.
2. Run the full compiler test suite, including `FpmlSpecTest` and the fpml corpus. Add cases to `ReservedWordsSpec.kt` for `concept`, `intent`, `relationship` and `satisfies` as field names and as `::` member-reference targets.
3. If any keyword can't live in `identifier` (as happened with `K_Extension`, see the comment at `Taxi.g4:833`), record it in `ReservedWords.kt` (`CT/ReservedWords.kt` and `C/generators/ReservedWords.kt`) and escalate it; see §4.
4. **Fix an existing crash.** `QueryCompiler.parseMutation` (`C/compiler/QueryCompiler.kt:106-113`) assumes the `typeReference memberReference` alternative. So `call Svc::op(args)` (the `operationInvocation` alternative) hits a null pointer. Handle it or reject it with a clear error, and add a test. This is a separate `fix(compiler)` commit.

**Known parse risks to test here:**
- The grammar allows a bare top-level `expressionGroup` (`Taxi.g4:50`). So `model Human satisfies Person { … }` and `write intent Foo(…)` could be mis-parsed as a declaration followed by an expression once the keywords are identifiers.
- Field-level `x: T satisfies A::B` competes with the `expressionGroup` alternative in `fieldDeclaration` (:250).

### Phase 1 — Grammar

Apply the grammar changes in spec §4:
- `conceptDeclaration`, `conceptBody`, and `conceptMember` (including restrictions)
- `intentDeclaration`
- `relationshipDeclaration` and `relationshipBody`
- `satisfies` on `typeDeclaration`
- `memberBinding` on `fieldTypeDeclaration`
- `satisfiesClause` on `serviceOperationDeclaration`
- `mutation` with `memberReference?`

Notes:
- `->` is an implicit literal token. Reuse it. `Taxi.g4:797` records an earlier ambiguity with `->`, so test `conceptMember` restrictions next to lambdas.
- `typeReference` allows `arrayMarker`, so `relationship r: Person[] -> X` parses. R1 rejects it in phase 2.
- Update the `monarch-def.js` keywords now. Other editor grammars wait for phase 7.

**Tests:** spec matrix 1–5. Every existing test must pass unchanged.

### Phase 2 — Compiled model and declaration checks

**Model (`core-types`):**
- `Concept` implements `UserType<ConceptDefinition, Nothing>` (2.1.1).
  - The definition holds `members: List<ConceptMember(type, cardinality, typeDoc, annotations)>`, `restrictions` and `inheritsFrom` (parent concepts).
  - Cardinality reuses whatever `Field`/`Parameter` already use for `?` and `[]` (nullable flag plus `ArrayType`). There is no new cardinality enum unless nothing existing fits.
  - `inheritsFrom` holds only parent concepts, never models. A concept with no parents has an empty list, not `Any`.
  - `isScalar = false`, and it gets a new `TypeKind.Concept`.
  - The `requireNotConcept` helper (2.1.1) goes in now.
- `Intent`: top-level. It holds `scope: OperationScope?`, `parameters: List<Parameter>`, `returnType: Type?`, `contract: OperationContract?`, docs and annotations.
- `Relationship` (2.2): `source: Concept`, `target: Type`, `targetCardinality`, docs, annotations.
- The `Satisfaction` resolver skeleton on `TaxiDocument` (2.1.2). It is filled in by phases 3–5.
- Declared-only fields:
  - `ObjectTypeDefinition.satisfies`
  - `Field.memberBindings`
  - `Operation.satisfiedIntents` and `Operation.uncheckedContract`
  - Add these to the `ImmutableEquality` lists (`ObjectTypes.kt:60`, `Operation.kt:23`).
- `TaxiDocument` (`C/TaxiDocument.kt:49`) gains `intents`, `relationships` and `satisfactions`. Add them to:
  - the lookups
  - `importedSymbols` (:75)
  - `merge` (:315), with conflict detection
  - `toNamespacedDocs` / `NamespacedTaxiDocument`

  New constructor parameters are added last, with defaults (see §4).

**Compiler:**
- **Collect.** `TokenCollator` gets handlers:
  - concepts go into `unparsedTypes`, so name collisions and imports come for free
  - intents and relationships get their own lists
  - `TokenStore.appendNamedSymbolReference` (`TokenStore.kt:131`) needs the new contexts for duplicate detection
- **Register placeholders** in `createEmptyTypes` (`TokenProcessor.kt:545`, whose `when` has no `else`).
- **Compile.** Add branches in `compileToken` (:597, `else -> TODO`). Also fix:
  - `compile(named)` (:280, an unsafe cast)
  - the extensions path (:687, C10)
  - `SymbolKind` (:3181), which needs `INTENT` and `RELATIONSHIP` kinds
- **Order:** concepts compile with types, relationships after types, and intents before services.
- **Intents** reuse `parseParameter` (:2932). Refactor `parseOperationContract` (:3018) to take the `OperationSignatureContext`.
- **Declaration checks:**
  - C1, C2, C4, C8 (a concept-hierarchy cycle check), C9 (via `requireNotConcept`), C10, C11, C12, C16
  - I1–I5, I8
  - R1–R3, `RELATIONSHIP_BODY_UNSUPPORTED`
- **Linter:** make sure `Linter.kt:28` doesn't send `Concept` through type rules.

**Tests:** matrix 12, 14 (except `given`), 23 (duplicate inputs), 27. Also isolation tests: `isAssignableTo` in both directions, and `closestCommonType`.

### Phase 3 — Models satisfy concepts

- Resolve `satisfies` entries (S2, S12) and field `memberBinding`s (S4, S5, S6, S10, S11, S13).
- In `OntologyValidator`:
  1. Compute effective member sets (C4–C7).
  2. Apply the §1.4 rules over `FieldPath`s. Concept-typed members use `satisfies`, not assignability (D2).
  3. Apply bindings (S3).
  4. All of this lives in the `Satisfaction` resolver; the validator only reports on it.
- Error messages include every candidate path and the hint text from §5.

**Tests:** matrix 6–13, 15 (reworded in spec v0.8), 17.

### Phase 4 — Relationships: realisation and restrictions

- **Restrictions (§1.8):**
  - C12–C15. C13 is checked through `isSubConceptOf`.
  - Compute the effective signature (a helper used here and in phase 6).
  - C17: restrictions play no part in concept satisfaction.
- **Realisation (§3.4):**
  - R4–R14.
  - Flat and nested checks through the walker and `satisfies`.
  - R6 names the concept whose restriction applied.
  - Record `RelationshipRealisation(model, targetPath?)` in the index.

**Tests:** matrix 17a, 17b, 28–32, 33c, plus example C as an end-to-end compile test.

### Phase 5 — Operations satisfy intents

- Resolve `satisfiesClause` (`SATISFIES_NON_INTENT`), on `serviceOperationDeclaration` only.
- Add `UncheckedContract` as a built-in annotation. Copy `FormatAnnotation` in `CT/types/BuiltInTypes.kt:37` into `taxi.stdlib`.
- In `OntologyValidator`:
  - Build the input set.
  - Check parameters, using the 2.6 rule for `parameter` models.
  - Check the output. Concept outputs use `satisfies`.
  - Check scope (I7).
  - Handle `@UncheckedContract` (U1–U4).

**Tests:** matrix 18–24.

### Phase 6 — Query compilation (taxi side)

- **`find { Concept }`:**
  - `TaxiQlQuery.projectedObjectType` (`CT/query/TaxiQlQuery.kt:86`) errors for anything that isn't an `ObjectType`. Handle `Concept`.
  - Criteria: `find { Person(FirstName == 'Jane') }` goes through `parseFunctionExpressionOrTypeExpression` (`ExpressionCompiler.kt:739`) and `ConstraintBuilder`. These look for the constrained type on the target, so they need a concept branch that checks the concept's effective member set.
  - `given { Concept = … }` gives `CONCEPT_NOT_CONSTRUCTIBLE`. This is a `requireNotConcept` call at `QueryCompiler.parseFactValueDeclaration` (:340).
- **`call Intent` (§2.6).** In `parseMutation`, when `memberReference` is missing:
  1. Resolve the name as an intent.
  2. Collect its providers (`QUERY_CALL_TARGET_NOT_INTENT` / `_NO_PROVIDER` / `_AMBIGUOUS`).
  3. Build an ordinary `Mutation`, with a new nullable `intent` field so Orbital can apply the contract (D3).

  The existing `MUTATION` scope check (:122) still applies to the operation that's chosen.
- **Relationship traversal (§3.5):**
  - Add a relationship branch in `ExpressionCompiler.parseTypeMemberReference` (:1321) and `parseTypeExpression` (:1080). The relationship is in scope only if the scope type satisfies, or is, the source (test 36).
  - The static type comes from the effective signature for the *declared* scope type (33d).
  - Checks: `TRAVERSAL_SCALAR_AFTER_COLLECTION`, `TRAVERSAL_CARDINALITY_MISMATCH`.
  - Emit a `RelationshipTraversal` node. When the scope model realises the relationship, record the in-place target path on the node.
  - `parseFunctionExpressionOrTypeExpression` (:754) gives `RELATIONSHIP_NOT_CALLABLE` for a relationship name (test 35).
- **D4:** a compile error for `::` ambiguity against a known model. This goes behind a severity option (like `CompilerOptions.duplicateDefinitionSeverity`, `Compiler.kt:765`), defaulting to WARNING (§5, D4).

**Tests:** matrix 14 (`given`), 25, 33 (the compile-time half), 33d, 34–36, and 26.

### Phase 7 — Tooling and consumers

- **Would crash, must fix:**
  - `SchemaWriter.generateTypeDeclaration` (`C/generators/SchemaWriter.kt:289`, `else -> TODO`). Also write intents, relationships and all `satisfies` sites, with round-trip tests (`shouldCompileTheSameAs`).
  - `KotlinGenerator.kt:84`, `OpenApiGenerator.kt:252`, `TypescriptModelGenerator.kt:64` and `CT/utils/TypeUtils.kt:14`: skip concepts.
  - `taxiql-maven-plugin/TaxiQueryCodeGenerator.kt:256-302`: handle a `Concept` query return type.
- **Language server:**
  - `SemanticTokenService` keywords (:37) and identifier kinds (:175)
  - `TopLevelCompletions` snippets
  - `TypeCompletionBuilder`
  - `HoverService` for intents and relationships
  - goto-definition for `satisfies` targets and bindings
  - `SignatureHelpService` for intents
- **Editor grammars:** `taxi.tmLanguage.json` (the vscode extension and the tmgrammar playground) and the IntelliJ plugin's `TaxiTokenTypes.kt`.
- **Importers** that emit Taxi (`swagger2taxi`, `jsonSchema-to-taxi`, `protobuf-to-taxi`, `avro-to-taxi`, `xsd2taxi`, `soap-to-taxi`): make sure the new keywords are escaped when used as generated names (see §4).

### Phase 8 — Docs

New pages under `docs2.0/src/pages/docs/` for concepts, intents and relationships. Add a changelog entry through commit bodies. Check examples with the playground snippet validation harness.

### Phase 9 — Orbital (`~/dev/vyne`)

This is a separate branch in that repo, after phases 2–6 are published as a taxi snapshot.

- **`find { Concept }`:**
  - Concepts aren't in the inheritance graph, so this doesn't use supertype discovery.
  - Expand the target to `satisfiers(concept)`, plan each as an ordinary type target, and apply D7 over the ones that succeed (`QUERY_CONCEPT_AMBIGUOUS` / `_NO_SATISFIER`). This is the same naive strategy §8 prescribes for relationships.
  - Read each instance's actual type wherever a result type is assumed to be an `ObjectType`.
- **`call Intent`:** no dispatch change is needed. Apply the intent's contract to the response (D3).
- **Relationship traversal:**
  - Evaluate `RelationshipTraversal` in `AccessorReader` (`vyne-core-types/.../models/AccessorReader.kt:580`), using the in-place path when it's recorded.
  - Otherwise filter the realisers by the effective target and try each (§8).
  - Read operations only (33b).
- **Tests:** matrix 16, 25, 33, 33a, 33b, and the example A queries.

A separate point, not required by this work: `VyneGraphBuilder` links an operation's result only to its concrete type (`IS_INSTANCE_OF`, around lines 607 and 757). So `find { SuperType }` over plain model inheritance may not plan today. With concepts kept out of inheritance, this feature no longer depends on that. If it is fixed, it should be a separate change, because it alters planning for existing schemas.

---

## 4. Risk of breaking existing behaviour

Ordered from most to least likely to affect existing users.

| # | Change | What could break | Mitigation |
|---|---|---|---|
| B1 | **New keywords** `concept`, `intent`, `relationship`, `satisfies` | Existing schemas that use them as type names, field names or namespace segments stop compiling if a keyword can't go in `identifier` (as happened with `extension`). `intent` and `relationship` are plausible field names, especially in imported schemas. | Phase 0 runs before anything else and stops if it isn't green. Test them as field names, type names and `::` targets. If any has to be reserved, list it in the release notes and make sure `ReservedWords` backtick-escapes it in the schema writer and importers. |
| B2 | **Grammar ambiguity** with the top-level `expressionGroup` | Once the keywords are identifiers, existing top-level expressions that use those words could re-parse differently. | Covered by the phase 0 and phase 1 corpus runs. |
| B3 | **D4**: `::` ambiguity against a known model becomes a compile error | Existing queries that compile today, and return null at runtime on ambiguity, would stop compiling. **This is the one deliberate behaviour change.** | Put it behind a severity option defaulting to WARNING (§5, D4). |
| B4 | **Public API shape** of `TaxiDocument`, `Operation`, `ObjectTypeDefinition`, `Field`, `Mutation` | These are `data class`es or have public constructors. New parameters (even with defaults) change constructor signatures and `componentN`/`copy`, so Orbital and other JVM consumers must be recompiled against the new taxi version. That is a binary break, not a source break. `TaxiDocument` equality and `merge` also gain new collections. | Add parameters last, with defaults. Build Orbital against the snapshot before release. |
| B5 | **Fixing `call Svc::op(args)`** | Today it crashes. After the fix it either works or gives a clear error. Nobody can rely on the current behaviour. | None needed. |
| B6 | **`mutation` relaxation** | `call Foo` (no `::op`) is a parse error today, and after the change it is a semantic error. Only the error text changes. | None needed. |
| B7 | **New stdlib annotation** `taxi.stdlib.UncheckedContract` | This clashes only with a user type of exactly that name. The stdlib source changes, but hashes are per type, so existing types keep theirs. | None needed. |
| B8 | **Editor highlighting** | The four words are highlighted as keywords even where they are used as identifiers in existing files. This is cosmetic. | None needed. |

**No longer a risk**, because concepts are kept apart from types (2.1): `isAssignableTo`, `closestCommonType`, inheritance walks, annotation inheritance, `inherits` output from the schema writer, and Kotlin and Java codegen are unchanged for existing schemas. The earlier supertype-edge design would have affected all of them. Likewise, not changing `VyneGraphBuilder` (phase 9) keeps existing supertype planning unchanged.

---

## 5. Decisions

| # | Decision | Status |
|---|---|---|
| D-A | `Concept` is a subtype of `Type` (2.1.1) | **Spike.** We were on the fence; revisit if the separation from models leaks. |
| D-B | Satisfaction is a late-bound, schema-cached resolver, not stored on `ObjectType` (2.1.2) | **Decide, then test.** |
| D-C | `closestCommonConcept` (2.1.3) | Not in v1 |
| D-D | Spec v0.8 updates (concepts are not supertypes, D8 refinement) | Done: `spec.md` v0.8 |
| D4 | `::` ambiguity on a known model: severity (B3) | WARNING now, ERROR in a later release |
| P6 | Keywords that can't go in `identifier` (B1) | Decide once phase 0 has run |

Tracking: **ORB-1245**.

## 6. Execution notes

- Each phase is sized to be one delegated implementation task, reviewed before the next starts. Phases 3, 4 and 5 can run in parallel worktrees once phase 2 is on the branch.
- Keep new logic out of `TokenProcessor.kt` (3278 lines). Put it in `C/compiler/ontology/` (`ConceptCompiler`, `IntentCompiler`, `RelationshipCompiler`, `OntologyValidator`), in the style of `FunctionCompiler`.
- Tests are Kotest `DescribeSpec` in `compiler/src/test/java/lang/taxi/`: `ConceptSpec`, `ConceptSatisfactionSpec`, `IntentSpec`, `RelationshipSpec`, `OntologyQuerySpec`. They use the `validated()` / `compiled()` helpers (`OperationContextSpec.kt:193`). Name each test after its spec matrix number, so coverage against §9 can be checked with grep.
