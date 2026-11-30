---
title: What Taxi does with an ontology's semantics
description: Taxi imports enterprise ontologies to make them useful in Orbital, not to reproduce OWL. Each OWL construct is executed, preserved as source metadata, or left to RDF/OWL tooling.
status: designed
updated: 2026-11-30
tags: [rdf, owl, import, ontology, planner]
---

This note sets the principle the RDF importer and the ontology primitives work to, and sorts every OWL
construct the importer meets by it. It was accepted on 2026-11-30; [decisions](#decisions) records what was
settled in review. It's the yardstick for [relationship participation](../ontology-primitives/relationship-participation.md)
and for any later language change prompted by an ontology.

## The principle

Taxi isn't trying to reproduce RDF/OWL. The aim is that an enterprise can take an ontology it already has,
such as FIBO or QUDT, map its operational systems onto it, and run meaningful queries through Orbital.

- **A language change has to earn its place** by what it gives semantic discovery, mapping, planning or
  execution. How often a construct appears in FIBO is not a reason on its own.
- **The importer never asserts what the ontology doesn't say.** Where Taxi can't express an axiom
  faithfully, it keeps the axiom as metadata or leaves it out with a report. It never writes a stronger or
  different statement in its place.
- **An unsupported axiom never stops its class or property being imported.** The concept or relationship
  is still written; only the axiom is preserved or reported.
- **No synthetic concepts, no distorted hierarchies,** and nothing dropped without a report, just to make
  the output compile.

Every construct falls into one of three groups:

| Group | Meaning |
|---|---|
| **Execute** | Taxi and Orbital act on it: the compiler checks it, and the planner uses it. |
| **Preserve** | Kept with the declaration it belongs to, as metadata Taxi doesn't interpret. Orbital can still show it, search it, or hand it to a model. |
| **Defer** | Left to RDF/OWL tooling. The `@Iri` on each declaration links back to the source term, and the import report lists what was left out. |

## Where each construct goes

FIBO counts are from the production ontologies with the parts of OMG Commons they import (211 files,
3,194 classes, 1,113 object properties, 298 datatype properties).

| Item | OWL construct | FIBO | Group | Status |
|---|---|---|---|---|
| [E-01](#e-01) | `owl:Class`, `rdfs:subClassOf` a named class | 3,194 classes | Execute | :status[designed] |
| [E-02](#e-02) | Datatype properties | 298 | Execute | :status[designed] |
| [E-03](#e-03) | Object properties, `rdfs:domain` | 1,113 | Execute | :status[designed] |
| [E-04](#e-04) | `rdfs:range`, `owl:allValuesFrom` | 892 ranges, 149 restrictions | Execute | :status[designed] |
| [E-05](#e-05) | A class's restrictions on a property: it takes part | | Execute | :status[designed] |
| [E-06](#e-06) | `rdfs:subPropertyOf` between object properties | 634 properties have a parent | Execute | :status[designed] |
| [E-07](#e-07) | `owl:inverseOf` | 137 pairs | Execute | :status[designed] |
| [E-08](#e-08) | Unqualified cardinality, `owl:FunctionalProperty` | | Execute | :status[designed] |
| [E-09](#e-09) | `owl:oneOf` | | Execute | :status[designed] |
| [P-01](#p-01) | `owl:someValuesFrom` | 1,867 restrictions | Preserve | :status[designed] |
| [P-02](#p-02) | Qualified cardinality | 868 restrictions (487 are `min 0`) | Preserve | :status[designed] |
| [P-03](#p-03) | `owl:hasValue` | 236 restrictions | Preserve | :status[designed] |
| [P-04](#p-04) | Fillers Taxi can't name: nested restrictions, intersections | | Preserve | :status[designed] |
| [D-01](#d-01) | `owl:disjointWith` | 206 | Defer | :status[designed] |
| [D-02](#d-02) | `owl:equivalentClass` with a class expression | 70 | Defer | :status[designed] |
| [D-03](#d-03) | `owl:propertyChainAxiom` | 24 | Defer | :status[designed] |
| [D-04](#d-04) | Transitive, symmetric and other characteristics | 5 | Defer | :status[designed] |
| [D-05](#d-05) | Named individuals outside an `owl:oneOf` | | Defer | :status[designed] |

### E-01 · Classes and their named parents

:status[designed]

A class becomes a concept, and a named parent class becomes `inherits`. Unchanged from the
[import design](rdf-to-taxi-by-example.md).

### E-02 · Datatype properties

:status[designed]

A datatype property becomes a semantic type, and a member of the concepts that use it. This is what a model
maps its fields onto, so it's the core of mapping.

Each datatype property becomes exactly one semantic type, and every concept that uses it lists that type.
When unrelated classes share a property, they share the type.

The importer no longer writes a `@Synthesized` subtype per class (V-04 in the import design; 102 in FIBO).
Those subtypes were the datatype version of splitting a relationship per class, which
[relationship participation](../ontology-primitives/relationship-participation.md) replaced, and they
asserted types the ontology doesn't declare. A model that needs a narrower type, such as a bond's name as
distinct from a loan's, declares its own subtype.

### E-03 · Object properties

:status[designed]

Each object property becomes one relationship, carrying its `@Iri`. A single named `rdfs:domain` becomes its
declared source. Without one, the relationship has no source, and the concepts that take part in it list it
([E-05](#e-05)). The relationship's target is optional too.

A domain that's a union of named classes (`Bond or Loan`) isn't split into one relationship per class
(`hasObligorOfBond`, `hasObligorOfLoan`), as the importer does today: those names aren't in the ontology. The
relationship has no source, each class in the union takes part in it, and the domain is preserved
([P-04](#p-04)).

**Planner value:** a relationship is something a query can follow (`isIssuedBy::LegalEntityName`), and the
planner can find the systems that realise it.

### E-04 · What narrows a relationship's target

:status[designed]

Only two things say what *every* value of a property is, so only these narrow a target:

- `rdfs:range` sets the relationship's own target.
- `C ⊑ ∀p.D` (`owl:allValuesFrom`) narrows it for `C`: `p -> D` in `C`'s body.

When a range and a universal restriction, or universal restrictions from two parents, name classes that
aren't related, every value is in both. Taxi can't name that without a synthetic concept. The narrowings
that conflict are preserved ([P-04](#p-04)), and the concept keeps the target it would have without them:
the relationship's own, or a shared ancestor's. The importer finds 3 in FIBO, each a class's own `allValuesFrom`
against the target it already has.

A range that's a union of named classes can't be a relationship's target: the compiler only accepts a
concept there. The relationship is written with no target, and the range is preserved ([P-04](#p-04)).
FIBO has 10; before this change they weren't imported at all.

**Why:** the spike read `someValuesFrom`, qualified cardinalities and `min 0` restrictions as narrowings.
That asserted things FIBO doesn't say, and caused 364 of the 369 refinement conflicts in FIBO (see
[relationship participation](../ontology-primitives/relationship-participation.md#f-02)).

### E-05 · Taking part in a relationship

:status[designed]

Any restriction on a property, of any kind, tells us the class uses it: the concept takes part in the
relationship (a bare listing in its body). Taking part asserts nothing about how many values there are or
what they are, so it's safe for every restriction kind. What the restriction says beyond that is preserved
([P-01](#p-01) to [P-04](#p-04)).

A concept that takes part is never left out because its target can't be worked out. The relationship's
target is optional ([A-06](../ontology-primitives/relationship-participation.md#a-06)).

### E-06 · Relationship inheritance

:status[designed]

`isIssuedBy rdfs:subPropertyOf isProvidedBy` becomes an inheriting relationship:

```taxi
relationship isProvidedBy
relationship isIssuedBy inherits isProvidedBy
```

- Following `isProvidedBy` from a scope can use any system that realises `isIssuedBy`. A query asking
  "who provides this?" also finds issuers.
- A concept that takes part in a child relationship takes part in its parent.
- A child's target, where it has one, must be the parent's target or a sub-concept of it.
- A relationship can inherit from several parents, as a concept can (3 properties in FIBO).

The direction is accepted. The detailed compiler and planner design will be reviewed separately, and has to
keep to these principles:

- **Inheritance is directional.** Taking part in a child means taking part in the parent, and a system that
  realises the child can contribute to following the parent. Neither holds the other way round without
  more evidence.
- **A child can be incomplete.** A child relationship may give only some of the parent's results. The
  planner mustn't treat the answer from one child as the complete answer to following the parent.
- **Every parent's constraints apply.** With several parents, a child's target has to satisfy every
  parent's target. Where Taxi can't say that faithfully, the importer reports it; it doesn't invent a
  concept or bend the hierarchy to fit.

**Planner value:** more realisers for general questions, without every system mapping every level of the
property hierarchy. In FIBO, 634 of 1,113 object properties have a parent. It's useful to hand-written
schemas too, not only to imported ontologies.

### E-07 · Inverse relationships

:status[designed]

`issues owl:inverseOf isIssuedBy` becomes a declared inverse:

```taxi
relationship isIssuedBy
relationship issues inverse of isIssuedBy
```

- A system that realises one is a candidate for the other, read the other way round. A model holding an
  instrument and its issuer could answer both "who issued this instrument?" and "what did this issuer issue?".
  Whether a realisation can actually be executed in reverse (whether there's a way to look up by the other
  end) is for the planner to establish. Declaring an inverse doesn't promise it.
- A narrowing on one relationship says nothing about the other, so none is carried across. OWL doesn't
  entail one either.

**Which concepts take part in an inverse.** A concept takes part in an inverse when it's a target of the
original relationship:

- its declared target,
- a narrowing (`p -> D` makes `D` take part in the inverse),
- the class named in an existential restriction or qualified cardinality on it.

Taking part is inherited through concept inheritance, as usual. The compiler works out the first two from
the schema. The third comes from axioms Taxi preserves but doesn't read ([P-05](#p-05)), so the importer
writes it out: it lists the inverse in the body of the class the restriction names.

This rule is there so a query can follow the inverse. It doesn't assert that every instance of the concept
has the link: `Identifier ⊑ identifies some FinancialInstrument` makes `FinancialInstrument` take part in
`isIdentifiedBy`; it doesn't say every instrument has an identifier. Without it, FIBO's identifier links could only be followed
from the identifier, and `isIdentifiedBy::Isin` from a bond would be rejected.

**Planner value:** FIBO's identifier pattern runs through an inverse pair. Classes restrict `identifies`
(from the identifier to the thing), while an operational query starts from the thing: a bond's ISIN is
reached through `isIdentifiedBy`. Without inverses, half of FIBO's links can only be followed one way.

### E-08 · Cardinality that limits every value

:status[designed]

`owl:FunctionalProperty`, and unqualified `owl:maxCardinality` / `owl:cardinality`, limit every value, so
they set cardinality as now. Qualified cardinality limits only the values of one class, so it's preserved
instead ([P-02](#p-02)).

### E-09 · Closed sets

:status[designed]

`owl:oneOf` becomes an enum, as now.

### P-01 · Existential restrictions

:status[designed]

`C ⊑ ∃p.D` says at least one value is a `D`. Taxi has no way to require that a link exists (C16 in the
spec, by design), and we're not adding one now. The concept takes part ([E-05](#e-05)), and the axiom is
kept on that line:

```taxi
concept Employee inherits OrganizationMember {
   @lang.taxi.formats.rdf.OwlStatement("isPlayedBy some <https://spec.edmcouncil.org/fibo/ontology/FND/AgentsAndPeople/People/Person>")
   isPlayedBy
}
```

See [P-05](#p-05) for the form.

### P-02 · Qualified cardinality

:status[designed]

`C ⊑ =1 p.D` (and `min`/`max` with `owl:onClass`) counts only the values that are `D`. It doesn't say what
the other values are, or how many there are in all, so it doesn't narrow and doesn't set cardinality. It's
preserved the same way as [P-01](#p-01).

`min 0` restrictions are always true in OWL. FIBO uses them to say "may have": they show the class takes part,
and are preserved like any other.

> [!NOTE]
> This reverses a decision made in the review of !694: `owl:qualifiedCardinality 1` with `owl:onClass` is
> read as "exactly one, of that class" today. The import design's examples (`onClass fi:Isin;
> qualifiedCardinality 1`) depend on it and need revisiting.

This can make a traversal a collection where the old reading gave one value, such as a bond's ISIN. The
security master scenario ([M-03](#m-03), [M-04](#m-04)) shows whether that gets in the way of real queries.
If it does, the fix is a profile setting where the person importing states the cardinality, so the
assertion is theirs and not the importer's.

### P-03 · Values

:status[designed]

`C ⊑ p value i` names an individual. It's preserved, and `C` takes part in `p`.

### P-04 · Fillers and targets Taxi can't name

:status[designed]

A filler that's a nested restriction (`isPlayedBy some (isMemberOf only Syndicate)`) or an intersection, and
targets that are an intersection ([E-04](#e-04)), are preserved as written. So are unions of named classes in
a domain ([E-03](#e-03)) or a range ([E-04](#e-04)), since a relationship's ends must be single concepts.

A union from `allValuesFrom` (`C ⊑ ∀p.(D1 or D2)`) narrows to `p -> D1 | D2` if the compiler accepts a union
in a narrowing, and is preserved if it doesn't. That's checked when the importer is updated; it doesn't
justify a language change on its own.

### P-05 · How axioms are preserved

:status[designed]

A repeatable `@OwlStatement` annotation in the importer's `lang.taxi.formats.rdf` package, holding
the axiom in OWL Manchester syntax with full IRIs. Its documentation, shown on hover, says it's something the
ontology says that Taxi doesn't enforce, kept for reference only.

- On a relationship line in a concept body when the axiom is a restriction on that relationship, so it sits
  next to what it qualifies. Otherwise on the concept or relationship declaration.
- A string, so the compiler never resolves or checks it. Taxi doesn't interpret it, by design.
- Orbital can still read it: show it in the schema browser, index it for search, and give it to a model as
  context when mapping.
- Written back out as RDF unchanged.

**Name:** `@OwlStatement`, not `@Axiom`. "Axiom" is OWL's own term: it means little to someone mapping their
systems onto an ontology, and suggests a rule that's enforced. A longer name that says it isn't enforced
(`@UnenforcedOwlStatement`) was turned down: FIBO gets about 2,500 of these, and the extra words would sit on every one,
while what it means only has to be learned once, from the hover text.

**Alternatives considered:**

- **Typed annotations** (`@SomeValuesFrom(Person)`). Rejected: the compiler would resolve the references, which
  is a step towards interpreting them, and anonymous expressions can't be written that way.
- **A sidecar file** next to the package (the import report, or the source ontology). Rejected as the only
  place: Orbital wouldn't see it in the schema. The import report still lists preserved axioms, for review.
- **Keep the source ontology in the package.** Worth doing as well, for deferred constructs
  ([D-01](#d-01) to [D-05](#d-05)) and round-tripping, but not instead.

**Syntax:** OWL Manchester syntax, with full IRIs in angle brackets so the string stands on its own. It's
shorter and easier to read than Turtle. RDF tooling that needs Turtle can still be given the source ontology.

### D-01 · Disjoint classes

:status[designed]

No planner or mapping value today. Left to OWL tooling. Could later drive a validation warning when one model
satisfies two disjoint concepts.

### D-02 · Equivalent class expressions

:status[designed]

An `owl:equivalentClass` to a named class could become a type alias later. To a class expression it's a
definition for a reasoner. Left to OWL tooling. (The importer already reads the intersections inside one for
parents and restrictions.)

### D-03 · Property chains

:status[designed]

Left to OWL tooling for now. Worth revisiting after [E-06](#e-06) and [E-07](#e-07): a chain is a derived
traversal (`hasGrandparent` is `hasParent` twice), which the planner could use.

### D-04 · Property characteristics

:status[designed]

Transitive (4 in FIBO), symmetric (1) and the rest. Left to OWL tooling. Transitivity could matter to the
planner for part-of style links, later.

### D-05 · Individuals

:status[designed]

Named individuals outside an `owl:oneOf` aren't imported, as now. They're data, not schema.

## How we judge the importer

Report counts measure how much OWL gets through. They stay as regression checks, but the measures that
matter are about use:

| Item | Measure | Status |
|---|---|---|
| [M-01](#m-01) | Nothing invented | :status[designed] |
| [M-02](#m-02) | Nothing blocked | :status[designed] |
| [M-03](#m-03) | Can a system be mapped onto it? | :status[designed] |
| [M-04](#m-04) | Can a query get across it? | :status[designed] |

### M-01 · Nothing invented

:status[designed]

Every semantic assertion the importer writes has to be one the ontology makes. That covers concepts,
inheritance, relationships and their ends, narrowings, cardinality, members and enums, not only narrowings
and cardinality. Nothing incorrect is written to make an ontology compile.

A hard check in the FIBO and QUDT tests: every narrowing and cardinality traces back to an `rdfs:range`,
`owl:allValuesFrom`, `owl:FunctionalProperty` or unqualified cardinality, and every other declaration traces
back to a term or axiom in the source, through its `@Iri`.

### M-02 · Nothing blocked

:status[designed]

Every class becomes a concept and every object property a relationship, unless the report gives a reason
that's about the term itself (such as a name clash), never about one of its axioms.

### M-03 · Can a system be mapped onto it?

:status[designed]

Worked scenarios in the importer's tests: hand-written models of operational systems, mapped onto the imported
ontology with `satisfies`, that must compile. To start:

1. **Security master:** a bond with its ISIN, coupon and issuer's LEI, mapped onto FIBO's `Bond`,
   `InternationalSecuritiesIdentificationNumber` and `isIssuedBy`.
2. **Counterparty data:** a legal entity with identifiers and its parent, mapped onto FIBO's legal entity and
   control relationships.
3. **Units:** a measurement with a unit and quantity kind, mapped onto QUDT.

Together they have to show that an enterprise can take an ontology it already has, map its operational
systems onto it, and run meaningful queries, without remodelling the ontology.

### M-04 · Can a query get across it?

:status[designed]

Queries over those scenarios that must compile, with the traversals typed: `find { Bond[] } as { isin,
issuer: isIssuedBy::LegalEntityName }`, and must run in Orbital against stub services. Running them is part
of v1, not a later step. The queries have to cover:

- traversals across systems mapped independently of each other,
- inherited relationships ([E-06](#e-06)),
- inverse relationships ([E-07](#e-07)).

## Order of work

1. :status[implemented] Participation, with optional sources and targets (!702), and projecting a
   relationship's target with `as` (!703).
2. The translation fix ([E-03](#e-03) to [E-05](#e-05), [E-02](#e-02)) with axiom preservation
   ([P-05](#p-05)), and the [M-01](#m-01) / [M-02](#m-02) checks.
3. Relationship inheritance ([E-06](#e-06)) and inverses ([E-07](#e-07)) in the language, then in the importer.
4. The [M-03](#m-03) / [M-04](#m-04) scenarios, growing as each step lands, and running in Orbital as the
   planner work lands.

v1 is done when M-01 to M-04 pass. The scope doesn't grow beyond this unless those tests show a real
operational limitation.

## Decisions

Settled when the note was reviewed on 2026-11-30:

- **Qualified cardinality is preserved, not read as cardinality** ([P-02](#p-02)). If that makes the
  scenarios' queries impractical, a profile setting lets the person importing state the cardinality.
- **No per-class datatypes** ([E-02](#e-02)). One semantic type per datatype property.
- **Relationship inheritance, including several parents** ([E-06](#e-06)). Direction accepted; the detailed
  compiler and planner design is reviewed separately.
- **M-01 covers every assertion the importer writes**, and **M-04 requires running in Orbital** for v1.
- **D-01 to D-04 stay deferred.**
