---
title: Relationships without a fixed source
description: A proposed change to the ontology spec. A relationship can be declared without a source, and the concepts that take part in it list it in their bodies, the way they list semantic types.
status: proposed
updated: 2026-11-24
tags: [ontology, relationship, concept, rdf]
---

This note proposes a change to [the ontology spec](spec.md) (draft v0.8). It comes from importing two large,
published ontologies, FIBO and QUDT, with the RDF importer (ORBI-73). It's written to be reviewed by
someone who knows the spec but not the importer.

> [!NOTE]
> Nothing here is implemented. The importer has a stopgap ([W-03](#w-03)) on a separate MR, which this
> proposal would replace.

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
| [W-03](#w-03) | Infer the source: the classes' shared parent, else split | :status[proposed] |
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

:status[proposed]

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
| [A-01](#a-01) | A relationship's source is optional | :status[proposed] |
| [A-02](#a-02) | A concept body can list a relationship it takes part in | :status[proposed] |
| [A-03](#a-03) | Which concepts take part in a relationship | :status[proposed] |
| [A-04](#a-04) | Restrictions apply where a concept takes part | :status[proposed] |
| [A-05](#a-05) | Realisation and traversal follow participation | :status[proposed] |
| [A-06](#a-06) | A relationship's target is optional | :status[open] |

### A-01 · A relationship's source is optional

:status[proposed]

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

:status[proposed]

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

### A-03 · Which concepts take part in a relationship

:status[proposed]

A concept takes part in a relationship when any of these holds:

- it's the relationship's declared source;
- it lists the relationship in its body, bare or with a restriction;
- it inherits from a concept that takes part.

Taking part is inherited, and can't be removed by a sub-concept. OWL is the same: a subclass can't undo
a restriction.

A relationship that no concept takes part in is allowed, but the compiler warns, because nothing can
traverse it.

### A-04 · Restrictions apply where a concept takes part

:status[proposed]

C12 becomes: *the restricted name MUST be a relationship. Restricting it makes the enclosing concept take
part in it.* Today, restricting a relationship whose source isn't the concept or an ancestor of it is an error
(`CONCEPT_RESTRICTION_NOT_APPLICABLE`). That error goes away: the restriction is how the concept says it takes part.

C13, C14 and C15 (narrowing target and cardinality, and conflicts between parents) are unchanged. The
*effective signature* (§1.8) is computed as now, over the restrictions on the concepts a model satisfies.

### A-05 · Realisation and traversal follow participation

:status[proposed]

Where the spec says *the relationship's source*, it now means *a concept that takes part in the relationship*:

- **Realisation (§3.4).** A model that realises a relationship must satisfy a concept that takes part in it.
  `RELATIONSHIP_SOURCE_NOT_SATISFIED` keeps its meaning, and names the concepts that take part.
- **Traversal (§3.5).** A relationship can be traversed from a scope when the scope's declared type takes part
  in it, or satisfies a concept that does. Today the scope must be, or satisfy, the source.

Nothing else in §3.4 to §3.6 changes. `RelationshipTraversal` already carries the effective signature for
the declared scope type.

### A-06 · A relationship's target is optional

:status[open]

For properties with no range ([P-03](#p-03)), the target could be optional too:

```taxi
relationship isIssuedBy               // no fixed source or target

concept FinancialInstrument { isIssuedBy -> Issuer[] }
concept License             { isIssuedBy -> Licensor[] }
```

The rule would be: *every concept that takes part in a relationship with no target MUST name a target, by
restricting it or by inheriting a restriction*. A bare listing of a relationship with no target is an error
(`RELATIONSHIP_TARGET_UNKNOWN`). Traversal is always typed by the scope's effective target, so the static
type of `isIssuedBy::…` is always known.

**Candidate:** accept it, so the importer never has to invent a target. The alternative is to keep R2 and
let the importer infer a target as W-03 does: the most specific class shared by the restrictions' targets,
which for `isIssuedBy` is the very general `omg.commons.Role`.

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
relationship isIssuedBy -> Role[]

concept FinancialInstrument { isIssuedBy -> Issuer[] }
concept InsurancePolicy     { isIssuedBy -> Insurer[] }
concept License             { isIssuedBy -> Licensor[] }
// ... one relationship, 26 concepts taking part
```
:::

A query can then ask `isIssuedBy::LegalEntityName` from any of them.

### The spec's Example C, unchanged

Example C still compiles, with the same meaning. `relationship hasIssuer: Security -> Issuer?` makes
`Security` take part in `hasIssuer`. `Bond` inherits that, and its `hasIssuer -> BondIssuer` narrows it.

## What changes in the importer

- One relationship per object property, carrying the property's `@Iri`. No inferred sources, no splits,
  and no `<property>Of<Class>` names.
- Each class whose restrictions use a property lists it: bare when the restriction says no more than the
  relationship, and with `->` when it narrows.
- A property with a domain keeps writing a declared source, as now.
- `DOMAIN_MISSING` is only reported for a property that no class uses and that has no domain. Such a
  property is still written: no concept takes part in it, and the compiler warns ([A-03](#a-03)).
- Splitting a union in a domain (spec item S-02 in the import design) goes too: each member of the union
  lists the relationship.
- If [A-06](#a-06) is accepted, `RANGE_MISSING` goes the same way.

The importer's FIBO and QUDT tests would record the before-and-after counts.

## Open questions

- **[A-06](#a-06):** is a relationship's target optional too?
- **Relationship hierarchy.** `isIssuedBy` is a sub-property of `isProvidedBy`, and relationship hierarchy is
  deferred (§7). Should taking part in a child relationship mean taking part in its parent? This proposal
  doesn't depend on the answer, but the two should be designed together.
- **Two ways to write the source.** Keeping `name: Source -> Target` as shorthand means there are two
  ways to say the same thing. Recommendation: keep it. It's shorter for the common hand-written case,
  and every existing schema uses it.
- **Phase 2 inference (§7).** Inferred realisation looks for *the* relationship between a source and a target.
  With several concepts taking part, that lookup checks each of them.
