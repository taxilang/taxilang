# RDF/OWL import: what we can build now

**Status:** Analysis and decisions, 2026-11-20. Branch `rdf-import`, which is based on `feature/ontology-primitives`.
**Design:** [rdf-to-taxi-by-example.html](rdf-to-taxi-by-example.html) (copied from the original design session).
**Builds on:** [../ontology-primitives/spec.md](../ontology-primitives/spec.md) (`concept`, `relationship`, `satisfies`).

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
