# Language Server: Review and Target Architecture

Status: IN PROGRESS — implemented on this branch: Phase 1 (compiler:
`partialCompilationEnabled` flag, per-declaration guards, token-cache invalidation fix,
collection-options vocabulary API), Phase 0 (golden-file completion corpus + grammar
tripwire), Phase 2 core (provider-registry engine, legacy dispatchers ported), the
collection-options proving case with partial compilation enabled in the LSP, and **§5.2
query-completion consolidation**: Orbital's `QueryCodeCompletionProvider` structure now
lives OSS-side as per-context providers (annotation-name, `call` service/member targets,
`using`/`excluding` service restrictions, post-query-body and query-directive keywords),
backed by a pluggable `QueryCompletionDataSource` seam. OSS ships a
`CompilationResult`/`TaxiDocument`-backed default (with last-successful fallback); Orbital's
integration point is to implement that interface over its federated `Schema` + query-engine
graph search (the one OSS-empty capability, `discoverableModelsGivenFacts`) and delete its
~600-line provider. The seam is injected via `ProviderRegistryCompletionService.withDefaults`
/ `LspServicesConfig`. Signature help now resolves method-style extension calls
(`numbers.max(<caret>)`), and the golden corpus covers signature help as well as
completion (`src/test/resources/signature-help-cases`, shared YAML/caret machinery in
`lang.taxi.lsp.golden`). Remaining: §5.3 state model, §6 feature migrations, and the
function-argument-type-aware completion stretch (deliberately deferred).
Branch: `language-server-revisit`

## 1. Problem statement

The Taxi language server is hard to maintain and chronically behind the language:

- Since 2023 there have been **65 commits touching the ANTLR grammar; only 5 also touched
  `language-server/`**, and those five were incidental (merges, semantic highlighting).
  Grammar and LSP evolve on separate tracks with no forcing function connecting them.
- Completion is driven by hand-written `when` blocks over generated `TaxiParser.*Context`
  types, duplicated across two OSS dispatchers (`EditorCompletionService`,
  `DefaultCompletionProvider`) and a third, larger one in Orbital
  (`QueryCodeCompletionProvider`, ~600 lines).
- Behaviour degrades badly while the user is mid-keystroke, i.e. exactly when completion
  matters most.
- The recently-shipped collection-options feature (ORB-1176) is the canonical example:
  full grammar + compiler + validation + docs support, **zero LSP awareness**, and nothing
  in the process even flagged the gap.

This note reviews the current implementation, extracts lessons from two reference
architectures (Ballerina's language server and JetBrains' Kotlin LSP), and proposes a
target state plus a phased migration.

## 2. Diagnosis: five root causes

### 2.1 The compiler yields no semantic model when syntax errors exist

`Compiler.compileWithMessages()` (compiler `Compiler.kt:581-594`) short-circuits to
`TaxiDocument.empty()` if there is *any* syntax error, anywhere. While a user is typing,
that is the common case — so the LSP almost never has semantics for the document being
edited.

Everything painful downstream is compensation for this one decision:

- The dual `lastCompilationResult` / `lastSuccessfulCompilationResult` state threaded
  through every feature (`TaxiCompilerService.kt:47-48`).
- String-matching raw ANTLR error nodes to guess intent
  (`PartialSyntaxCompletions.kt:7`: `tree is ErrorNode && tree.text == ":"`).
- `TokenInjectingErrorStrategy`, which injects a hardcoded `CommonToken(74, "FAKE")`
  (`// TODO: Get the correct type`) and re-parses — currently **disabled** in
  `TaxiCompilerService.kt:50-61` because it corrupted error URIs. Our headline
  error-recovery mechanism ships as dead code.

Notably, the *token* layer already degrades gracefully: `collectTokens` parses each file
independently precisely "to allow tooling to get as much token/type data as possible".
Only the semantic phase is all-or-nothing.

### 2.2 Completion logic dispatches on syntax, by hand, in three places

- `EditorCompletionService.kt:74-101`: `when` over ~8 context types; query positions
  (`TypeExpressionContext`, `ArrayMarkerContext`, `ParameterConstraintContext`) all dump
  the flat list of every type; `else -> emptyList()`.
- `DefaultCompletionProvider.kt:38-81`: a second `when` over ~10 types, disambiguating
  annotation-vs-import via repeated `searchUpForRule` walks and
  `isBetween(LPAREN, RPAREN)` position arithmetic.
- Orbital's `QueryCodeCompletionProvider`: the only real TaxiQL completion logic, deeply
  coupled to `TaxiParser.*` internals, living in a different repo, with the OSS
  `EditorCompletionService` deliberately disabled in Orbital's wiring.

Expression completion is `return emptyList()` with a comment explaining that once the
expression grammar moved to general-purpose atoms, "we don't get a specific AST until the
block is complete" (`EditorCompletionService.kt:198-232`).

Across the LSP, **~30 distinct `TaxiParser.*Context` types are referenced in 11 files**,
including deep navigation chains like
`typeExpression().nullableTypeReference().typeReference()` (`GotoDefinition.kt:27`) that
break silently when the grammar's nesting changes.

### 2.3 No regression net, no forcing function

- The completion test suite is wrapped in `xdescribe` — every completion test is disabled
  (`CompletionTest.kt:17`, "Sorry future me, but gots to get this shipped").
- There are no TaxiQL query-completion tests at all.
- Nothing detects "grammar gained a rule the LSP has never heard of".

### 2.4 Language knowledge is duplicated instead of exposed

The compiler knows things the LSP re-hardcodes or simply lacks:

- `CollectionOptionsCompiler.validOptionNames` is the single source of truth for legal
  collection options — unreachable from completion.
- Option names and `asc`/`desc` are deliberately *soft identifiers*, not tokens (a good
  language decision), which means token-type-driven tooling (semantic highlighting,
  keyword completion) cannot see them. The compiler resolves their role during
  compilation but throws that knowledge away rather than stamping it back onto tokens.
- `SemanticTokenService` keeps its own hardcoded keyword list; `TopLevelCompletions`
  keeps hardcoded snippets.

### 2.5 Push-based, whole-workspace compilation

Every edit burst rebuilds a fresh `Compiler` over the entire workspace
(`TaxiCompilerService.kt:298`), self-documented as "a very non-performant first pass"
(`TaxiTextDocumentService.kt:422`). `sources`/`charStreams` are unsynchronized mutable
maps shared across lsp4j threads; a synchronous compile path races the async pipeline.
There is no request cancellation.

## 3. Lessons from the reference architectures

### 3.1 Kotlin LSP (JetBrains): the LSP layer should own nothing

The Kotlin LSP contains **no completion logic**. It is a stateless protocol adapter: every
feature is ~dozens of lines mapping an existing IntelliJ/Analysis-API service's output to
LSP structs. The only `when` blocks that survive switch over **resolved semantic symbols**
to select a display enum (`CompletionItemKind`, `SemanticTokenType`) — never over syntax
nodes. That is stable because the semantic symbol model is small and changes rarely,
while the syntax-node set is large and churns.

Their error-tolerance model: the parser always yields a complete tree with explicit,
*localized* error nodes; semantic queries resolve on demand per-element and return `null`
on failure instead of throwing. Broken code yields *fewer* results, never *no* results.

We cannot adopt IntelliJ, but the transferable contract for a "tooling-grade frontend" is
small:

1. Error-recovering parse that always returns a full tree with explicit error nodes.
2. Partial, per-element resolve: `resolve(node) -> symbol?` that never throws.
3. One `targetsAt(file, offset)` primitive shared by hover / definition / references.
4. Completion candidates produced by registered contributors, not a central switch.
5. Diagnostics (with attached fixes) as a first-class query.
6. Snapshot-consistent state and cancellable requests.

### 3.2 Ballerina: the blueprint for a custom language without an IDE platform

Ballerina had exactly our problem shape and solved it without an IntelliJ behind it:

- **One provider class per syntax-node type** (~124 of them), each declaring its
  `attachmentPoints` (node classes it handles). Registration via ServiceLoader; there is
  no central switch to edit. Adding grammar = adding one class.
- **Routing = innermost-node-at-cursor, then walk `parent()` until a provider accepts.**
  A provider can decline via `onPreValidation(ctx, node)` — overridden in 57 of 124
  providers, typically to check cursor offset against child-token ranges, treating a
  *missing* delimiter as "the cursor is still inside my region". Graceful degradation:
  an unhandled new node type falls through to the nearest handled ancestor instead of
  producing nothing.
- **Semantics are `Optional` everywhere.** Providers always return keyword/snippet/
  structural completions; type-aware enrichment and type-assignability sorting only apply
  when the semantic model exists.
- **State: eagerly re-parse the edited document per keystroke (cheap, incremental), but
  type-check lazily on demand**, memoized on an immutable project snapshot, guarded by a
  per-project lock. Diagnostics publishing is trailing-edge debounced; completions rely
  on request cancellation instead.
- **~1,471 golden-file completion tests** (source + cursor position + expected items as
  JSON), with a commented-out regenerator to mass-refresh expectations after intentional
  changes. This corpus is their de-facto grammar-evolution safety net.
- Every operation runs inside a broad catch-and-log: one buggy provider can never take
  down the server.

Ballerina has **no compile-time exhaustiveness check** tying grammar to providers — they
rely on snapshot volume. We can do better (see §5.4) because ANTLR generates the complete
list of rule-context classes for us to reflect over.

## 4. On grammar-driven ("dynamic") completion — why past spikes failed, and what remains

Previous experiments with ATN/token-prediction approaches (the tomassetti-style
"compute the set of tokens that can follow the caret") failed, and the failure is
structural, not an implementation accident:

1. **Soft keywords.** `limit`, `orderBy`, `asc`, `desc` are `identifier` in the grammar.
   Token prediction answers "an identifier can appear here" — true and useless.
2. **Semantic candidates dominate.** The valuable completions (types, fields,
   discoverable models, option names) are semantic lookups; the grammar cannot name them.
3. **General-purpose expression atoms.** The expression grammar admits almost anything
   almost anywhere, so the predicted-token set approaches "everything".

Conclusion: grammar-driven candidate generation is **not** the engine. At most, an
ATN-based library (e.g. the antlr4-c3 Java port) could later serve one narrow role:
suggesting candidate *rules* reachable at the caret to seed the router when the tree is
too broken to give a useful innermost context. That is an optional experiment, explicitly
off the critical path. The Ballerina pattern (guards + parent-walk + error-node signals)
does not need it.

Answering the broader question — "is this just how LSPs are?": no. LSPs that
*reimplement* language intelligence in the protocol layer are always behind and always
buggy. LSPs that are thin views over a tooling-grade compiler frontend track the language
mostly for free. Ours is currently the former; both references are the latter.

## 5. Target architecture

Four pillars, in dependency order.

### 5.1 Pillar 1 — a tooling-grade compiler frontend (work lands in `compiler`, not the LSP)

**(a) Partial semantic model under syntax errors.** Remove the
`TaxiDocument.empty()` short-circuit for tooling consumers. Granularity in two steps:

- *Per-file*: a file with a syntax error no longer suppresses semantics for the rest of
  the workspace (the per-file token collection already supports this).
- *Per-declaration*: within a broken file, compile the top-level declarations that parsed
  cleanly; represent the broken one as an "errored declaration" node with a name and
  source range where recoverable.

Exit criterion: while typing inside one model, hover/completion/definition still work
against every other type in the same file and workspace. This single change removes most
of the `lastSuccessfulCompilation` juggling.

**(b) Lean into ANTLR error recovery instead of fighting it.** Delete
`TokenInjectingErrorStrategy`. ANTLR's `DefaultErrorStrategy` already produces trees with
error nodes for most mid-typing states; treat that tree as the always-present structural
truth, and teach *consumers* to read recovery signals (error nodes, null-valued subrules,
`ctx.exception`) the way Ballerina providers read `isMissing()`.

**(c) Token roles.** During compilation, stamp resolved roles back onto tokens/ranges:
"this identifier is a collection-option name", "this is a sort direction", "this
identifier resolves to type X". A simple side-table
(`tokenRoles: Map<SourceRange, TokenRole>`) produced by the compiler fixes semantic
highlighting for soft keywords and gives hover/completion a semantic anchor — the
Kotlin-LSP "switch on resolved meaning, not syntax" move.

**(d) Single-source-of-truth vocabularies as API.** Expose what the compiler already
knows: `CollectionOptionsCompiler.validOptionNames` (+ per-option value type and doc
text), stdlib function signatures, soft-keyword sets. LSP code must never re-hardcode a
list the compiler validates against.

**(e) Fix the known `contextAt` inconsistency** (the documented token-table vs
token-cache hack in `Compiler.kt:618-628`) — it sits under every interactive feature.
Likely mechanism found: `CompilerTokenCache` never invalidates superseded entries — the
invalidation logic is inside a commented-out block (`Compiler.kt:236-238`) — so stale
`CharStream` parses accumulate, and `get(sourceName)` returns the *first* name-match,
which may be an old version. This is both the probable cause of the hack and an unbounded
memory leak in long editing sessions.

### 5.1.1 Sizing: the compiler is already 90% structured for this

Investigation shows 5.1(a) is **not** a compiler re-architecture. The pipeline is already
per-file and per-declaration at every level except the final gate:

- **Per-file isolation exists**: `collectTokens()` parses each stream independently,
  explicitly "to allow tooling ... to get as much token / type data as possible"
  (`Compiler.kt:721-731`). One broken file never poisons another's tokens.
- **Per-declaration exclusion exists**: `TokenCollator.collateExceptions()`
  (`TokenCollator.kt:393-399`) already skips declarations whose context carries a parse
  exception and collects the clean siblings from the same file.
- **The compile driver is per-declaration and error-accumulating**:
  `TokenProcessor.compileTokens()` → `compileToken(name, token)` compiles one declaration
  at a time, collecting `Either` errors (`TokenProcessor.kt:451-510`).
- **The all-or-nothing behaviour is a three-line guard** at
  `Compiler.kt:584-586`, annotated by its author: *"leaving this approach for backwards
  compatibility. We could try to continue compiling, with the tokens we do have."*
  (`queriesWithErrorMessages` has a twin guard at `Compiler.kt:572-574`.)

The actual work: gate the two short-circuits behind a `CompilerConfig` option
(tooling/partial mode — existing consumers keep current behaviour); wrap the
`compileToken` dispatch in a per-declaration `Throwable` guard that converts unexpected
exceptions into a `CompilationError` for that declaration; filter declarations whose
names contain ANTLR missing-token markers; decide the cascade-error policy for
references to a declaration that was dropped mid-edit (report as-is, downgrade in
tooling mode, or let the LSP's `TypeRepository` fall back to `lastSuccessful` for those
symbols — it already merges both).

Residual risk (the honest long tail): declarations mended by ANTLR *inline* recovery
(single-token insertion/deletion) have `ctx.exception == null`, so they pass the
collator's guard with error nodes inside, and downstream compilers
(`FieldCompiler`/`ExpressionCompiler`) may NPE on them. The per-declaration guard makes
that fail-safe — a crash degrades to "this one declaration is absent", which is today's
behaviour scoped from the whole workspace down to one declaration.

Blast radius: ~6 files (`Compiler.kt` guards + cache invalidation, the
`TokenProcessor` driver loop, a `CompilerConfig` flag) plus tests. The 3,099-line
`TokenProcessor` body does not get restructured.

Token roles (5.1(c)) are similarly accretive, not a refactor: the resolution sites
(e.g. `CollectionOptionsCompiler` strategies, type-reference resolution) already hold
both the source range and the resolved meaning; the work is a `TokenRoleStore` side-table
plus one-line stamps at each site, adopted incrementally — an MVP covering collection
options and type references is small, and coverage grows role by role.

### 5.2 Pillar 2 — completion as a provider registry keyed by rule-context class

Replace all three `when` dispatchers with the Ballerina pattern, in OSS:

```kotlin
interface CompletionRuleProvider {
   /** The TaxiParser rule-context classes this provider handles. */
   val attachmentPoints: List<Class<out ParserRuleContext>>

   /**
    * May decline (e.g. cursor is in the predicate slot of a ParameterConstraint,
    * not the options slot) — the router then continues walking up the tree.
    * This is where intra-node cursor-position checks live.
    */
   fun canProvideFor(context: CompletionContext, node: ParserRuleContext): Boolean = true

   fun provide(context: CompletionContext, node: ParserRuleContext): List<TaxiCompletionItem>
}
```

```kotlin
class CompletionRouter(providers: List<CompletionRuleProvider>) {
   private val byContextClass: Map<Class<*>, List<CompletionRuleProvider>> = index(providers)

   fun complete(context: CompletionContext): List<TaxiCompletionItem> {
      var node = context.nodeAtCursor
      while (node != null) {
         context.cancelToken.checkCanceled()
         val provider = byContextClass[node.javaClass]
            ?.firstOrNull { it.canProvideFor(context, node!!) && node !in context.visited }
         if (provider != null) return provider.provide(context, node)
         context.visited += node
         node = node.parent as? ParserRuleContext
      }
      return emptyList()
   }
}
```

Key properties:

- **Graceful degradation by construction**: a new grammar rule with no provider falls
  through to its nearest handled ancestor — grammar growth can make completions less
  specific, never absent.
- **`CompletionContext`** carries: caret in both coordinate systems (LSP `Position` and
  tree offset), node at cursor, the visited chain, the compilation snapshot (tokens
  always present; `document: TaxiDocument?` optional, per Pillar 1), a `TypeRepository`,
  and a cancel token. Semantic lookups are lazy and nullable; providers must produce
  keyword/snippet/structural output when semantics are absent.
- **Snippets and keywords centralized** in one enum + builder (Ballerina's
  `Snippet`/`SnippetGenerator`), replacing `TopLevelCompletions` and inline literals.
- **Typed item wrappers** (`SymbolCompletionItem`, `SnippetCompletionItem`, …) carrying
  the originating symbol, so sorting is a separate concern: integer ranks encoded as
  `sortText`, with type-assignability promotion when semantics exist.
- **Registration** stays constructor-injected via `LspServicesConfig` (the existing,
  well-designed seam) — OSS ships the default provider list; Orbital appends or replaces
  providers. No ServiceLoader needed at our scale; an explicit list is greppable.
- Router and providers wrapped in catch-and-log so one bad provider degrades to "no
  completions for this keystroke", never a dead session.

**Consolidation (query + schema under one roof).** *(Implemented on this branch.)* Orbital's
`QueryCodeCompletionProvider` decomposes into per-context OSS providers
(query directives, `call` mutation targets, `using`/`excluding` service restrictions,
annotation names, post-query-body keywords…). The *structure* — which context yields which
kind of suggestion — moves to OSS, so plain-taxi users get query completions backed by the
workspace's own `TaxiDocument` (services/operations are all in there). The *data sources*
stay pluggable behind one OSS interface, `QueryCompletionDataSource` (services / operations /
query operations / streams / models-returnable-from-operations, plus an explicitly optional
`discoverableModelsGivenFacts` that returns empty in OSS): OSS ships a
`CompilationResultQueryCompletionDataSource` (with last-successful fallback); Orbital
implements the same interface over its federated `Schema` and its query-engine graph search
(wrapping `Algorithms.findAccessibleModels`), injecting it via a
`QueryCompletionDataSourceFactory` through `ProviderRegistryCompletionService` /
`LspServicesConfig`. Orbital's LSP package shrinks to: the data-source adapter +
schema-change reload + auth, and its ~600-line provider is deleted.

### 5.3 Pillar 3 — state model: parse eagerly, compile lazily, cancel cheaply

Adopt Ballerina's split:

- `didChange` applies text and re-parses **only the changed file** (the
  `CompilerTokenCache` is already keyed by `CharStream`; per-file reuse is most of the
  work). No compile on the push path.
- Semantic compilation is computed **on demand** when a feature pulls it, memoized on an
  immutable workspace snapshot; an edit invalidates only the touched file's contribution.
- Replace the unsynchronized `sources`/`charStreams` maps with an immutable snapshot swap
  (or a per-workspace lock); in-flight requests keep reading their snapshot.
- Diagnostics publishing is trailing-edge debounced; feature requests honour lsp4j's
  `CancelChecker` so a keystroke cancels stale work.

The current debounced whole-workspace compile is tolerable at today's project sizes, so
this pillar can trail Pillars 1–2 — but the thread-safety fix (snapshot swap) should not
wait.

### 5.3.1 The path to incremental semantic compilation

"Compile only what changed" decomposes into tiers, and more of the foundation exists
than expected:

**Already in place:**
- Per-file parse incrementality (`CompilerTokenCache`, keyed by `CharStream`).
- Per-file token maps: `TokenStore` is per-source (`tokenTable(sourceName)`),
  `typeNamesBySource` exists; `Tokens.combine` flattens views but the per-file
  granularity is retained underneath.
- **Compile-against-precompiled** already exists: `TokenProcessor` seeds its
  `TypeSystem` from `importSources: List<TaxiDocument>` — this is how package
  dependencies compile today.
- **Two-phase register/define**: `TypeSystem.getOrCreate` creates undefined shells
  (`ObjectType.undefined`) whose definitions attach later, and extensions mutate
  definitions in place (`addExtension`). References flow through the shared instance,
  so a declaration can be *redefined in place* and every referrer sees the update —
  avoiding the referrer-closure invalidation explosion that kills naive incremental
  designs in object-referential type graphs.

**Tier 1 — project-level incrementality (cheap; reuses the `importSources` seam).**
In a multi-project workspace, recompile only the changed project and its downstream
dependents, passing unchanged upstream projects' last `TaxiDocument` as `importSources`.
No new compiler machinery; mostly LSP-side orchestration in `TaxiCompilerService`
(today it compiles all workspace sources as one flat blob).

**Tier 2 — declaration-level incrementality (real work; build only if scale demands).**
Requires a name-level dependency graph. The natural choke point exists:
`TypeSystem.getOrCreate`/lookup is where every cross-declaration reference resolves, and
`tokensCurrentlyCompiling` already tracks "who is asking" — recording
(compiling-declaration → referenced-name) edges there is cheap. Invalidation on edit =
declarations in the changed file + reverse closure over those edges. Complications to
price in: type extensions (any file mutates types declared elsewhere — edges must
include extension→target and recompiles must replay extensions), enum synonyms
(`SynonymRegistry` links across files), and whole-workspace analyses (duplicate
detection stays global, but it's name-set based and cheap).

**Design constraints to adopt during Phase 1 so this door stays open** (near-zero cost
now): don't flatten away per-file token granularity when touching `Tokens`, and route
all name resolution through the `TypeSystem` lookup choke point rather than ad-hoc
scans, so edge-recording can be added later without a hunt.

Sizing: smaller than it reads, because **parse-level incrementality already exists** —
`CompilerTokenCache` is keyed by `CharStream` identity, and `updateSource` replaces only
the edited file's stream, so unchanged files hit the cache today. What's genuinely
missing is confined to `TaxiCompilerService` (348 lines) and its call sites in
`TaxiTextDocumentService`: the snapshot swap for the unsynchronized maps, converting the
push-compile (`didChange` → Flux) into pull-with-memoization (a pull path already
half-exists via `getOrComputeLastCompilationResult`), and honouring `CancelChecker`.
The expensive-sounding item — incremental *semantic* analysis with dependency tracking —
is deliberately out of scope and deferrable indefinitely: whole-workspace semantic
compile per burst is the status quo and acceptable at current scale.

### 5.4 Pillar 4 — the regression net and the grammar-evolution forcing function

**(a) Golden-file completion corpus.** Directory of cases, one file each:

```yaml
# completion/collection-options/option-names-partial.yaml
source: |
  find { Person[](li<caret>) }
expect:
  contains: [ "limit:", ... ]      # asserted as a subset, like Ballerina's isSubList
```

A test walks the directory; a regenerator flag rewrites expectations from actual output
after intentional changes. Cases are cheap enough to write that every bug fix and every
new grammar feature adds some — including the mid-typing states
(`Person[](`, `Person[](limit`, `Person[](orderBy: DateOfBirth `).

**(b) Exhaustiveness tripwire.** Ballerina lacks this; we can have it because ANTLR
generates the full rule set:

```kotlin
// Reflect over TaxiParser's nested *Context classes.
// Every context class must be either claimed by a registered provider's
// attachmentPoints, or listed in KNOWN_UNHANDLED with a comment.
val unaccounted = allParserRuleContexts() - registry.attachmentPoints - KNOWN_UNHANDLED
unaccounted.shouldBeEmpty()
```

Effect: adding a grammar rule fails an LSP test until the author either writes a provider
or consciously allow-lists the rule ("inherits parent behaviour"). Because the LSP lives
in the same repo as the grammar, this runs on every grammar PR. This is the mechanism
that ends "grammar evolved, LSP never heard about it".

**(c) Definition of done.** Language-feature design notes gain a standing "editor
support" section (option names? snippets? token roles? golden cases?), and the checklist
is enforced by (b) rather than by memory.

## 6. What this means for the other features

- **Hover / definition / references**: migrate onto one compiler-provided
  `symbolAt(file, offset)` primitive (declaration vs reference), shrinking each feature
  to a mapping layer and deleting the deep context-navigation chains.
- **Semantic tokens**: rebuild on Pillar 1(c) token roles (fixes soft keywords), then
  re-enable the capability or delete the 230 dead lines — not the current limbo.
- **Signature help / code actions**: keep, port to the router's context primitives
  opportunistically.
- **taxi.conf / HOCON subsystem**: already the best-abstracted part; leave alone, treat
  as the in-repo exemplar of the customizer pattern.
- **Transport**: keep lsp4j. Fold the websocket session host (duplicated today in
  Orbital's cockpit-core and taxi-playground) into an OSS `taxi-lang-server-websocket`
  module with the Guava-cache session lifecycle; both consumers delete their copies.

## 7. Rewrite vs evolve

**Evolve, replacing one subsystem at a time.** A full rewrite is not justified:

- The extension seams (`LspServicesConfig`, `CompletionProvider`/`TypeRepository`/
  decorators/customizers, `WorkspaceSourceService`) are genuinely good and are what
  Orbital depends on — the re-architecture blast radius concentrates almost entirely in
  the completion internals, which need replacing regardless.
- The compiler's tooling API (`contextAt`, `getNearestToken`, `lookupSymbolByName`,
  error-tolerant token collection) is a real asset to build on.
- The completion subsystem is small (~1,100 lines OSS + ~600 Orbital): this is a
  *rewrite of the completion engine inside the existing server*, not a rewrite of the
  server.

## 8. Migration plan

**Phase 0 — safety net (before touching behaviour).**
Stand up the golden-file harness; resurrect the `xdescribe`d completion tests as cases
encoding *current* behaviour; add the exhaustiveness tripwire with today's uncovered
rules seeded into `KNOWN_UNHANDLED` (making the debt visible and append-only-reviewed).

**Phase 1 — compiler: error-tolerant semantics.**
Flag-gated removal of the two short-circuits; per-declaration guard in the
`TokenProcessor` driver; delete `TokenInjectingErrorStrategy`; fix the token-cache
invalidation bug behind the `contextAt` hack; expose collection-option/stdlib
vocabularies as API. Exit criterion: editing one file with a syntax error leaves
semantics for all other sources — and this file's clean declarations — intact and
queryable. See §5.1.1: bounded surface (~6 files), with the risk in the long tail of
inline-recovery edge cases, contained by the per-declaration guard and the Phase 0
corpus.

**Note on ordering: Phases 1 and 2 are independent and can run in parallel.**
The provider registry (Phase 2) is pure LSP-side reorganisation and works against
today's tokens-plus-`lastSuccessful` state — exactly how Ballerina providers behave when
the semantic model is absent. Phase 1 upgrades what providers can say about the file
being edited (in-file semantics mid-typing: enum values of a type declared in the broken
file, fields of the model under edit), but the registry, guards, golden corpus,
tripwire — and most of the collection-options completions, whose option names come from
a static compiler API — do not need it. If sequencing is forced, Phase 2 first delivers
the user-visible wins sooner, and its corpus then protects the Phase 1 rollout.

**Phase 2 — completion engine replacement + consolidation (the bulk).**
Build router, `CompletionContext`, snippet registry, typed items, sorting. Port the two
OSS `when` blocks 1:1 into providers (golden corpus pins behaviour). Port Orbital's
query-completion *structure* into OSS providers with data sources behind interfaces;
Orbital's module shrinks to adapters. Coordinate one breaking bump of the
`CompletionProvider` SPI with Orbital (the other seams can stay stable).

**Proving case (end of Phase 2): collection options.** Providers for
`ParameterConstraintContext` / `CollectionOptionListContext` / `CollectionOptionContext` /
`OrderBySpecContext` / `CollectionSortDirectionContext`:
predicate-slot vs option-slot discrimination via `canProvideFor` offset checks;
option names sourced from `CollectionOptionsCompiler.validOptionNames` with per-option
docs; remaining-options filtering (no duplicate suggestions); `asc`/`desc` after an
`orderBy` expression; golden cases for the mid-typing states. If the architecture makes
*this* easy, it has met its goal.

**Phase 3 — state model.** Snapshot swap for thread safety (early), then per-file
re-parse on `didChange`, lazy pull-based compilation with cancellation, debounced
diagnostics.

**Phase 4 — cleanup and consolidation.**
Shared websocket module (Orbital + playground delete their copies); semantic tokens
rebuilt on token roles or deleted; deprecated `LintingService` removed; dead code in the
Orbital package (the stubbed `SchemaTypeRepository`, unfinished helpers) deleted.

## 9. Risks and open questions

- **Partial compilation's long tail.** The headline change is small (§5.1.1), but
  declarations mended by ANTLR inline recovery can reach the semantic compilers with
  error nodes inside, surfacing NPEs/garbage-name cases one at a time. Mitigation: the
  per-declaration `Throwable` guard makes every such case fail-safe (one declaration
  absent, not an empty document), and the compiler test suite plus golden corpus catch
  regressions.
- **Orbital SPI break.** The `CompletionProvider` signature changes once. Everything else
  Orbital touches (`TypeRepository`, `WorkspaceSourceService`, `LspServicesConfig`,
  `forceReloadOfSources`) can remain stable through Phase 2.
- **Router mis-dispatch on badly broken trees.** The parent-walk plus `canProvideFor`
  guards cover most states; if a gap remains, the scoped antlr4-c3 experiment (§4) is the
  fallback — deliberately deferred, not foundational.
- **Scope discipline.** Each pillar is independently shippable; the plan fails if
  Phase 1 balloons into "rewrite the compiler". The per-file/per-declaration split is the
  guard rail.
