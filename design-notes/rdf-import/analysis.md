# RDF/OWL import: what we can build now

**Status:** Analysis and decisions, 2026-11-20. Built, 2026-11-23 (see [What was built](#what-was-built)). Branch `rdf-import`, which is based on `feature/ontology-primitives`.
**Design:** [rdf-to-taxi-by-example.md](rdf-to-taxi-by-example.md) (copied from the original design session).
**Builds on:** [../ontology-primitives/spec.md](../ontology-primitives/spec.md) (`concept`, `relationship`, `satisfies`).
**Docs:** [Importing an RDF / OWL ontology](../../docs2.0/src/pages/docs/other-api-specs/rdf-owl.mdx).

## Changed since: relationships that concepts take part in

**2026-11-30.** The importer now follows [what Taxi does with an ontology's semantics](execute-preserve-defer.md),
using [relationships without a fixed source](../ontology-primitives/relationship-participation.md). It never writes an
assertion the ontology doesn't make, and an axiom it can't act on never stops its class or property being imported.
The rows below for V-04, L-02, L-03 and S-02 describe the first version, and are replaced by this:

| Spec | Now |
|---|---|
| V-04 | Gone. One semantic type per datatype property, listed by every concept that uses it. No `@Synthesized` subtypes, no `keepGeneric`, and the `@Synthesized` annotation is removed. |
| L-01, L-02 | Every object property is one relationship, carrying its `@Iri`. A single named domain is its source; otherwise it has none. A single named range is its target; otherwise it has none. `DOMAIN_MISSING` is only reported for a property that has no domain and that no class uses (it's still written). `RANGE_MISSING` is no longer reported for object properties. `missingDomain` and `missingRange` still work. |
| L-03 | Any restriction on a property makes the class take part in the relationship (a bare line in its body). Only `owl:allValuesFrom` narrows it, and only an unqualified count (or a qualified one on `owl:Thing` or the range) or `owl:FunctionalProperty` sets a cardinality. Everything else a restriction says (`owl:someValuesFrom`, qualified counts, `owl:hasValue`, nested restrictions, unions) is kept as an `@OwlStatement`. A narrowing that conflicts with the target the class already has is kept as an `@OwlStatement` too, and reported as `RELATIONSHIP_REFINEMENT_CONFLICT`. |
| S-02 | A union domain isn't split. The relationship has no source, each member of the union takes part, and the domain is kept as `@OwlStatement("Domain: …")`. A union range gives a relationship with no target, and is kept as `@OwlStatement("Range: …")`. `UNION_DOMAIN_SPLIT` and `IRI_DUPLICATE` are gone. |
| C-04 | The shared package declares `@Iri`, `@OwlStatement` and `@Deprecated`. Its version is now 2.0.0. |

`@OwlStatement` holds the axiom in OWL Manchester syntax, with full IRIs. It sits on the line in a concept's body that it
qualifies, or on the concept or relationship it's about. An axiom that names a literal value can't be kept: Taxi reads
a string literal without unescaping it, so an annotation can't hold Manchester syntax's quotes. Those restrictions are
reported as `UNSUPPORTED_RESTRICTION`, and the class still takes part.

The real-ontology tests check that nothing is invented (every narrowing, cardinality, relationship end and inheritance
traces to the source) and nothing is blocked (every class and object property is imported).

| Report line | FIBO before | FIBO now | QUDT before | QUDT now |
|---|---|---|---|---|
| `RELATIONSHIP` | 649 | 1,113 | 11 | 92 |
| `RELATIONSHIP_NARROWING` | 209 | 195 | 0 | 19 |
| `RELATIONSHIP_PARTICIPATION` | – | 2,571 | – | 79 |
| `OWL_STATEMENT_PRESERVED` | – | 2,569 | – | 5 |
| `NARROWING_DROPPED` | 1,812 | – | 90 | – |
| `RELATIONSHIP_REFINEMENT_CONFLICT` | 195 | 3 | 0 | 2 |
| `DOMAIN_MISSING` | 416 | 113 | 80 | 17 |
| `RANGE_MISSING` (datatype properties only, now) | 199 | 15 | 17 | 11 |
| `UNION_RANGE_DROPPED` / `UNION_DOMAIN_SPLIT` | 12 / 7 | – | – | – |
| `SYNTHESIZED_TYPE` | 102 | – | 49 | – |

## What was built

All of it is in the `rdf-to-taxi` module, plus the `taxi import rdf` command in `taxi-cli`. Ticket ORBI-73.
No grammar or language changes were needed. Tests are named after the spec IDs.

| Spec | Built | Differences from the design |
|---|---|---|
| C-01 | Yes | A concept always has a body: `concept Bond {}`. |
| C-02 | Yes | `SchemaWriter` now keeps blank lines in docs. Multi-line docs put `[[` and `]]` on their own lines. |
| C-03 | Yes | No `Thing` root. Also drops parents already inherited through another parent (`REDUNDANT_SUPERCLASS`), and breaks subclass cycles (`SUBCLASS_CYCLE`). |
| C-04 | Yes | Default package name is `imported/<last part of the ontology IRI>`. The `@Iri` / `@Synthesized` / `@Deprecated` declarations go in a shared `taxi/rdf-annotations` package that every package depends on (declaring them in each package would be a duplicate-declaration error). Packages that depend on each other are reported (`PACKAGE_CYCLE`). |
| V-01 | Yes | The XSD table also covers int, long, double, float, time and the other integer types. |
| V-02 | Yes | Members are written in IRI order of their property, as the rule says (the design's example lists them in another order). A functional property caps any restriction at one. |
| V-03 | Yes | |
| V-04 | Yes | "Unrelated" means the classes at the top of each line of inheritance that use the property: their descendants reuse that subtype. A class inheriting two subtypes that restates the property is reported (`GENERIC_PROPERTY_AMBIGUOUS`). The profile renames a subtype with the key `"<class IRI> <property IRI>"`. |
| V-05 | Yes | `COLLAPSE_CANDIDATE` looks for classes that are the stated range of an object property. A value property something else still uses keeps its declaration. |
| L-01 | Yes | Relationships use the same `unstatedCardinality` switch as members. |
| L-02 | Changed | Not emitted without a domain or range (`DOMAIN_MISSING` / `RANGE_MISSING`), unless the profile names `missingDomain` / `missingRange`. |
| L-03 | Built in full | `allValuesFrom` alone keeps the relationship's cardinality (so the design's example comes out `BondIssuer?`). C12–C15 are checked first; failures are `RELATIONSHIP_REFINEMENT_CONFLICT`. |
| L-04, L-05 | First version | As planned: flattened / independent, and counted. |
| S-01 | Yes | Constants keep `@Iri` and label docs. A property pointing at an enum becomes a member (`LINK_AS_MEMBER`). |
| S-02 | First version | Domain unions split with an `Of` suffix; the shared `@Iri` is reported by the importer (`IRI_DUPLICATE`), not the compiler. A range union isn't emitted (`UNION_RANGE_DROPPED`, needs a decision) unless `missingRange` is set. |
| S-03 | Yes | One count per kind of axiom. Every statement no rule used is counted as `UNHANDLED_STATEMENT`. |
| N-01 | Yes | Primitive type names are reserved too (`String_`). `Type` isn't a Taxi keyword, so `fi:type` as a datatype property stays `Type`. |
| N-02 | Yes | Terms from different modules that clash move into a namespace named after their module (`fibo.contracts.hasCounterparty`), instead of taking a suffix. Terms from the same module are numbered. |
| N-03 | Yes | Settings added beyond the sketch: `packages`, `version`, `missingDomain`, `missingRange`, `lockFile`, `allowBreakingChanges`. |
| N-04 | Yes | Text and JSON. A baseline report makes CI fail when the needs-a-decision count rises. |
| N-05 | Yes | The lock file is JSON (`ontology-import.lock.json`). An explicit name in the profile still beats the lock. Enum constants aren't locked: they keep their local names. Replacements are read from `dcterms:isReplacedBy` and OBO's `IAO_0100001`. |
| B-01 | Already works | |
| B-02, R-01 to R-03 | Not here | Orbital. |

## Scope

We take the design's proposals as the starting point. In this branch we build the parts that work with the language as it is on `feature/ontology-primitives`. Where a proposal needs a language change, we use the design's "first version" behaviour (drop the construct and count it in the report) and stop there.

Not in scope here, because these belong to Orbital:

- B-02 (querying in the ontology's vocabulary).
- Part 7, "the return leg" (R-01 to R-03: the JSON-LD context, JSON-LD results, and the round trip).

## How this was checked

We wrote the design's "expected out" Taxi into one schema and compiled it on the rebased ontology branch. The schema covered:

- concepts with several parents
- semantic types with `@Iri`
- a synthesized `PersonName`
- an enum with `@Iri` on each constant
- relationships with `?` and `[]` targets
- a relationship from `Thing`
- the narrowing `hasIssuer -> BondIssuer`
- two relationships that share one `@Iri` (S-02)
- a deprecated type
- the B-01 models: `model BondRecord satisfies Bond, hasIssuer { ... }`, and an issuer record that satisfies `BondIssuer`

**Results:**

- The whole schema compiled with no errors and no warnings.
- `@Iri` and `@Synthesized` compile whether or not they are declared as annotation types.
- `SchemaWriter` wrote the compiled schema back out, and that output compiled again with no messages. So the importer can build compiled objects and let `SchemaWriter` print them, as the other importers do.
- The compiler correctly rejects the two cases the importer has to avoid producing:
  - parents that give a concept the same member with different cardinality (C6)
  - a narrowing whose target is not a sub-concept of the declared target (C13)

**Two differences between the design and the compiler.** The design says "where the compiler differs, the compiler wins".

1. **A concept always has a body.** The grammar requires `{ }`, so the importer writes `concept Bond {}` rather than `concept Bond`.
2. **Blank lines inside `[[ ]]` docs are lost.** C-02 lays out a doc block as: label, blank line, definition, blank line, alternative labels. After the round trip, the blank lines were gone. We still need to find out whether the parser or `SchemaWriter` drops them. If it is `SchemaWriter`, the fix is small and is not a language change.

## Spec by spec

Each row gives what we will build:

- **Build:** implement as the design describes.
- **First version:** implement the design's fallback, which drops the construct and reports it.
- **Not here:** out of scope for this branch.

| Spec | Design status | Plan | Notes |
|---|---|---|---|
| C-01 Class to concept | Designed | Build | Always writes `{}` (see above). |
| C-02 Labels to docs | Designed | Build | Depends on the blank-line check above. |
| C-03 Subclasses | Designed | Build | Concepts with several parents compile. `Thing` in the design is only an example, so there is no generated root: a class with no named parent has no `inherits`, and `rdfs:subClassOf owl:Thing` is ignored. |
| C-04 Ontology to package | Designed | Build | The importer writes `taxi.conf`, maps namespaces and groups modules into packages. All of this is importer-side. |
| V-01 Property to type | Proposed | Build | Uses the XSD → Taxi base type table. `xsd:dateTime` becomes `Instant`. |
| V-02 Members and cardinality | Designed | Build | For the "Open" row (only `rdfs:domain`, no cardinality), we use the design's candidate, `T[]`, and add a profile switch. |
| V-03 Value hierarchies | Designed | Build | Plain type inheritance. |
| V-04 Generic properties | Proposed | Build | `@Synthesized` subtypes compile. Needs the ancestor check across the class hierarchy. |
| V-05 Value-object classes | Designed | Build | Only for classes the profile lists. Also reports `COLLAPSE_CANDIDATE`. |
| L-01 Object property | Designed | Build | |
| L-02 No domain | Designed | Changed | With no `Thing` root, a relationship has no source to use. An object property with no domain (or no range, or `owl:Thing` as either) is not emitted, and is reported as `DOMAIN_MISSING` / `RANGE_MISSING` under "needs a decision". The profile can name a concept to use instead. |
| L-03 Narrowing | Designed | **Build in full** | The compiler already supports restrictions (C12–C15), so we can skip the design's "drop narrowing in the first version" step. The importer must check C13, C14 and C15 itself. Where a narrowing would fail them, it skips it and reports `RELATIONSHIP_REFINEMENT_CONFLICT`. |
| L-04 Sub-properties of links | Open | First version | A relationship hierarchy (`specialises`) is a language change. Each relationship is imported on its own and reported as `OBJECT_SUBPROPERTY_DROPPED`. Domain and range are still taken from the parent property. |
| L-05 Inverses | Deferred | First version | `inverse` is a language change. Both directions are imported as separate relationships and reported as `INVERSE_DROPPED`. |
| S-01 Individuals to enums | Designed | Build | For classes the profile lists, plus `owl:oneOf` classes (Proposed). Enum constants can carry `@Iri`. |
| S-02 Unions | Open | First version, partly | The split-with-`Of`-suffix rule compiles. **Stops at:** the compiler's `IRI_DUPLICATE` warning, which is compiler work, so the importer reports duplicates in its own report instead. Using Taxi union types as a relationship source would need R1 relaxed, which is a language change. |
| S-03 Dropped and counted | Deferred | Build | Defined classes are imported as subclasses. Everything else is counted. |
| N-01 Deriving names | Proposed | Build | Reserved words get a `_` suffix. Backtick escaping also works, but the suffix matches the design. |
| N-02 Collisions | Proposed | Build | Relationships share a namespace with types (R3), so a relationship and a type can collide too. The importer has to check that. |
| N-03 The profile file | Proposed | Build | A HOCON file, like `taxi.conf`. We leave out the `instances` block, which is only used by R-02 (Orbital). |
| N-04 The import report | Designed | Build | Text and JSON. |
| N-05 Regeneration | Proposed | Build | The lock file and the change summary are importer-side. Taxi has no built-in deprecation, so "deprecated" is an annotation plus a line in the docs (see decision 1). |
| B-01 Models and services | Designed | Already works | Checked as described above. Nothing to build. Strict or lenient satisfaction (Open) can be a profile switch that writes every member as optional. |
| B-02 Querying | Designed | Not here | Orbital. |
| R-01 to R-03 Return leg | Proposed | Not here | Orbital. The Taxi side already supports what R-01 needs: `@Iri` is kept on types, concepts, relationships and enum constants in the compiled schema, under a stable qualified name. |

### Open questions from the design

| Question | Plan in this branch |
|---|---|
| Datatype property rule (V-01, V-04) | Build as proposed. The report shows how often it applies. |
| No cardinality stated (V-02) | Default to `T[]`, with a profile switch. |
| Strict or lenient satisfaction (B-01) | Profile switch for "all members optional". Strict is the default. |
| Instance identity (R-02) | Not here (Orbital). |
| Nested results and relationships (R-01) | Not here (Orbital). |
| Relationship hierarchy (L-04) | Language change. Flatten and count. |
| Unions (S-02) | Split and suffix. |
| SHACL as a second input | Not here. |
| Alignment annotation | Not here. Named-class `owl:equivalentClass` is counted as dropped. |

## Decisions

1. **Annotations.** `@Iri`, `@Synthesized` and `@Deprecated` are declared the way the Avro and Protobuf importers declare theirs: a small Taxi declaration held in a Kotlin object (`RdfAnnotations.taxi`), in namespace `lang.taxi.formats.rdf`. We use the US spelling `Synthesized`, where the design says `Synthesised`. Consumers include that source alongside the generated schema. Orbital looks up `@Iri` by its qualified name, `lang.taxi.formats.rdf.Iri`.
2. **No root concept.** See C-03 and L-02 above.
3. **RDF library:** Eclipse RDF4J (`rdf4j-model` plus the Rio parsers). It reads Turtle, RDF/XML (FIBO is published as RDF/XML), N-Triples and JSON-LD, and it is lighter than Jena. We need no reasoner, because the design says to run the importer over an ontology that has already been reasoned.
4. **Where the importer lives:** a new `rdf-to-taxi` module next to `jsonSchema-to-taxi`. A `taxi` CLI command comes in a later phase.

## Suggested phases

Each phase ends with tests named after the spec IDs: a Turtle fixture goes in, the expected Taxi comes out, and the output must compile.

1. **Skeleton.** The module, RDF loading, profile parsing, and the report model (buckets: emitted, collapsed, dropped, needs a decision).
2. **Classes.** C-01, C-02, C-03, and the `RdfAnnotations` declarations.
3. **Values.** V-01, V-02, V-03.
4. **Links.** L-01, L-02, L-03 (with the pre-checks), and L-04/L-05 as first versions.
5. **Sets and leftovers.** S-01, S-02, S-03.
6. **Naming.** N-01, N-02.
7. **Packaging and report.** C-04 (`taxi.conf`, several packages), N-04 (text and JSON).
8. **Inference-heavy rules.** V-04, V-05.
9. **Stability.** The N-05 lock file and change summary.
10. **CLI and docs.**

Phases 2–4 give an importer that is useful on a real ontology. Its first report shows how often L-04 and L-05 occur, and that count is what the design uses to decide how urgent the language work is.
