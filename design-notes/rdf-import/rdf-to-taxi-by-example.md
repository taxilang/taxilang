---
title: RDF to Taxi by Example
description: A worked specification for bringing an existing OWL/RDF ontology into Taxi, binding real systems to it, and sending live data back as RDF.
status: proposed
updated: 2026-11-30
tags: [rdf, import, taxi]
---

The ontology stays the source of truth and its owners change nothing. Each example shows a piece of ontology as its authors would write it, the Taxi the importer should produce from it, and the rules that connect the two. The examples start with one class and build up.

> [!IMPORTANT]
> **Nothing on this page is implemented.** There is no importer yet. Every example is written so it can be lifted into a test: the left pane is the fixture, the right pane is the expected output, and the spec ID is the test name.
>
> Taxi syntax for `concept`, `relationship` and `@Iri` follows the September design specs. Where the compiler as built differs, the compiler wins: change the syntax here and keep the mapping.

> [!NOTE] Updated 2026-11-30
> [V-04](#v-04), [L-02](#l-02), [L-03](#l-03), [S-02](#s-02) and the examples that use `owl:someValuesFrom` or a
> qualified count now follow [what Taxi does with an ontology's semantics](execute-preserve-defer.md). Each object
> property is one relationship that concepts take part in, only `rdfs:range` and `owl:allValuesFrom` narrow a target,
> and anything a restriction says that Taxi can't act on is kept as an `@OwlStatement`.

- :status[designed] Settled in earlier design sessions. The page restates it as an example.
- :status[proposed] New on this page. A reasonable rule that still needs a decision.
- :status[open] No agreed answer. The example shows the question and one candidate.
- :status[deferred] Deliberately not converted in the first version. Dropped and counted.

### Setup · The running example

Acme has a financial instruments ontology at `https://ontology.acme.example/fi/`. Every Turtle example assumes the prefixes on the left. Every Taxi example assumes the generated namespace on the right, which the profile maps from the ontology's namespace IRI ([N-03](#n-03)).

:::compare
```turtle title="Assumed in · Turtle"
@prefix fi:   <https://ontology.acme.example/fi/> .
@prefix owl:  <http://www.w3.org/2002/07/owl#> .
@prefix rdf:  <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
@prefix skos: <http://www.w3.org/2004/02/skos/core#> .
@prefix xsd:  <http://www.w3.org/2001/XMLSchema#> .
```

```taxi title="Assumed out · Taxi"
// generated package: acme/ontology-fi
// never edited by hand, regenerated in CI
namespace acme.fi
```
:::

## Coverage at a glance

What each OWL construct becomes, and how firm that answer is.

| Spec | In the ontology | In Taxi | Status |
|---|---|---|---|
| [C-01](#c-01) | `owl:Class` | `concept` with `@Iri` | :status[designed] |
| [C-02](#c-02) | Labels and definitions | Type docs | :status[designed] |
| [C-03](#c-03) | `rdfs:subClassOf` a named class | `inherits`, several allowed | :status[designed] |
| [C-04](#c-04) | `owl:Ontology`, `owl:imports` | Package and dependencies | :status[designed] |
| [V-01](#v-01) | `owl:DatatypeProperty` | Semantic type | :status[proposed] |
| [V-02](#v-02) | Restriction on a datatype property | Concept member with cardinality | :status[designed] |
| [V-03](#v-03) | `rdfs:subPropertyOf` between datatype properties | Type inheritance | :status[designed] |
| [V-04](#v-04) | One generic property shared by unrelated classes | One semantic type, listed by each class | :status[designed] |
| [V-05](#v-05) | A class that only wraps a value | Semantic type, by profile pin | :status[designed] |
| [L-01](#l-01) | `owl:ObjectProperty` | `relationship` | :status[designed] |
| [L-02](#l-02) | Property with no domain | Relationship with no source, that concepts take part in | :status[designed] |
| [L-03](#l-03) | A restriction on a subclass | The concept takes part; `allValuesFrom` narrows; the rest is kept as `@OwlStatement` | :status[designed] |
| [L-04](#l-04) | `rdfs:subPropertyOf` between object properties | Flat today, hierarchy wanted | :status[open] |
| [L-05](#l-05) | `owl:inverseOf` | Two independent relationships | :status[deferred] |
| [S-01](#s-01) | Named individuals of a closed class | `enum`, by profile pin | :status[designed] |
| [S-02](#s-02) | `owl:unionOf` in a domain or range | No source or target, kept as `@OwlStatement` | :status[designed] |
| [S-03](#s-03) | Disjointness, defined classes, chains, `sameAs` | Nothing, counted in the report | :status[deferred] |
| [N-01](#n-01) | IRI local names and labels | Taxi names | :status[proposed] |
| [N-05](#n-05) | A new ontology release | Stable names, flagged breaks | :status[proposed] |
| [B-01](#b-01) | (none: this is the part the ontology lacks) | Models and services that satisfy concepts | :status[designed] |
| [R-02](#r-02) | Instance data in their terms | TaxiQL results as JSON-LD | :status[proposed] |

## Part 1: Classes become concepts

The simplest thing an ontology says is that a kind of thing exists. This part covers the kind, its description, its parents and the file it lives in.

### C-01 · A class becomes a concept

:status[designed]

One named class in, one concept out. The concept carries the class's full IRI, so the Taxi name is only a local alias and the ontology's identifier remains the identity.

:::compare
```turtle title="In · Turtle"
fi:Bond a owl:Class .
```

```taxi title="Expected out · Taxi"
@Iri("https://ontology.acme.example/fi/Bond")
concept Bond
```
:::

#### Rules

1. Every `owl:Class` or `rdfs:Class` that has an IRI produces exactly one concept.
2. The concept's name is derived from the IRI ([N-01](#n-01)). Its `@Iri` is the full IRI, never a prefixed form.
3. Anonymous classes (the square-bracket blocks in Turtle) never produce a declaration of their own. They only contribute lines to a named concept.
4. `@Iri` is inert. Removing every `@Iri` from the output must not change how it compiles or how queries are planned.

### C-02 · Labels and definitions become docs

:status[designed]

Much of a mature ontology's value is its curated wording. It has to survive the trip, because it is what developers see on hover and what an agent reads when choosing a term.

:::compare
```turtle title="In · Turtle"
fi:Bond a owl:Class ;
    rdfs:label "bond"@en ;
    skos:definition "A tradable debt instrument issued by a legal entity."@en ;
    skos:altLabel "fixed income security"@en ;
    rdfs:label "obligation"@fr .
```

```taxi title="Expected out · Taxi"
[[
bond

A tradable debt instrument issued by a legal entity.

Also known as: fixed income security
]]
@Iri("https://ontology.acme.example/fi/Bond")
concept Bond
```
:::

#### Rules

1. The doc block is, in order: `rdfs:label`, a blank line, `skos:definition` (or `rdfs:comment` if there is none), then alternative labels on one line.
2. The profile names one language, defaulting to `en`. Text in other languages is left out. Untagged text counts as the chosen language.
3. The profile may list further annotation properties to include, such as an ontology's own explanatory-note property. Anything not listed is ignored without a report line.
4. The same rule applies to every declaration kind on this page, including enum constants.

### C-03 · Subclasses become inheritance

:status[designed]

The class hierarchy is the bulk of most ontologies and it maps directly. A class may have several parents, and so may a concept.

:::compare
```turtle title="In · Turtle"
fi:FinancialInstrument a owl:Class .

fi:DebtInstrument a owl:Class ;
    rdfs:subClassOf fi:FinancialInstrument .

fi:Bond a owl:Class ;
    rdfs:subClassOf fi:DebtInstrument .

fi:ConvertibleBond a owl:Class ;
    rdfs:subClassOf fi:Bond , fi:EquityLinkedInstrument .
```

```taxi title="Expected out · Taxi"
@Iri("http://www.w3.org/2002/07/owl#Thing")
concept Thing

@Iri("https://ontology.acme.example/fi/FinancialInstrument")
concept FinancialInstrument inherits Thing

@Iri("https://ontology.acme.example/fi/DebtInstrument")
concept DebtInstrument inherits FinancialInstrument

@Iri("https://ontology.acme.example/fi/Bond")
concept Bond inherits DebtInstrument

@Iri("https://ontology.acme.example/fi/ConvertibleBond")
concept ConvertibleBond inherits Bond, EquityLinkedInstrument
```
:::

#### Rules

1. `rdfs:subClassOf` pointing at a named class becomes `inherits`. Several named parents become a comma-separated list, in IRI order so output is deterministic.
2. `rdfs:subClassOf` pointing at an anonymous restriction is not inheritance. It adds a member or a narrowing line ([V-02](#v-02), [L-03](#l-03)).
3. A class with no named parent inherits a generated root, `Thing`, which carries the IRI of `owl:Thing`. The root is emitted once, in a shared package.
4. A parent that is referenced but never declared (here `EquityLinkedInstrument`) is still emitted as an empty concept and listed in the report.

#### Reported

`UNDECLARED_TERM` for each class referenced but not declared in the loaded files.

### C-04 · An ontology becomes a package

:status[designed]

Ontologies are split into modules that import each other. Taxi packages already have versioned, transitive dependencies, so the module graph maps onto the package graph.

:::compare
```turtle title="In · Turtle"
<https://ontology.acme.example/fi/> a owl:Ontology ;
    rdfs:label "Acme financial instruments"@en ;
    owl:versionInfo "2026.3" ;
    owl:imports <https://ontology.acme.example/party/> .
```

```conf title="Expected out · taxi.conf"
name: "acme/ontology-fi"
version: 2026.3.0
sourceRoot: src/
dependencies: {
   "acme/ontology-party": "2026.3.0"
}
```
:::

#### Rules

1. One namespace IRI becomes one Taxi namespace. The profile holds the mapping, for example `https://ontology.acme.example/fi/` to `acme.fi`.
2. Nothing is written in Taxi's root namespace. A term whose namespace IRI the profile does not map goes in `<base>.<vocabulary>`:
   - `base` is the last part of the name of the package the term is written into (`taxonomies/qudt` gives `qudt`). Setting the profile's `defaultNamespace` uses one base for every such term instead.
   - `vocabulary` is the prefix the source files declare for the namespace IRI (`@prefix dcterms:`), the first one if they declare several. With no prefix, it is the last part of the namespace IRI.
   - Each part is lower case, without characters a name cannot have, and with `_` added if it is a Taxi keyword (`external_`). When two namespace IRIs would get the same namespace, the second one named is numbered (`dcterms2`).
   - The report lists each one as `NAMESPACE_DERIVED`, with where its base came from, so it can be mapped in the profile instead. The lock file records each term's full name, so terms keep their namespace on later imports.

   So with `qudt` as the base, `dcterms:description` becomes `qudt.dcterms.Description`. A term in the root namespace would be referred to by its short name, which becomes ambiguous as soon as another package declares the same short name.
3. The profile groups ontology modules into packages. The default is one package per `owl:Ontology`. Very modular ontologies should be grouped by domain, because one package per module can mean hundreds of packages.
4. `owl:imports` that crosses a package boundary becomes a dependency. Inside a package it becomes an ordinary Taxi import.
5. IRIs are unversioned. The package version changes with each ontology release and the term IRIs do not.
6. :status[proposed] The package version comes from `owl:versionInfo` when it can be read as a version number, and from the profile otherwise.

## Part 2: Values become semantic types

This is the part that matters most. RDF puts meaning on the property that points at a value. Taxi puts meaning on the value's type. Every field in a real system is bound to the ontology through one of these types, so without this part there is nothing to bind with.

### V-01 · A datatype property becomes a semantic type

:status[proposed]

A datatype property says "this is the ISIN of something". A semantic type says "this value is an ISIN". They carry the same meaning, so the property's IRI becomes the type's IRI.

:::compare
```turtle title="In · Turtle"
fi:hasIsin a owl:DatatypeProperty ;
    rdfs:label "has ISIN"@en ;
    rdfs:range xsd:string .

fi:hasMaturityDate a owl:DatatypeProperty ;
    rdfs:range xsd:date .

fi:hasCouponRate a owl:DatatypeProperty ;
    rdfs:range xsd:decimal .
```

```taxi title="Expected out · Taxi"
[[ has ISIN ]]
@Iri("https://ontology.acme.example/fi/hasIsin")
type Isin inherits String

@Iri("https://ontology.acme.example/fi/hasMaturityDate")
type MaturityDate inherits Date

@Iri("https://ontology.acme.example/fi/hasCouponRate")
type CouponRate inherits Decimal
```
:::

#### Rules

1. Every `owl:DatatypeProperty` produces one semantic type, unless [V-05](#v-05) removes it.
2. The name drops a leading `has` and is capitalised ([N-01](#n-01)).
3. The base type comes from `rdfs:range` using the table below.
4. A property with no range, or a range not in the table, inherits `String` and is reported.

| XSD range | Taxi base type |
|---|---|
| `xsd:string`, `xsd:anyURI` | `String` |
| `xsd:decimal` | `Decimal` |
| `xsd:integer` | `Int` |
| `xsd:boolean` | `Boolean` |
| `xsd:date` | `Date` |
| `xsd:dateTime` | `Instant` |

#### Reported

`RANGE_MISSING` and `RANGE_UNMAPPED`, each with the property IRI.

### V-02 · Restrictions make values members of a concept

:status[designed]

Mature ontologies keep properties general and say which class uses them by putting a restriction on the class. Each restriction on a datatype property becomes a member of the concept, and the cardinality axiom decides whether it is required, optional or repeated.

:::compare
```turtle title="In · Turtle"
fi:Bond rdfs:subClassOf fi:DebtInstrument ,
    [ a owl:Restriction ;
      owl:onProperty fi:hasIsin ;
      owl:cardinality "1"^^xsd:nonNegativeInteger ] ,
    [ a owl:Restriction ;
      owl:onProperty fi:hasMaturityDate ;
      owl:maxCardinality "1"^^xsd:nonNegativeInteger ] ,
    [ a owl:Restriction ;
      owl:onProperty fi:hasCallDate ;
      owl:someValuesFrom xsd:date ] .
```

```taxi title="Expected out · Taxi"
@Iri("https://ontology.acme.example/fi/Bond")
concept Bond inherits DebtInstrument {
   Isin
   MaturityDate?
   @OwlStatement("<https://ontology.acme.example/fi/hasCallDate> some <http://www.w3.org/2001/XMLSchema#date>")
   CallDate[]
}
```
:::

| What the ontology states | Member | Status |
|---|---|---|
| Exactly one (`owl:cardinality 1`, or min 1 with max 1) | `Isin` | :status[designed] |
| At most one (`owl:maxCardinality 1`) | `Isin?` | :status[designed] |
| At least one (`owl:minCardinality 1`) | `Isin[]` | :status[designed] |
| `owl:someValuesFrom`, or a qualified count on a class other than the range | No cardinality of its own; the restriction is kept as `@OwlStatement` | :status[designed] |
| The property is an `owl:FunctionalProperty` | `Isin?` | :status[proposed] |
| Only `rdfs:domain`, no cardinality anywhere | `Isin[]` | :status[open] |
| Any other number ("exactly 2", "at least 3") | `Isin[]`, reported | :status[designed] |

#### Rules

1. Members are emitted in IRI order of their source property.
2. A member stated on a parent concept is not repeated on its children, unless the child narrows its cardinality or has an `@OwlStatement` to keep on it.
3. Several restrictions on the same property within one class are combined before the table is applied.
4. `rdfs:domain` on a datatype property adds the member to the domain class, as if a restriction had been written there.

#### Reported

`CARDINALITY_ROUNDED` when a number other than 0 or 1 was reduced to `[]`.

### V-03 · Sub-properties of values become type inheritance

:status[designed]

The ontology says every ISIN is also an instrument identifier. Taxi already expresses that with type inheritance, so nothing new is needed. A query asking for an `InstrumentIdentifier` can be answered by a system that only knows about `Isin`.

:::compare
```turtle title="In · Turtle"
fi:hasInstrumentIdentifier a owl:DatatypeProperty ;
    rdfs:range xsd:string .

fi:hasIsin a owl:DatatypeProperty ;
    rdfs:subPropertyOf fi:hasInstrumentIdentifier .

fi:hasCusip a owl:DatatypeProperty ;
    rdfs:subPropertyOf fi:hasInstrumentIdentifier .
```

```taxi title="Expected out · Taxi"
@Iri("https://ontology.acme.example/fi/hasInstrumentIdentifier")
type InstrumentIdentifier inherits String

@Iri("https://ontology.acme.example/fi/hasIsin")
type Isin inherits InstrumentIdentifier

@Iri("https://ontology.acme.example/fi/hasCusip")
type Cusip inherits InstrumentIdentifier
```
:::

#### Rules

1. A datatype property with a parent property inherits from the parent's type and not from a primitive.
2. The range is inherited. A sub-property that restates a different range is reported and the parent's range wins.
3. A datatype property with two parent properties inherits from the first in IRI order, and the second is reported.

#### Reported

`RANGE_CONFLICT`, `MULTIPLE_SUPER_PROPERTIES`.

### V-04 · A generic property is one type, shared by every class that uses it

:status[designed]

Some properties are deliberately vague. `hasName` is used for people and for companies. Each datatype property becomes
exactly one semantic type, and every class that uses it lists that type.

:::compare
```turtle title="In · Turtle"
fi:hasName a owl:DatatypeProperty ;
    rdfs:range xsd:string .

fi:Person rdfs:subClassOf
    [ a owl:Restriction ;
      owl:onProperty fi:hasName ;
      owl:cardinality "1"^^xsd:nonNegativeInteger ] .

fi:LegalEntity rdfs:subClassOf
    [ a owl:Restriction ;
      owl:onProperty fi:hasName ;
      owl:cardinality "1"^^xsd:nonNegativeInteger ] .
```

```taxi title="Expected out · Taxi"
@Iri("https://ontology.acme.example/fi/hasName")
type Name inherits String

@Iri("https://ontology.acme.example/fi/Person")
concept Person {
   Name
}

@Iri("https://ontology.acme.example/fi/LegalEntity")
concept LegalEntity {
   Name
}
```
:::

#### Rules

1. One semantic type per datatype property, however many classes use it.
2. A model that needs a narrower type, such as a person's name as distinct from a company's, declares its own subtype.

:status[rejected] The first version made a `@Synthesised` subtype per class (`PersonName`, `LegalEntityName`). Those
types asserted something the ontology doesn't say, in the same way as splitting a relationship per class, so they went
when relationships became something concepts take part in.

### V-05 · Classes that only wrap a value collapse into types

:status[designed]

Heavier ontologies, FIBO among them, model an identifier as a thing in its own right: a bond is linked to an identifier object, and that object holds the text. An estate uses either this style or the one in V-01, not both. Imported literally it gives a useless `Tag` type and an empty concept. Collapsing the wrapper class turns the ontology's identifier hierarchy into a Taxi type hierarchy.

:::compare
```turtle title="In · Turtle"
fi:hasTag a owl:DatatypeProperty ;
    rdfs:range xsd:string .

fi:Identifier a owl:Class ;
    rdfs:subClassOf
        [ a owl:Restriction ;
          owl:onProperty fi:hasTag ;
          owl:cardinality "1"^^xsd:nonNegativeInteger ] .

fi:Isin a owl:Class ; rdfs:subClassOf fi:Identifier .
fi:Lei  a owl:Class ; rdfs:subClassOf fi:Identifier .

fi:isIdentifiedBy a owl:ObjectProperty ;
    rdfs:range fi:Identifier .

fi:Bond rdfs:subClassOf
    [ a owl:Restriction ;
      owl:onProperty fi:isIdentifiedBy ;
      owl:onClass fi:Isin ;
      owl:qualifiedCardinality "1"^^xsd:nonNegativeInteger ] .
```

```taxi title="Expected out · Taxi"
@Iri("https://ontology.acme.example/fi/Identifier")
type Identifier inherits String

@Iri("https://ontology.acme.example/fi/Isin")
type Isin inherits Identifier

@Iri("https://ontology.acme.example/fi/Lei")
type Lei inherits Identifier

@Iri("https://ontology.acme.example/fi/Bond")
concept Bond inherits DebtInstrument {
   @OwlStatement("<https://ontology.acme.example/fi/isIdentifiedBy> exactly 1 <https://ontology.acme.example/fi/Isin>")
   Identifier[]
}

// nothing is emitted for fi:hasTag or fi:isIdentifiedBy
```
:::

#### Rules

1. The profile lists the classes to collapse. The first version uses that explicit list and no heuristic.
2. A collapsed class becomes a semantic type whose base comes from the range of its one value-carrying property. Its `@Iri` is the class IRI.
3. Every subclass of a collapsed class collapses too, and inherits from its parent's type.
4. An object property whose range has collapsed is no longer a link between two things. A restriction on it becomes a member, using the table in [V-02](#v-02). The member's type is the property's range, or the collapsed class an `owl:allValuesFrom` names.
5. A qualified count only counts values of its class. `owl:onClass fi:Isin ; owl:qualifiedCardinality 1` says a bond has exactly one identifier that is an ISIN, not that its only identifier is an ISIN, so the member is `Identifier[]` and the restriction is kept as `@OwlStatement`. This reverses the reading agreed in the review of !694.
6. The value-carrying property and the linking property produce no declarations.

#### Reported

`COLLAPSED` counts per pinned class, and `COLLAPSE_CANDIDATE` for unpinned classes that have the same shape, so the pin list can grow from evidence.

## Part 3: Links become relationships

Object properties connect one thing to another. They keep their names exactly as the ontology wrote them, and they are where most of the unfinished design sits.

### L-01 · An object property becomes a relationship

:status[designed]

Each object property is one relationship, carrying its `@Iri`. A property with a domain and a range is a named edge from one concept to another.

:::compare
```turtle title="In · Turtle"
fi:hasIssuer a owl:ObjectProperty , owl:FunctionalProperty ;
    rdfs:label "has issuer"@en ;
    rdfs:domain fi:FinancialInstrument ;
    rdfs:range  fi:LegalEntity .
```

```taxi title="Expected out · Taxi"
[[ has issuer ]]
@Iri("https://ontology.acme.example/fi/hasIssuer")
relationship hasIssuer: FinancialInstrument -> LegalEntity?
```
:::

#### Rules

1. Every `owl:ObjectProperty` produces one relationship, unless its range collapsed ([V-05](#v-05)) or became an enum ([S-01](#s-01)).
2. The name is the IRI's local name, unchanged. Prefixes such as `has` and `is` are kept, because the name reads as a verb.
3. A single named domain is the source, and a single named range the target. Without one, the relationship has no source, or no target ([L-02](#l-02), [S-02](#s-02)).
4. The target's cardinality follows the same table as [V-02](#v-02). Here the property is functional, so the target is optional and single.

### L-02 · A property with no domain has no source

:status[designed]

General-purpose properties are often left without a domain so they can apply to anything. The relationship has no
source, and the classes whose restrictions use the property take part in it ([L-03](#l-03)). A property with no range
has no target.

:::compare
```turtle title="In · Turtle"
fi:hasParty a owl:ObjectProperty ;
    skos:definition "Relates an agreement or instrument to any entity that plays a role in it."@en ;
    rdfs:range fi:LegalEntity .
```

```taxi title="Expected out · Taxi"
[[ Relates an agreement or instrument to any entity that plays a role in it. ]]
@Iri("https://ontology.acme.example/fi/hasParty")
relationship hasParty -> LegalEntity[]
```
:::

#### Rules

1. A missing domain gives a relationship with no source. A missing range gives one with no target. `owl:Thing` counts as missing.
2. A property with several `rdfs:domain` statements means the intersection in OWL. The importer uses the first in IRI order and reports the rest.
3. Classes that use the property through a restriction take part in it ([L-03](#l-03)).
4. :status[rejected] The first version gave such properties a `Thing` root as their source, and then left them out. A
   generated root would make every concept take part in every such relationship.

#### Reported

`DOMAIN_MISSING`, only for a property that has no domain and that no class uses. It's still written, and the compiler
warns that nothing takes part in it. `MULTIPLE_DOMAINS`.

### L-03 · A class's restrictions make it take part, and `allValuesFrom` narrows

:status[designed]

The ontology declares `hasIssuer` once with a broad target, then says that for bonds the issuer must be a bond issuer.
Taxi expresses this as a line in the concept body that narrows the relationship. Other restrictions say less: a bond
has at least one guarantor that is a bank says nothing about what every guarantor is.

:::compare
```turtle title="In · Turtle"
fi:BondIssuer a owl:Class ;
    rdfs:subClassOf fi:LegalEntity .

fi:Bond rdfs:subClassOf fi:DebtInstrument ,
    [ a owl:Restriction ;
      owl:onProperty fi:hasIssuer ;
      owl:allValuesFrom fi:BondIssuer ] ,
    [ a owl:Restriction ;
      owl:onProperty fi:hasGuarantor ;
      owl:someValuesFrom fi:Bank ] .
```

```taxi title="Expected out · Taxi"
@Iri("https://ontology.acme.example/fi/BondIssuer")
concept BondIssuer inherits LegalEntity {}

@Iri("https://ontology.acme.example/fi/Bond")
concept Bond inherits DebtInstrument {
   hasIssuer -> BondIssuer?
   @OwlStatement("<https://ontology.acme.example/fi/hasGuarantor> some <https://ontology.acme.example/fi/Bank>")
   hasGuarantor
}
```
:::

#### Rules

1. Any restriction on a property, of any kind, makes the class take part in the relationship. It lists it on its own (`hasGuarantor`), unless it narrows it.
2. Only `owl:allValuesFrom` narrows the target (`hasIssuer -> BondIssuer`), and only an unqualified count, or `owl:FunctionalProperty`, narrows the cardinality ([V-02](#v-02)).
3. Everything else a restriction says is kept as `@OwlStatement`, in OWL Manchester syntax with full IRIs: `owl:someValuesFrom`, qualified counts (including `min 0`), `owl:hasValue`, and nested restrictions, unions or intersections in the filler.
4. The new target must be the current target or a descendant of it. A union in `owl:allValuesFrom` can't be a narrowing, as the compiler only accepts a concept there.
5. When an `owl:allValuesFrom` names a class unrelated to the target the class already has, or two parents narrow to unrelated classes, the narrowings that conflict are kept as `@OwlStatement`, and the class keeps the target it would otherwise have.
6. :status[rejected] The first version read `owl:someValuesFrom` and qualified counts as narrowings. That said things the ontology doesn't.

#### Reported

`RELATIONSHIP_PARTICIPATION`, `OWL_STATEMENT_PRESERVED`, `RESTRICTION_REDUNDANT`, and `RELATIONSHIP_REFINEMENT_CONFLICT` for the conflicts in rule 5.

### L-04 · Sub-properties of links have nowhere to go yet

:status[open]

The ontology says every issuer is also a party. A query for all parties to a bond should therefore find its issuer and its guarantor. Taxi relationships have no hierarchy today, so the import flattens it and that query finds nothing.

:::compare
```turtle title="In · Turtle"
fi:hasParty a owl:ObjectProperty ;
    rdfs:range fi:LegalEntity .

fi:hasIssuer a owl:ObjectProperty ;
    rdfs:subPropertyOf fi:hasParty ;
    rdfs:domain fi:FinancialInstrument .

fi:hasGuarantor a owl:ObjectProperty ;
    rdfs:subPropertyOf fi:hasParty ;
    rdfs:domain fi:FinancialInstrument .
```

```taxi title="Expected out, first version · Taxi"
@Iri("https://ontology.acme.example/fi/hasParty")
relationship hasParty -> LegalEntity[]

@Iri("https://ontology.acme.example/fi/hasIssuer")
relationship hasIssuer: FinancialInstrument -> LegalEntity[]

@Iri("https://ontology.acme.example/fi/hasGuarantor")
relationship hasGuarantor: FinancialInstrument -> LegalEntity[]
```
:::

```taxi title="Wanted later · Taxi, keyword not decided"
// Illustrative only. The relationship body is reserved for this,
// but the keyword has not been chosen.
@Iri("https://ontology.acme.example/fi/hasIssuer")
relationship hasIssuer: FinancialInstrument -> LegalEntity[] {
   specialises hasParty
}
```

#### Rules that hold either way

1. A sub-property with no range of its own takes its parent's range. That is why `hasIssuer` points at `LegalEntity` above.
2. A sub-property with no domain of its own takes its parent's domain.
3. Once hierarchy exists: a model that realises `hasIssuer` must be found by a query that asks for `hasParty`.

#### Reported

`OBJECT_SUBPROPERTY_DROPPED`, with a count. This is the number that decides how urgent the language work is.

### L-05 · Inverses become two separate relationships

:status[deferred]

The ontology says `isIssuerOf` is `hasIssuer` read backwards. In the first version each direction is imported on its own and the connection between them is lost.

:::compare
```turtle title="In · Turtle"
fi:isIssuerOf a owl:ObjectProperty ;
    owl:inverseOf fi:hasIssuer .
```

```taxi title="Expected out · Taxi"
@Iri("https://ontology.acme.example/fi/hasIssuer")
relationship hasIssuer: FinancialInstrument -> LegalEntity?

@Iri("https://ontology.acme.example/fi/isIssuerOf")
relationship isIssuerOf: LegalEntity -> FinancialInstrument[]
```
:::

#### Rules

1. Both directions are emitted as independent relationships.
2. :status[proposed] An inverse with no domain or range of its own takes them from the other side, swapped. Its cardinality is not inferred and defaults to many.
3. The planned syntax, `{ inverse isIssuerOf }` in the relationship body, replaces this once it exists.

#### Reported

`INVERSE_DROPPED`, with a count.

## Part 4: Closed sets and what gets left behind

Some of an ontology is reference data. Some of it is logic that only a reasoner can use. This part says which is kept and makes sure nothing disappears silently.

### S-01 · A closed set of individuals becomes an enum

:status[designed]

Currencies and countries are usually modelled as a class with one named individual per member. In Taxi that is an enum, and each constant keeps its IRI.

:::compare
```turtle title="In · Turtle"
fi:Currency a owl:Class .

fi:GBP a fi:Currency ; rdfs:label "Pound sterling"@en .
fi:USD a fi:Currency ; rdfs:label "US dollar"@en .
fi:EUR a fi:Currency ; rdfs:label "Euro"@en .

fi:isDenominatedIn a owl:ObjectProperty ;
    rdfs:range fi:Currency .

fi:Bond rdfs:subClassOf
    [ a owl:Restriction ;
      owl:onProperty fi:isDenominatedIn ;
      owl:onClass fi:Currency ;
      owl:qualifiedCardinality "1"^^xsd:nonNegativeInteger ] .
```

```taxi title="Expected out · Taxi"
@Iri("https://ontology.acme.example/fi/Currency")
enum Currency {
   [[ Euro ]]
   @Iri("https://ontology.acme.example/fi/EUR")
   EUR,

   [[ Pound sterling ]]
   @Iri("https://ontology.acme.example/fi/GBP")
   GBP,

   [[ US dollar ]]
   @Iri("https://ontology.acme.example/fi/USD")
   USD
}

@Iri("https://ontology.acme.example/fi/Bond")
concept Bond inherits DebtInstrument {
   Currency
}
```
:::

#### Rules

1. A class becomes an enum only when the profile lists it. All other named individuals are instance data and are dropped and counted.
2. :status[proposed] A class defined with `owl:oneOf` qualifies without a pin, because the ontology itself has said the set is closed.
3. Constants are named from the individual's local name and emitted in IRI order.
4. As in [V-05](#v-05), a property that points at an enum becomes a member and produces no relationship.
5. The qualified count above is on the property's own range, so it counts every value, and the member is `Currency`. On any other class it would be kept as `@OwlStatement` ([V-05](#v-05)).

#### Reported

`INDIVIDUALS_DROPPED` per class, which doubles as a list of enum candidates.

### S-02 · Unions in a domain or range are kept as axioms

:status[designed]

A property can say its source is "a bond or a loan". A relationship's ends must each be a single concept, so the
union isn't a source. Each class in the union takes part in the relationship instead, and the domain is kept.

:::compare
```turtle title="In · Turtle"
fi:hasObligor a owl:ObjectProperty ;
    rdfs:domain [ owl:unionOf ( fi:Bond fi:Loan ) ] ;
    rdfs:range fi:LegalEntity .
```

```taxi title="Expected out · Taxi"
@Iri("https://ontology.acme.example/fi/hasObligor")
@OwlStatement("Domain: <https://ontology.acme.example/fi/Bond> or <https://ontology.acme.example/fi/Loan>")
relationship hasObligor -> LegalEntity[]

@Iri("https://ontology.acme.example/fi/Bond")
concept Bond {
   hasObligor
}

@Iri("https://ontology.acme.example/fi/Loan")
concept Loan {
   hasObligor
}
```
:::

#### Rules

1. A union in the domain gives a relationship with no source. Each class in the union takes part in it, and the domain is kept as `@OwlStatement("Domain: …")`.
2. A union in the range gives a relationship with no target, and the range is kept as `@OwlStatement("Range: …")`.
3. Intersections and complements in a domain or range are kept the same way.
4. :status[rejected] The first version split a union domain into one relationship per member (`hasObligorOfBond`, `hasObligorOfLoan`). Those names aren't in the ontology.

#### Reported

`OWL_STATEMENT_PRESERVED`. `UNION_RANGE_DROPPED` only when the profile's `missingRange` is used instead.

### S-03 · Logic for reasoners is dropped and counted

:status[deferred]

These axioms tell a reasoner what it may conclude from instance data. Taxi describes systems and does not run a reasoner, so they have no equivalent. The importer keeps whatever plain structure they contain and counts the rest.

:::compare
```turtle title="In · Turtle"
fi:Bond owl:disjointWith fi:Equity .

fi:CoveredBond a owl:Class ;
    owl:equivalentClass [
        owl:intersectionOf (
            fi:Bond
            [ a owl:Restriction ;
              owl:onProperty fi:hasCollateralPool ;
              owl:someValuesFrom fi:CoverPool ] ) ] .

fi:controls a owl:ObjectProperty , owl:TransitiveProperty ;
    rdfs:domain fi:LegalEntity ;
    rdfs:range  fi:LegalEntity .

fi:hasUltimateParent owl:propertyChainAxiom
    ( fi:hasParent fi:hasParent ) .
```

```taxi title="Expected out · Taxi"
@Iri("https://ontology.acme.example/fi/CoveredBond")
concept CoveredBond inherits Bond {
   @OwlStatement("<https://ontology.acme.example/fi/hasCollateralPool> some <https://ontology.acme.example/fi/CoverPool>")
   hasCollateralPool
}

@Iri("https://ontology.acme.example/fi/controls")
relationship controls: LegalEntity -> LegalEntity[]
```
:::

#### Rules

1. A defined class (`owl:equivalentClass` with an intersection) is imported as if it were written with `rdfs:subClassOf`. The concept gets the parents and restrictions. Nothing is ever classified into it automatically.
2. `owl:equivalentClass` between two named classes is dropped. An alignment annotation is a candidate for later.
3. Transitive, symmetric and reflexive markers are dropped. The relationship itself is still emitted.
4. `owl:disjointWith`, `owl:propertyChainAxiom`, `owl:sameAs` and `owl:complementOf` are dropped. `owl:hasValue` is kept as `@OwlStatement` ([L-03](#l-03)), unless it names a literal value: a Taxi annotation can't hold the quotes Manchester syntax puts around a literal, so it's reported instead.
5. If applications depend on what a reasoner infers, run the importer over the ontology after reasoning. The inferred class hierarchy then arrives as plain `rdfs:subClassOf` and is covered by [C-03](#c-03).

#### Reported

One count per dropped axiom type. See the sample in [N-04](#n-04).

## Part 5: Naming and stability

Generated code is only usable if its names read well and stay put. The opinions that make that happen live in a profile file on the Taxi side, so the ontology team never has to hold them.

### N-01 · Names are derived from the IRI, then the label

:status[proposed]

Nothing in RDF gives meaning to how an IRI is spelled. `hasIsin` is a convention. The importer applies the first rule that produces a usable name.

| Source term | Kind | Taxi name | Rule applied |
|---|---|---|---|
| `fi:FI_0000417`, pinned in the profile | Datatype property | `CouponRate` | 1. Profile override always wins |
| `fi:Bond` | Class | `Bond` | 2. Local name, first letter upper case |
| `fi:hasMaturityDate` | Datatype property | `MaturityDate` | 3. Drop leading `has`, upper-case the rest |
| `fi:isin` | Datatype property | `Isin` | 2. Local name, first letter upper case |
| `fi:isCallable` (boolean) | Datatype property | `IsCallable` | 2. A leading `is` is kept |
| `fi:hasIssuer` | Object property | `hasIssuer` | Relationships keep the local name unchanged |
| `fi:FI_0000522`, label "day count convention" | Datatype property | `DayCountConvention` | 4. Opaque local name, so build from `rdfs:label` |
| `fi:type` | Datatype property | `Type_`, reported | 5. Reserved word, so suffix and report |
| `fi:FI_0000900`, no label | Class | `FI_0000900`, reported | 5. Nothing better available |

#### Rules

1. A local name counts as opaque when the profile's pattern matches it. The default pattern is letters, an underscore, then digits.
2. Labels are turned into names by removing punctuation and joining words in upper camel case.
3. Characters that are not legal in a Taxi identifier are replaced with an underscore.
4. Whatever name results is written to the lock file ([N-05](#n-05)) and reused on every later run.

#### Reported

`NAME_FROM_LABEL`, `NAME_RESERVED`, `NAME_OPAQUE`. The last one is a to-do list for profile overrides.

### N-02 · Two terms that want the same name

:status[proposed]

Ontologies often contain both a property `hasIsin` and a class `Isin`. After the `has` is dropped both want to be called `Isin`. The import must still produce compiling output and must make the clash visible.

:::compare
```turtle title="In · Turtle"
fi:Isin a owl:Class .

fi:hasIsin a owl:DatatypeProperty ;
    rdfs:range xsd:string .
```

```taxi title="Expected out, before anyone decides · Taxi"
@Iri("https://ontology.acme.example/fi/Isin")
concept Isin inherits Thing

@Iri("https://ontology.acme.example/fi/hasIsin")
type IsinValue inherits String
```
:::

#### Rules

1. When a class and a datatype property derive the same name, the class keeps it and the type gets a `Value` suffix.
2. When two terms from different modules clash, each moves into a namespace named after its module, the last part of its namespace IRI, and keeps the name. FIBO's Contracts and private label MBS issuance modules both declare `hasCounterparty`, so they become `fibo.contracts.hasCounterparty` and `fibo.privatelabelmbsissuance.hasCounterparty`. Both are reported.
3. When the terms come from the same module, they're numbered: the first keeps the name, the next gets `2`.
4. The clash stays in the report until the profile resolves it. The usual fix here is to pin `fi:Isin` as a collapse ([V-05](#v-05)), which removes the concept and leaves one type.

#### Reported

`NAME_COLLISION` with both IRIs and the qualified names chosen.

### N-03 · The profile file holds every opinion

:status[proposed]

Everything the importer cannot work out from the ontology alone is written down once, on the Taxi side, in a file that sits next to `taxi.conf`. The ontology and the profile together must fully determine the output. The format below is a sketch.

```conf title="Example · ontology-import.conf"
source {
   entry: "https://ontology.acme.example/fi/"
   files: ["ontologies/fi.ttl", "ontologies/party.ttl"]
   language: "en"
}

// C-04: namespace IRI to Taxi namespace
namespaces {
   "https://ontology.acme.example/fi/":    "acme.fi"
   "https://ontology.acme.example/party/": "acme.party"
}

// N-01: explicit names for specific terms
names {
   "https://ontology.acme.example/fi/FI_0000417": "CouponRate"
}
opaqueLocalName: "^[A-Za-z]+_[0-9]+$"

// V-05: classes that only wrap a value
collapse: [
   "https://ontology.acme.example/fi/Identifier"
]

// S-01: classes whose individuals are a closed set
enums: [
   "https://ontology.acme.example/fi/Currency"
]

// R-02: how to build an IRI for one instance of a concept
instances {
   "acme.fi.Bond":        "https://data.acme.example/id/bond/{acme.fi.Isin}"
   "acme.fi.LegalEntity": "https://data.acme.example/id/legal-entity/{acme.fi.Lei}"
}
```

#### Rules

1. Same ontology files plus same profile plus same lock file must give byte-identical output.
2. An entry that refers to an IRI not found in the ontology is an error, so stale pins are noticed.
3. The profile is the only place a person edits. Generated Taxi files are overwritten on every run.

### N-04 · The import report is the main deliverable

:status[designed]

The first version is meant to be run against a real estate to learn which gaps matter there. The report says what was emitted, what was lost and what needs a person. The numbers below are made up to show the shape.

```text title="Example · import report, illustrative numbers"
acme/ontology-fi 2026.3.0   from fi.ttl, party.ttl

EMITTED
  concepts                 212
  semantic types           148
  relationships             96
  enums                      4     (61 constants)

COLLAPSED
  value classes             31     under 3 pinned roots

PRESERVED AS @OwlStatement
  OWL_STATEMENT_PRESERVED           58

DROPPED AND COUNTED
  OBJECT_SUBPROPERTY_DROPPED   41
  INVERSE_DROPPED              18
  disjointWith                 77
  equivalentClass (named)       6
  propertyChainAxiom            3
  TransitiveProperty            2
  INDIVIDUALS_DROPPED         940     in 12 classes

NEEDS A DECISION
  NAME_COLLISION         fi:Isin  /  fi:hasIsin           -> acme.fi.Isin, acme.fi.IsinValue
  NAME_OPAQUE            fi:FI_0000900                    -> FI_0000900
  COLLAPSE_CANDIDATE     fi:MonetaryAmountValue           (same shape as fi:Identifier)
  UNDECLARED_TERM        fi:EquityLinkedInstrument
```

#### Rules

1. Every axiom in the input ends up in exactly one bucket: emitted, collapsed, preserved as `@OwlStatement`, dropped, or needing a decision.
2. Each line can be expanded to the list of IRIs behind it.
3. The report is also written as JSON so CI can fail a build when a "needs a decision" count goes up.

### N-05 · Regenerating after an ontology release

:status[proposed]

The ontology will keep changing. Other Taxi projects depend on the generated names, so a new release must not rename things by accident, and real breaks must be announced.

:::compare
```turtle title="In · changes in release 2026.4"
# label reworded
fi:FI_0000522 rdfs:label "day count basis"@en .

# term retired
fi:hasTicker owl:deprecated true .

# term removed entirely: fi:hasLegacyCode

# new term
fi:hasFigi a owl:DatatypeProperty ;
    rdfs:subPropertyOf fi:hasInstrumentIdentifier .
```

```text title="Expected out · change summary"
acme/ontology-fi 2026.3.0 -> 2026.4.0

UNCHANGED NAME
  fi:FI_0000522   DayCountConvention
                  (label changed, name kept from lock file)

DEPRECATED
  fi:hasTicker    Ticker   marked deprecated

REMOVED  (breaking)
  fi:hasLegacyCode   LegacyCode   no longer emitted

ADDED
  fi:hasFigi      Figi inherits InstrumentIdentifier

Suggested version: 2027.0.0-breaking, or keep 2026.4.0
and restore LegacyCode as deprecated for one release.
```
:::

#### Rules

1. A lock file records the Taxi name given to every IRI. On later runs the lock file is consulted before any naming rule, so a reworded label never renames a type.
2. A term marked `owl:deprecated` is still emitted, with a deprecation marker and the ontology's replacement term in its docs if one is given.
3. A term that has disappeared is a breaking change. It is listed, and the run fails unless breaking changes were allowed for that run.
4. A change of kind, such as a class newly pinned as a collapse, is also breaking and is listed the same way.

## Part 6: Binding real systems

Everything so far only restates the ontology. This part is what the ontology cannot say: which systems hold these things and how to fetch them. It is ordinary hand-written Taxi in other projects that depend on the generated package.

### B-01 · Systems describe themselves in the ontology's terms

:status[designed]

Two systems, with their own field names left as they are. Nothing is converted or copied. The types say what each field means and `satisfies` says what each record is.

:::compare
```taxi title="Written by the bonds team · Taxi"
import acme.fi.Bond
import acme.fi.Isin
import acme.fi.MaturityDate
import acme.fi.CouponRate
import acme.fi.Currency

namespace acme.bonds

model BondRecord satisfies Bond {
   instrumentId: Isin
   maturity: MaturityDate?
   couponPct: CouponRate
   ccy: Currency
}

service BondService {
   @HttpOperation(method = "GET", url = "https://bonds.acme.example/bonds/{isin}")
   operation getBond(@PathVariable("isin") isin: Isin): BondRecord
}
```

```taxi title="Written by the reference data team · Taxi"
import acme.fi.LegalEntity
import acme.fi.LegalEntityName
import acme.fi.Lei
import acme.fi.Isin

namespace acme.refdata

model IssuerRecord satisfies LegalEntity {
   lei: Lei
   legal_name: LegalEntityName
}

service IssuerService {
   @HttpOperation(method = "GET", url = "https://refdata.acme.example/issuers?isin={isin}")
   operation findIssuer(@PathVariable("isin") isin: Isin): IssuerRecord
}
```
:::

#### What this relies on

1. Generated packages are consumed like any other dependency. Nothing in them is special to the compiler.
2. Satisfaction is explicit. A model satisfies a concept only because it says so, and the compiler checks that the concept's members are covered by the model's fields.
3. Declaring which model realises a relationship such as `hasIssuer` follows the ontology primitives spec and is not restated here.

#### Open

Strict or lenient? Under faithful cardinality a concept with many required members is hard for a real table to satisfy. Either the importer offers a mode that emits every member as optional, or teams satisfy a less demanding ancestor concept. The first import report should include how many concepts a typical record can satisfy, so this is decided from evidence.

### B-02 · Asking a question in the ontology's vocabulary

:status[designed]

The query names no system. It uses three terms that came from the ontology. Orbital works out that the bond service has two of them and that the reference data service can supply the third from the ISIN.

:::compare
```taxi title="Query · TaxiQL"
given { isin: Isin = "GB00B24FF097" }
find {
   isin: Isin
   maturity: MaturityDate
   issuer: {
      lei: Lei
      name: LegalEntityName
   }
}
```

```json title="Result · plain JSON"
{
  "isin": "GB00B24FF097",
  "maturity": "2031-10-22",
  "issuer": {
    "lei": "529900ACMEEXAMPLE042",
    "name": "Acme Holdings plc"
  }
}
```
:::

#### What this shows

1. Application developers and agents get the ontology's vocabulary as typed schemas and JSON. They do not need SPARQL or a triplestore.
2. The data is read from the live systems at the time of the query. Nothing was loaded anywhere first.

## Part 7: The return leg

Because every generated term kept its IRI, a result can go back out in the ontology team's own identifiers. Their graph tools can then read live operational data without a conversion pipeline. All of this part is new and needs deciding.

### R-01 · A JSON-LD context is generated from the IRIs

:status[proposed]

JSON-LD is ordinary JSON plus a context that says which IRI each key stands for. The context can be generated, because each field's type already carries the IRI of the ontology property it came from.

:::compare
```taxi title="From · the result shape in B-02"
// field      type               effective IRI
// isin       Isin               fi:hasIsin
// maturity   MaturityDate       fi:hasMaturityDate
// issuer     (nested entity)    fi:hasIssuer
// lei        Lei                fi:hasLei
// name       LegalEntityName    fi:hasName
//            a subtype the model declares, so its
//            nearest ancestor with an explicit IRI is used
```

```json title="Expected out · JSON-LD context"
{
  "@context": {
    "fi": "https://ontology.acme.example/fi/",
    "xsd": "http://www.w3.org/2001/XMLSchema#",
    "Bond": "fi:Bond",
    "LegalEntity": "fi:LegalEntity",
    "isin": "fi:hasIsin",
    "maturity": { "@id": "fi:hasMaturityDate", "@type": "xsd:date" },
    "issuer": { "@id": "fi:hasIssuer", "@type": "@id" },
    "lei": "fi:hasLei",
    "name": "fi:hasName"
  }
}
```
:::

#### Rules

1. Each key in the result maps to the effective IRI of that field's type. If the type is hand-written, walk up its ancestors to the nearest one with an explicit `@Iri`.
2. A field whose type has no ancestor with an explicit IRI uses its derived IRI. The data is still valid RDF, in a namespace the ontology team does not own.
3. Non-string values carry their XSD datatype, using the table in [V-01](#v-01) in reverse.
4. The context is published at a stable URL and referenced by that URL, so payloads grow by two small fields and nothing else.
5. :status[open] A nested object has to be tied to a relationship (`issuer` to `fi:hasIssuer`). How a TaxiQL result shape declares that is not designed.

### R-02 · A query result as JSON-LD

:status[proposed]

The same query and the same result, asked for as JSON-LD. Three things are added: a pointer to the context, a type, and an IRI that identifies this particular bond.

:::compare
```conf title="Needed in the profile · instance IRI templates"
instances {
   "acme.fi.Bond":
      "https://data.acme.example/id/bond/{acme.fi.Isin}"
   "acme.fi.LegalEntity":
      "https://data.acme.example/id/legal-entity/{acme.fi.Lei}"
}
```

```json title="Expected out · JSON-LD"
{
  "@context": "https://taxi.dev/acme/bonds/context/bond-summary.jsonld",
  "@id": "https://data.acme.example/id/bond/GB00B24FF097",
  "@type": "Bond",
  "isin": "GB00B24FF097",
  "maturity": "2031-10-22",
  "issuer": {
    "@id": "https://data.acme.example/id/legal-entity/529900ACMEEXAMPLE042",
    "@type": "LegalEntity",
    "lei": "529900ACMEEXAMPLE042",
    "name": "Acme Holdings plc"
  }
}
```
:::

#### Rules

1. An instance's IRI is built from a template per concept, filled from values in the result. The templates must be the ones the ontology team's existing loaders use, or the same bond ends up with two identities in their graph.
2. When a template's value is missing from the result, the object is written without `@id`. RDF treats it as an unnamed node.
3. Each value must sit on the object it describes. A flat result that puts the issuer's name beside the bond's ISIN would state that the bond is called "Acme Holdings plc". Such a result is refused for JSON-LD output with `LD_AMBIGUOUS_SUBJECT`, and remains available as plain JSON.
4. Removing the three `@` keys from every object must leave exactly the plain JSON from [B-02](#b-02).

### R-03 · What the ontology team's tools see

:status[proposed]

Any RDF tool can expand that JSON-LD into statements. This is the acceptance test for the whole bridge: the output uses only terms the ontology team defined and identifiers they already use.

```turtle title="Must be equivalent to · Turtle"
<https://data.acme.example/id/bond/GB00B24FF097>
    a fi:Bond ;
    fi:hasIsin "GB00B24FF097" ;
    fi:hasMaturityDate "2031-10-22"^^xsd:date ;
    fi:hasIssuer <https://data.acme.example/id/legal-entity/529900ACMEEXAMPLE042> .

<https://data.acme.example/id/legal-entity/529900ACMEEXAMPLE042>
    a fi:LegalEntity ;
    fi:hasLei "529900ACMEEXAMPLE042" ;
    fi:hasName "Acme Holdings plc" .
```

#### Rules

1. Round trip: import the ontology, bind a model, query it, expand the JSON-LD. Every predicate and class in the result must be an IRI that appears in the original ontology.
2. The same output can be streamed into a triplestore where a loaded copy is still wanted, for whole-graph analytics or reasoning. In that role it replaces a hand-built conversion pipeline.
3. Answering SPARQL directly is out of scope here.

## Open questions, in the order they block work

1. **The datatype property rule ([V-01](#v-01), [V-04](#v-04)).** Settled: one semantic type per datatype property, with no split per class.
2. **No cardinality stated ([V-02](#v-02)).** OWL allows any number when nothing is said. The faithful reading is `[]`. Most real fields are single. Which is the default, and is there a lenient mode?
3. **Strict or lenient satisfaction ([B-01](#b-01)).** Can a real record satisfy an imported concept without covering every required member?
4. **Instance identity ([R-02](#r-02)).** Do IRI templates belong in the import profile, on the concept, or on the model that satisfies it?
5. **Nested results and relationships ([R-01](#r-01)).** How does a TaxiQL result shape say that a nested object is the target of a named relationship?
6. **Relationship hierarchy ([L-04](#l-04)).** Syntax and planner behaviour for a relationship that specialises another. Wait for the first report's count before scheduling it.
7. **Unions ([S-02](#s-02)).** Settled: no split. A union domain or range leaves the relationship without that end, and is kept as `@OwlStatement`.
8. **SHACL as a second input.** Where an estate maintains SHACL shapes, they state cardinality and datatypes more directly than OWL restrictions do. No example here covers them.
9. **Alignment.** An annotation for "equivalent to these other IRIs", distinct from `@Iri`, for `owl:equivalentClass` and `skos:exactMatch`.

Example data is invented. The ISIN, the LEI and every `acme.example` address are placeholders.
