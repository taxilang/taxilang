---
title: Relationships without a fixed source
description: A proposed change to the ontology spec. A relationship can be declared without a source, and the concepts that take part in it list it in their bodies, the way they list semantic types.
status: implemented
updated: 2026-11-30
tags: [ontology, relationship, concept, rdf]
---

This note proposes a change to [the ontology spec](spec.md) (draft v0.8). It was built in !702, with
projection through `as` added in !703. It comes from importing two large,
published ontologies, FIBO and QUDT, with the RDF importer (ORBI-73). It's written to be reviewed by
someone who knows the spec but not the importer.

> [!NOTE]
> Accepted on 2026-11-25, including optional sources and targets. A spike (!700, now closed) built
> [A-01](#a-01) to [A-06](#a-06) and imported FIBO and QUDT with them. What it found is under
> [Findings](#findings). How the importer reads each OWL restriction is set by
> [what Taxi does with an ontology's semantics](../rdf-import/execute-preserve-defer.md).

## Summary

Today a relationship fixes its source when it's declared: `relationship worksFor: Person -> LegalEntity?`.
Real ontologies don't work that way. Most properties in FIBO and QUDT say nothing about where they start.
Instead, each class that uses a property says so in its own definition. Many unrelated classes use the
same property.

The proposal treats a relationship the way Taxi already treats a semantic type. A relationship names a
role on its own. The concepts that take part in the relationship list it in their bodies, just as they list
the semantic types that belong to them:

```taxi
relationship isIssuedBy -> Issuer[]        // a role: no fixed source

concept FinancialInstrument {
   isIssuedBy                              // financial instruments take part in isIssuedBy
}
concept InsurancePolicy {
   isIssuedBy -> Insurer[]                 // ...and so do insurance policies, narrowing the target
}
```

Concepts keep no structure: they still don't say where data lives. Models still decide that. Existing
schemas don't change: `relationship worksFor: Person -> LegalEntity?` keeps working, as shorthand.

## Problems found

These come from importing all of FIBO's production ontologies (211 RDF/XML files, with the parts of
OMG Commons they import), and the QUDT schema. Both are pinned in the importer's tests.

| Item | Problem | Status |
|---|---|---|
| [P-01](#p-01) | Properties have no domain | :status[open] |
| [P-02](#p-02) | Unrelated classes use the same property | :status[open] |
| [P-03](#p-03) | Properties often have no range either | :status[open] |
| [P-04](#p-04) | Several roles point at the same concept | :status[open] |

### P-01 · Properties have no domain

:status[open]

FIBO and QUDT mostly leave `rdfs:domain` off their object properties. That's a deliberate style: a domain
in OWL is global (anything that has the property is inferred to be an instance of the domain), so
ontology authors avoid them, and say where a property applies with restrictions on each class instead.

The spec's own FIBO-shaped example ([Example C](spec.md)) assumes `relationship hasIssuer: Security -> Issuer?`.
Real FIBO declares the property like this:

```xml
<owl:ObjectProperty rdf:about="&fibo-fnd-rel-rel;isIssuedBy">
   <rdfs:subPropertyOf rdf:resource="&cmns-org;isProvidedBy"/>
   <rdfs:label>is issued by</rdfs:label>
   <!-- no rdfs:domain, no rdfs:range -->
</owl:ObjectProperty>
```

QUDT is the same. `qudt:hasQuantityKind` is the link at the centre of QUDT, from a unit to what it
measures, and it has no domain:

```turtle
qudt:hasQuantityKind a owl:ObjectProperty ;
   rdfs:label "has quantity kind" ;
   rdfs:range qudt:QuantityKind .          # no rdfs:domain
```

The importer follows parent properties and inverses looking for a domain. After that:

| | FIBO | QUDT |
|---|---|---|
| Object properties with no domain | 416 | 79 |
| Restrictions dropped, because the relationship they narrow couldn't be written | 1,822 | 90 |
| Relationships written | 649 | 11 |

A Taxi relationship needs a source concept, so each of these is a property we can't write.
QUDT's schema came out with 11 relationships in all.

### P-02 · Unrelated classes use the same property

:status[open]

The classes that restrict a property often have no parent in common. In OWL that's fine: the property's
domain is effectively `owl:Thing`. In Taxi there's no root concept, and we don't want one ([W-02](#w-02)).

| Property (FIBO and OMG Commons) | Classes whose restrictions use it |
|---|---|
| `comprises` | 103 |
| `isPlayedBy` | 102 |
| `appliesTo` | 92 |
| `identifies` | 68 |
| `isIssuedBy` | 26, including `FinancialInstrument`, `InsurancePolicy`, `LetterOfCredit`, `License`, `Rating` and `IdentityDocument` |

A financial instrument, an insurance policy and a driving licence are all issued by something. They don't
share a parent concept, and inventing one just to hang `isIssuedBy` on would distort the hierarchy.

### P-03 · Properties often have no range either

:status[open]

FIBO has 199 object properties where the importer finds no range. `isIssuedBy` above is one: each class
says what issues it, in its own restriction (an insurance policy is issued by an `Insurer`, a licence by a
`Licensor`, an identity document by a `Government`). A relationship today must declare its target (R2).

### P-04 · Several roles point at the same concept

:status[open]

QUDT's `QuantityKind` links to units through `applicableUnit`, `applicableSIUnit`, `applicableCGSUnit`,
`applicableImperialUnit` and `applicableUSCustomaryUnit`. Every one points at `qudt:Unit`. The role is
carried by the property's name, not by the target's type. Whatever we map a property to has to keep it
named. That rules out unnamed members ([W-05](#w-05)).

## Workarounds considered

| Item | Workaround | Status |
|---|---|---|
| [W-01](#w-01) | Skip the property, report it, and let the profile name a fallback concept | :status[implemented] |
| [W-02](#w-02) | Generate a root concept, `Thing`, as the source | :status[rejected] |
| [W-03](#w-03) | Infer the source: the classes' shared parent, else split | :status[rejected] |
| [W-04](#w-04) | Always split into one relationship per class | :status[rejected] |
| [W-05](#w-05) | Concept members instead of relationships | :status[rejected] |
| [W-06](#w-06) | A sub-concept for each role | :status[rejected] |
| [W-07](#w-07) | Import OWL classes as models | :status[rejected] |

### W-01 · Skip, report, and allow a fallback concept

:status[implemented]

What the importer did first. A property with no domain is reported (`DOMAIN_MISSING`) and not written.
The import profile can name one concept to use as the source instead (`missingDomain`).

**Why it isn't an answer:** it loses most of FIBO's and QUDT's links ([P-01](#p-01)). A single fallback
concept has the problems of [W-02](#w-02): every link would start from it.

### W-02 · A generated root concept

:status[rejected]

The RDF import design proposed generating `concept Thing` as the source of properties with no domain.

**Why it was rejected:** `Thing` isn't a real concept, it's a placeholder. Every concept would inherit every
such relationship: `isIssuedBy` would apply to a currency, and `hasQuantityKind` to a person. Traversals
would type-check where they mean nothing.

### W-03 · Infer the source from the restricting classes

:status[rejected]

Rejected in favour of this proposal; its MR (!699) is closed.

The stopgap now in the importer, on its own MR, and recorded as weakly held. The classes whose restrictions
use the property give the source:

- When they share a parent, the most specific shared parent is the source, and each class's restriction
  narrows the relationship.
- When they share none, the property is split into one relationship per class at the top of each
  inheritance line, named `<property>Of<Class>`, all with the same `@Iri`.
- A missing range is worked out the same way, from the classes the restrictions name.

It recovers most of the links (FIBO's dropped restrictions fall from 1,822 to 314, and its relationships rise from
649 to 1,522). But it has problems that come from the language, not the rule:

- **The source can be too broad.** `qudt:applicableUnit` is used by `PhysicalConstant` and `QuantityKind`,
  whose shared parent is `qudt:Concept`. So it becomes `relationship applicableUnit : Concept -> Unit[]`, and
  every QUDT concept, including `Unit` itself, now has applicable units.
- **The source moves when the ontology changes elsewhere.** If a new class restricts the property, the
  shared parent can move up the hierarchy, or vanish so the property splits. The relationship's signature
  changes, or it's renamed, although the property itself didn't change. That's a breaking change in the
  generated package, caused by an unrelated edit.
- **Ties are broken arbitrarily.** With multiple inheritance, several parents can be equally specific. The
  first in IRI order wins.
- **Splits produce names that only exist because of the importer.** `isIssuedBy` becomes 12 relationships
  (`isIssuedByOfFinancialInstrument`, `isIssuedByOfInsurancePolicy`, `isIssuedByOfLicense`, …), and
  `comprises` becomes 38. The problems with that are under [W-04](#w-04).
- **More "needs a decision" lines.** FIBO's relationship refinement conflicts rise from 195 to 601, and
  relationships sharing an `@Iri` from 7 to 116.

If this proposal is accepted, W-03 is no longer needed.

### W-04 · Always split into one relationship per class

:status[rejected]

Write one relationship for every class whose restrictions use the property: `isIssuedByOfLicense : License -> Licensor[]`.
This is exact, with no over-broad sources. It's also what a Kotlin generator would do: put a field on each class.

**Why it was rejected:**

- **Scale.** `comprises` alone becomes 103 relationships.
- **One property, many relationships.** `@Iri` no longer identifies one relationship. Going back from Taxi to
  RDF means merging them again.
- **Queries can't ask the general question.** "Who issued this?" has to name the variant for the scope's
  type (`isIssuedByOfFinancialInstrument::…`). A query over a mix of instruments and licences can't use one
  traversal.
- **Layering breaks.** A downstream ontology that adds a class using `isIssuedBy` creates a new relationship,
  instead of taking part in the existing one.

The Kotlin comparison shows where the problem lies. A Kotlin class declares the field itself, so declaring
it on many classes costs nothing. In Taxi the relationship is declared once at the top level with a fixed
source, so "on many classes" means many relationships.

### W-05 · Concept members instead of relationships

:status[rejected]

C1 allows a concept member to be a concept: `concept QuantityKind { Unit[] }`.

**Why it was rejected:**

- **Members have no name** (C2: a member type may appear only once). `applicableUnit`, `applicableSIUnit`
  and `applicableImperialUnit` would all be `Unit` ([P-04](#p-04)).
- **Members are requirements.** A model that satisfies `QuantityKind` would have to contain its units (§1.4,
  D2). OWL restrictions don't require anything to be present: C16 rejects that reading for exactly
  this reason.
- **Members are held inside the model.** RDF links refer to things by IRI. A relationship can be resolved
  from another system by the planner (§3.5). A member can't.

Members are still the right mapping where the linked thing is really part of the concept (a quantity
value's number and unit). That stays possible, opt-in through the import profile, alongside the `enums`
and `collapse` options the importer already has.

### W-06 · A sub-concept for each role

:status[rejected]

Keep members, and name the role with a sub-concept: `concept ApplicableSIUnit inherits Unit`.

**Why it was rejected:** a role isn't a kind. A metre isn't a different kind of unit because it's applicable
to length. The role only exists relative to the other end. This would also add a concept for every
property, and fill the concept hierarchy with things that aren't concepts.

### W-07 · Import OWL classes as models

:status[rejected]

Models have named fields, so the roles keep their names.

**Why it was rejected:** models fix structure, and OWL classes don't. An OWL class says what data and links
belong to a thing, not where they live. That's what a concept is. If there's a defined structure, it's a model,
and that belongs to the systems that hold the data, not to the ontology.

## Proposal

Relationships become roles, in the same way semantic types are. A semantic type names a kind of value
without saying what it belongs to: `type MaturityDate inherits Date`. A concept body then says which values
belong to the concept: `concept Loan { MaturityDate? }`. The proposal does the same for links.

| Item | Change | Status |
|---|---|---|
| [A-01](#a-01) | A relationship's source is optional | :status[implemented] |
| [A-02](#a-02) | A concept body can list a relationship it takes part in | :status[implemented] |
| [A-03](#a-03) | Which concepts take part in a relationship | :status[implemented] |
| [A-04](#a-04) | Restrictions apply where a concept takes part | :status[implemented] |
| [A-05](#a-05) | Realisation and traversal follow participation | :status[implemented] |
| [A-06](#a-06) | A relationship's target is optional | :status[implemented] |
| [A-07](#a-07) | A short name that's both a relationship and a type is ambiguous | :status[implemented] |
| [A-08](#a-08) | A qualified relationship name can be narrowed | :status[implemented] |
| [A-09](#a-09) | Following a relationship that has no target | :status[implemented] |

### A-01 · A relationship's source is optional

:status[implemented]

```antlr
relationshipDeclaration
    : typeDoc? annotation* K_Relationship identifier (':' typeReference)? '->' nullableTypeReference relationshipBody?
    ;
```

```taxi
relationship isIssuedBy -> Issuer[]
relationship worksFor: Person -> LegalEntity?       // still valid
```

R1 changes: *if a source is given, it MUST be a concept, with no `?` or `[]`*.

A declared source is shorthand. `relationship worksFor: Person -> LegalEntity?` means the same as declaring
`worksFor` with no source, and listing it in `Person`'s body ([A-02](#a-02)). Existing schemas keep their
meaning.

### A-02 · A concept body can list a relationship it takes part in

:status[implemented]

```antlr
conceptMember
    : typeDoc? annotation* nullableTypeReference                          // data member
    | typeDoc? annotation* identifier ('->' nullableTypeReference)?       // relationship: bare, or with a restriction
    ;
```

The only grammar change is that the `-> target` after a relationship name becomes optional.

- `isIssuedBy` on its own: the concept takes part in `isIssuedBy`, with the relationship's own target and
  cardinality.
- `isIssuedBy -> Insurer[]`: the concept takes part, and narrows the target. That's today's
  restriction (§1.8).

**C16 is reversed.** Today a bare relationship name is an error, so that it can't be read as "a model must
contain this link". The bare name now means "this concept takes part in the relationship". **C17 stays
as it is:** taking part is not a data member, plays no part in satisfaction (§1.4), and is never projected. A
model that satisfies `FinancialInstrument` doesn't have to say who issued it. This keeps OWL's open-world
reading, which is the reason C16 exists.

A bare relationship name in a body is resolved as a relationship before a type. A name that's both is
already an error (R3).

**Telling a link from a data member.** The compiler tells them apart while resolving names, so no marker is
needed. In the spike the grammar didn't change at all: a bare name already parses as a type reference, and
the compiler checks for a relationship first. The rest is for readers: the language server should colour
relationship names differently in concept bodies. `isIssuedBy?` and `isIssuedBy[]` parse, and are rejected
with a message pointing at `-> T?`.

### A-03 · Which concepts take part in a relationship

:status[implemented]

A concept takes part in a relationship when any of these holds:

- it's the relationship's declared source;
- it lists the relationship in its body, bare or with a restriction;
- it inherits from a concept that takes part.

Taking part is inherited, and can't be removed by a sub-concept. OWL is the same: a subclass can't undo
a restriction.

A relationship that no concept takes part in is allowed, but the compiler warns, because nothing can
traverse it.

### A-04 · Restrictions apply where a concept takes part

:status[implemented]

C12 becomes: *the restricted name MUST be a relationship. Restricting it makes the enclosing concept take
part in it.* Today, restricting a relationship whose source isn't the concept or an ancestor of it is an error
(`CONCEPT_RESTRICTION_NOT_APPLICABLE`). That error goes away: the restriction is how the concept says it takes part.

C13, C14 and C15 (narrowing target and cardinality, and conflicts between parents) are unchanged. The
*effective signature* (§1.8) is computed as now, over the restrictions on the concepts a model satisfies.

### A-05 · Realisation and traversal follow participation

:status[implemented]

Where the spec says *the relationship's source*, it now means *a concept that takes part in the relationship*:

- **Realisation (§3.4).** A model that realises a relationship must satisfy a concept that takes part in it.
  `RELATIONSHIP_SOURCE_NOT_SATISFIED` keeps its meaning, and names the concepts that take part.
- **Traversal (§3.5).** A relationship can be traversed from a scope when the scope's declared type takes part
  in it, or satisfies a concept that does. Today the scope must be, or satisfy, the source.

Nothing else in §3.4 to §3.6 changes. `RelationshipTraversal` already carries the effective signature for
the declared scope type.

### A-06 · A relationship's target is optional

:status[implemented]

For properties with no range ([P-03](#p-03)), the target is optional too:

```taxi
relationship isIssuedBy               // no fixed source or target

concept FinancialInstrument { isIssuedBy -> Issuer[] }
concept License             { isIssuedBy -> Licensor[] }
```

A concept can take part in a relationship that has no target, without narrowing it. The spike tried
requiring a target from every concept that takes part (`RELATIONSHIP_TARGET_UNKNOWN`). In FIBO that left
228 classes out of the relationships they use, mostly because the ontology names no single class at the
other end ([F-03](#f-03)). Leaving them out drops what the ontology does say, so the rule is not adopted.
Following such a relationship is [A-09](#a-09).

The alternative, keeping R2 and inferring a target as W-03 did, is rejected: it invents a target the
ontology doesn't state.

### A-07 · A short name that's both a relationship and a type is ambiguous

:status[implemented]

Relationships are looked up before types in a concept body. If an imported type and a relationship share a
short name, the type would lose without a word. Report it as an ambiguous name instead, and let the author
qualify it.

### A-08 · A qualified relationship name can be narrowed

:status[implemented]

`fbc.isIssuedBy` works as a bare listing, but `fbc.isIssuedBy -> Issuer` doesn't parse: the narrowing form
takes an identifier. Use a qualified name there too. Without it, two relationships with the same short name
can only be told apart with an import.

### A-09 · Following a relationship that has no target

:status[implemented]

A relationship with no target can be followed. An absent target means there's no declared constraint on
what's at the other end. It doesn't mean the result is untyped: the type comes from the query.

```taxi
find { Bond[] } as {
   isin : Isin
   issuerName : isIssuedBy::LegalEntityName   // isIssuedBy has no target: allowed, typed by LegalEntityName
   issuer : isIssuedBy                        // rejected: nothing says what this is
}
```

**What the compiler checks.** The scope's declared type takes part in the relationship, as for any traversal
([A-05](#a-05)). Then the traversal has to end in a type:

- If the scope's effective signature has a target, the traversal is typed by it, as now. A requested member
  (`::LegalEntityName`) must be reachable from that target, as now.
- If it has no target, the traversal must name the type it wants (`::LegalEntityName`). The compiler can't
  check that the type is reachable, because nothing declares what's at the other end; finding that out is the
  planner's job.
- Otherwise the compiler rejects it (`RELATIONSHIP_TRAVERSAL_UNTYPED`), saying the relationship has no target
  and asking for the type to fetch.

A traversal can go through more than one relationship (`isIssuedBy::hasAddress::PostalCode`) without naming
the concept in between. Each step after one with no target is checked only for the relationship existing and
having a concept that takes part in it. The last step must still end in a type.

**What the compiler hands the planner.** For each step, `RelationshipTraversal` carries:

- the scope's declared type (the source end),
- the relationship's identity: its qualified name and `@Iri`,
- the target constraint, if the effective signature has one (otherwise none),
- the requested type, on the last step.

**What the planner does.** It finds the typed realisations of the relationship that fit: models that realise
it, where the source end matches the scope and the target end meets the constraint, if there is one. It then
works out whether the requested type can be reached from one of them, and plans the query through it. If no
realisation can reach it, planning fails with a message naming the relationship and the type.

The requested type is a semantic type for now. Asking for a concept or a model at the end of a traversal with
no target is left for later.

## Examples

### QUDT

:::compare
```turtle title="QUDT"
qudt:applicableUnit a owl:ObjectProperty ;
   rdfs:range qudt:Unit .

qudt:PhysicalConstant rdfs:subClassOf qudt:Quantity ,
   [ owl:onProperty qudt:applicableUnit ; owl:allValuesFrom qudt:Unit ] .

qudt:QuantityKind rdfs:subClassOf qudt:AbstractQuantityKind ,
   [ owl:onProperty qudt:applicableUnit ; owl:allValuesFrom qudt:Unit ] .
```

```taxi title="Proposed"
relationship applicableUnit -> Unit[]

concept PhysicalConstant inherits Quantity {
   applicableUnit
}
concept QuantityKind inherits AbstractQuantityKind {
   applicableUnit
}
```
:::

With W-03 today, the same input gives `relationship applicableUnit : Concept -> Unit[]`. That applies to
every QUDT concept, including `Unit`.

### FIBO

:::compare
```taxi title="With W-03 (the importer today)"
relationship isIssuedByOfFinancialInstrument : FinancialInstrument -> Role[]
relationship isIssuedByOfInsurancePolicy : InsurancePolicy -> Role[]
relationship isIssuedByOfLicense : License -> Role[]
// ... 12 relationships in all, each narrowed in its concept's body:
concept InsurancePolicy { isIssuedByOfInsurancePolicy -> Insurer[] }
```

```taxi title="Proposed"
relationship isIssuedBy inherits isProvidedBy   // no range in FIBO, so no target

concept FinancialInstrument {
   @OwlStatement("isIssuedBy some <…/Issuer>")
   isIssuedBy
}
concept InsurancePolicy {
   @OwlStatement("isIssuedBy some <…/Insurer>")
   isIssuedBy
}
// ... one relationship, every class that restricts it taking part
```
:::

FIBO states 32 of its 33 restrictions on `isIssuedBy` with `owl:someValuesFrom` or a qualified cardinality.
Neither says what *every* issuer is, so neither narrows the target ([F-02](#f-02)): each class takes part,
and the axiom is kept with it. A query can ask `isIssuedBy::LegalEntityName` from any of them, which is why
[A-09](#a-09) matters: in FIBO, most relationships a query follows have no target.

### The spec's Example C, unchanged

Example C still compiles, with the same meaning. `relationship hasIssuer: Security -> Issuer?` makes
`Security` take part in `hasIssuer`. `Bond` inherits that, and its `hasIssuer -> BondIssuer` narrows it.

## What changes in the importer

- One relationship per object property, carrying the property's `@Iri`. No inferred sources, no splits,
  and no `<property>Of<Class>` names.
- Each class whose restrictions use a property lists it. It narrows the target (`->`) only for
  `owl:allValuesFrom`; every other restriction kind makes it take part, bare, and the axiom is preserved.
  See E-04, E-05 and P-01 to P-05 in [what Taxi does with an ontology's semantics](../rdf-import/execute-preserve-defer.md).
- A property with a domain keeps writing a declared source, as now.
- `DOMAIN_MISSING` is only reported for a property that no class uses and that has no domain. Such a
  property is still written: no concept takes part in it, and the compiler warns ([A-03](#a-03)).
- Splitting a union in a domain (spec item S-02 in the import design) goes too: each member of the union
  lists the relationship.
- `RANGE_MISSING` goes the same way: a property with no range is written with no target.

The importer's FIBO and QUDT tests would record the before-and-after counts.

## Findings

What the spike found when it imported FIBO and QUDT with [A-01](#a-01) to [A-06](#a-06).

| Item | Finding | Status |
|---|---|---|
| [F-01](#f-01) | The proposal beats W-01 and W-03 on every count that matters | :status[designed] |
| [F-02](#f-02) | Refinement conflicts came from misreading OWL, not from the proposal | :status[designed] |
| [F-03](#f-03) | Classes left out of relationships, by cause | :status[designed] |

### F-01 · Counts

:status[designed]

| | FIBO W-01 | FIBO W-03 | FIBO spike | QUDT W-01 | QUDT W-03 | QUDT spike |
|---|---|---|---|---|---|---|
| Relationships written | 649 | 1,522 | 1,113 | 11 | 79 | 92 |
| Narrowings dropped | 1,822 | 314 | 0 | 90 | 1 | 0 |
| Relationships sharing an `@Iri` | 7 | 116 | 0 | 0 | 2 | 0 |

The compiler change was about 400 lines, with no grammar change needed for [A-02](#a-02).

### F-02 · Refinement conflicts

:status[designed]

The spike reported 369 refinement conflicts in FIBO. The importer read `someValuesFrom`, qualified
cardinality and `min 0` restrictions as narrowings, but they don't say what *every* value is. FIBO's object
property restrictions are 59% `someValuesFrom`, 16% `min 0`, 10% qualified exact, and only 5%
`allValuesFrom`. Reading only `allValuesFrom` and `rdfs:range` as narrowings, 364 of the 369 disappear. The
other 5 are two universal statements naming unrelated classes, which need an intersection Taxi can't name. None
is a genuine contradiction.

Two examples:

- `Employee ⊑ isPlayedBy some Person` and `AuthorizedParty ⊑ isPlayedBy some LegalPerson`. `InternalAuditor`
  inherits both. Read as narrowings they conflict, and the spike removed both narrowings, from `Employee` and
  `AuthorizedParty` as well as `InternalAuditor`. In OWL they're consistent: at least one player of each kind.
- `TaxIdentifier ⊑ isMemberOf exactly 1 TaxIdentificationScheme` and `OrganizationIdentifier ⊑ isMemberOf
  exactly 1 OrganizationIdentificationScheme`. These count only members of each scheme class, so a
  `ValueAddedTaxIdentificationNumber` can be both.

A further 30 came from `cmns:governs`. FIBO declares `transactionEmbodiesEconomicAgreement owl:inverseOf
cmns:governs`, with domain `EconomicTransaction`, which in OWL gives every use of `governs` the range
`EconomicTransaction`. The importer's reading is correct; it's likely a modelling slip in FIBO, and the report
should say where the range came from.

The fix is E-04 and E-05 in [what Taxi does with an ontology's semantics](../rdf-import/execute-preserve-defer.md).

### F-03 · Classes left out

:status[designed]

With the spike's rule that every concept taking part needs a target, 228 FIBO classes were left out of a
relationship they use. None of it came from the missing source:

| Cause | Classes | Kind |
|---|---|---|
| Removed by a refinement conflict ([F-02](#f-02)) | 39 | Importer |
| Filler is a union of named classes | 51 | Importer: a relationship's ends must be single concepts |
| Union, intersection, `oneOf` or enum fillers, other | 3 | Importer |
| Several `someValuesFrom` naming unrelated classes | 36 | Ontology states no single target |
| Filler is a nested restriction | 34 | Taxi can't name it |
| No target type in the ontology at all | 65 | Ontology states no target |

With [A-06](#a-06) as now decided, none of these are left out: they take part, and what the ontology says
about the target is preserved.

## Open questions

- **Relationship hierarchy.** Designed in E-06 of [what Taxi does with an ontology's semantics](../rdf-import/execute-preserve-defer.md):
  taking part in a child relationship means taking part in its parent.
- **Two ways to write the source.** Keeping `name: Source -> Target` as shorthand means there are two
  ways to say the same thing. Recommendation: keep it. It's shorter for the common hand-written case,
  and every existing schema uses it.
- **Phase 2 inference (§7).** Inferred realisation looks for *the* relationship between a source and a target.
  With several concepts taking part, that lookup checks each of them.
