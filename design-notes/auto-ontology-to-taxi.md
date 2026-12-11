---
title: Publishing an Auto Ontology as a Taxi package
description: What NVIDIA Auto Ontology produces, how each part of it would be written in Taxi, and what Taxi, the CLI and TaxiHub need before an Auto Ontology user can publish their ontology as a package.
status: proposed
updated: 2026-12-01
tags: [ontology, import, auto-ontology, ossie, taxihub]
---

> [!NOTE]
> Nothing on this page is built. It's a design, checked in three ways: by reading Auto Ontology's
> source (commit `ee42eff6`, 19 Nov 2026), by reading Jon's spike
> (`vyne/spikes/spike-nvidia-auto-ontology`, 29 Nov 2026), and by compiling the Taxi in
> [the worked example](#worked-example) with the compiler on `develop`.

## Summary

[NVIDIA Auto Ontology](https://github.com/NVIDIA/auto-ontology) reads SQL databases and builds a
semantic layer over them: business names for tables and columns, the keys that identify each entity,
the joins between them, and named SQL measures. People review and certify it. An agent then uses it to
answer questions by writing SQL.

Almost all of that can be written in Taxi today. The goal here is a command that turns an Auto
Ontology export into Taxi packages a person can publish to TaxiHub:

```bash
$ taxi import auto-ontology --profile auto-ontology-import.conf --output generated/
$ git commit -am "Ontology 1.4.0" && git tag v1.4.0 && git push origin main v1.4.0
$ taxi publish
```

```mermaid
flowchart LR
  ao[Auto Ontology] -->|model export, YAML| imp[taxi import auto-ontology]
  ao -.->|REST API: certification, synonyms| imp
  profile[Import profile] --> imp
  imp --> vocab[Vocabulary package: types, concepts, relationships]
  imp --> bind[Bindings package: a model per table]
  imp --> report[Import report and lock file]
  vocab -->|taxi publish| hub[TaxiHub]
  bind --> orbital[Orbital]
  vocab --> orbital
```

The main points:

- **The fit is good.** Auto Ontology's model is small and closer to Taxi than OWL is. Its Concept key
  (the column that identifies an entity) is the same idea as a Taxi semantic ID type, and that one
  mapping carries most of the value ([M-03](#m-03)).
- **Two packages come out, not one.** The vocabulary (types, concepts, relationships) has no source
  details and is what gets published. The bindings (a model per table) name connections and tables
  and are what Orbital runs ([K-01](#k-01)).
- **The spike's approach is right and its result is real**: 39 of 39 checks, with one question
  answered across two Postgres databases, a CSV in S3 and a REST API. Its generator should be
  rebuilt rather than kept ([the spike](#the-spike)).
- **Read Auto Ontology's own export, not Ossie.** The Ossie export loses things we need
  ([T-02](#t-02)). A general Ossie converter is a separate and larger opportunity ([T-05](#t-05)).
- **The output is built for how Orbital will query concepts**, not only for what runs today: a
  query names a concept and follows relationships, and Orbital finds the tables
  ([how it will be queried](#how-the-output-will-be-queried)). So table models realise the
  relationships their foreign keys state, and a concept requires only its key.
- **Two of Auto Ontology's shapes don't fit that design yet**: an entity split across tables can't be
  the target of a `find` ([G-06](#g-06)), and a table with two foreign keys to the same entity can't
  realise either relationship ([G-01](#g-01)).
- **Synonyms become type aliases** where the name is unique ([G-02](#g-02)). **Measures are missing
  in Taxi** ([G-03](#g-03)), which doesn't block a first version.

## What Auto Ontology is

Auto Ontology is an agent that answers business questions by writing SQL, with a semantic layer
underneath that it builds itself and people then correct. The semantic layer exists to make the
agent's answers right; it isn't the product on its own. NVIDIA publishes it as open source
(Apache 2.0), and its README claims first place on the BEAVER text-to-SQL leaderboard and second on
BIRD-Interact.

It runs as a deployed service: a Python backend, an ingestion service, a web UI, an MCP server and a
Postgres store, with Docker Compose and Helm setups. It needs a language model, an embedding model
and a reranker, by default NVIDIA's hosted ones.

What it does:

| Capability | What happens |
|---|---|
| Reads databases | Connects to SQL databases and reads tables, columns, keys, views and, where the engine exposes it, query history. Read-only. |
| Drafts a semantic layer | A model names each table and column in business terms and describes them. This is "semantic compilation". |
| Checks its guesses against the data | It profiles column values, and keeps an inferred join only when the values overlap and a test join returns rows. The same checks decide when two tables are parts of one entity. |
| Suggests measures | Proposes named SQL expressions from query history and for bridge tables. |
| Lets people review | A web UI and REST API to edit names, descriptions and SQL, and to certify them. There are owners, tags, roles and single sign-on. |
| Keeps edits | Each compilation only works on tables that have no term yet, so reviewed work isn't overwritten. |
| Answers questions | The agent finds the terms a question uses, follows the joins, checks filter values against the data, runs the SQL, and returns the answer with its SQL and steps. |
| Says when it can't answer | `check_answerable` grades whether the semantic layer covers a question before any SQL is written. |
| Serves other agents | An MCP server (`ask_question`, `check_answerable`, `search_terms`, `get_term` and others), a chat API and a CLI. |
| Imports and exports | Its whole model as YAML, in its own format or as Apache Ossie. An imported model is kept, and compilation fills in around it. |
| Predicts | Optional: forecasts through KumoRFM, when that service is configured. |

What it doesn't do:

- **Anything that isn't a SQL database.** No APIs, streams or files.
- **Anything across databases.** One instance can hold many databases, but each is separate: no
  shared terms, no joins between them, and one database per answer.
- **Writes.** There is no notion of an action.
- **Composition.** One store and one document. No namespaces, packages, versions or references
  between files. Term names are unique across the whole instance.
- **Work from an existing vocabulary.** It can import a model that is already tied to tables. It
  can't be given a set of business terms and asked to map newly found tables onto them; it names
  each one fresh.

**Where Taxi fits.** Auto Ontology is strong at the part that is hard to do by hand: working out
what a database's tables and columns mean, checked against the data and reviewed by people. It stops
at the edge of one database. Taxi provides what lies beyond that edge: one vocabulary of core terms,
in versioned packages, that many databases, APIs and streams bind to. So the most useful flow isn't
"turn each database's ontology into its own vocabulary". It's "use Auto Ontology to discover what a
database holds, and bind that to core terms that already exist". The [mapping](#mapping) below
writes a vocabulary per database; binding to an existing one is the larger problem, and is left to
the profile for now ([M-10](#m-10)).

## What we were told, checked

| Claim | Finding |
|---|---|
| Auto Ontology doesn't write back to databases | **True.** The agent's SQL tool rejects `INSERT`, `UPDATE`, `DELETE` and anything else that changes data, and runs in a read-only transaction (`retrieval/text_to_sql/react/run_sql.py`). The ontology has no notion of an action. |
| Auto Ontology is database-only | **True.** Its connectors are a fixed list of ten SQL engines (`connectors/registry.py`): Postgres, MySQL, Databricks, DuckDB, Snowflake, ClickHouse, HeavyDB, Kyuubi, SQLite, Trino. Everything is also scoped to one database: it doesn't relate two, and answers from one per question (the spike's AO1 and AO2). |
| Auto Ontology supports Ossie | **True, with losses.** `POST /api/model/export` writes its own YAML, or [Apache Ossie](https://ossie.apache.org/) YAML through NVIDIA's converter in `apache/ossie-converters`. The Ossie export keeps one table per term and drops the rest. |
| Ossie doesn't support querying | **Partly out of date.** Ossie's draft spec (`0.3.0.dev0`) now defines query semantics: SQL with measures, and a "name the dimensions and metrics, the engine picks the joins" interface. There's no engine, no wire protocol and no reference compiler, so in practice nothing runs an Ossie query yet. It's relational only, with no APIs, streams or writes. |

Ossie entered the Apache Incubator in June 2026 (it was Snowflake's Open Semantic Interchange). It has
no Apache release yet, and 29 converters, including dbt, Snowflake, Databricks, Tableau, Power BI,
Cube and Palantir.

## What Auto Ontology holds

| Element | What it is | In the export? |
|---|---|---|
| Catalog | Databases, schemas, tables and columns, with types, nullability, uniqueness, primary keys, declared foreign keys and up to five sample values | Yes |
| Term | The business name for a table, with a description and synonyms. About one per table. | Name and description only |
| Column attribute | The business name and description for a column | Yes |
| Concept | One real-world entity. Usually one term; several when an entity is split across tables (`customer` and `customer_ext`). Added in November 2026. | Yes |
| Concept key | The single column that identifies a concept, in each of its tables | Yes |
| Semantic foreign key | A column that refers to a concept key. Inferred, then checked against real values and a real join. The only edge used for joins. | Yes |
| SQL attribute | A named SQL expression on a term: a measure or a filter | Yes |
| Custom analysis | A named whole SQL query | Yes |
| Certification | A flag a person sets on a name, a description, an attribute or a concept | **No** |
| Synonyms | A list on each term | **No** |
| Zones, tags, rules | Grouping and labelling for governance, including automatic PII tags | Zones only |
| Term families | Groups of near-copy schemas (`OLD_`, `NEW_`) | No |

There are no class hierarchies, no cardinality beyond what a foreign key implies, no units and no
code lists. Certification and synonyms are only reachable through the REST API.

## The spike

Jon's spike ran Auto Ontology 1.3.0 locally over two Postgres databases and wrote a 500-line Python
generator, `tools/ao2taxi.py`. It's careful work: every claim has a check and saved evidence, and it
separates what ran from what was only read.

**What it showed:**

- Auto Ontology's definitions, as Taxi types, let Orbital answer across both databases, a CSV in S3
  and a public REST API, with every row equal to SQL ground truth.
- The vocabulary package compiles with the bare Taxi compiler and passes TaxiHub's package rules.
- Auto Ontology can't relate the two databases, and has nowhere to say that `USA`, `US` and
  `United Kingdom`-style names are the same country. A person supplied both, in a hand-written
  `crosswalk.json`.
- When a certified column was renamed, re-running the export turned the drift into a reviewable diff.

**What to keep:** the two-package split, typing a foreign key column with the type of the key it
points at, marking uncertified definitions as drafts, and regenerating instead of editing.

**What to change:**

| In the spike | Why it changes | Here |
|---|---|---|
| Only semantic types and models; no `concept` or `relationship` | Auto Ontology's entities and joins are exactly what those declarations are for | [M-02](#m-02), [M-05](#m-05) |
| Identities come from the crosswalk | 1.3.0's export had no Concepts. Current Auto Ontology exports Concept keys, so identities within a database need no human input | [M-03](#m-03) |
| Each package declares its own `namespace ao { annotation Concept … }` | Two such packages in one workspace declare the same annotations twice | [K-03](#k-03) |
| Type names are rebuilt from term and attribute names each run | A steward rewording a name renames a published type | [T-04](#t-04) |
| Measures are parsed with a regular expression and rewritten to take a grain | It only handles a single-table `SELECT … AS … FROM …`, and the grain is a guess | [M-07](#m-07) |
| Python, standard library only | Taxi's other importers are Kotlin modules behind `taxi import` | [T-01](#t-01) |

## How the output will be queried

Orbital can't yet run a query over a concept or a relationship. That work is designed in Orbital's
note *Executing ontologies in Orbital* (ORBI-73, branch `design/ontology-planner`, proposed), on top
of the [ontology spec](ontology-primitives/spec.md). The mapping below is chosen to fit it. The parts
that matter here:

- **A concept is what a query asks for.** `find { Invoice[] }` resolves to the one model that
  satisfies `Invoice` and can be reached. A concept is never a type in Orbital and is never built.
- **A concept groups data, and a model has structure.** A concept says which types belong to an
  entity. It doesn't say every source holds all of them.
- **A relationship is followed through a model that realises it.** If no model realises it, following
  it gives null. Declaring a relationship and not realising it gives the query engine nothing.
- **`rel::T` reads, `rel as T` searches.** `billedTo::CustomerLegalName` reads the name from the
  target end and never looks further. `billedTo as CustomerLegalName` takes what the target end holds
  (the customer's id) and searches from there. Auto Ontology's joins are all by key, so its queries
  use `as`.
- **Inverses and relationship inheritance are coming**, and are for the planner to use.

> [!NOTE]
> Concepts and relationships are early and still being tested, so expect this section and what
> depends on it to change: [M-02](#m-02), the relationship half of [M-05](#m-05), [G-01](#g-01) and
> [G-06](#g-06). The types, the table models and the services don't depend on it.

So the query this importer is aiming at is:

```taxi
find { Invoice[] } as {
   id : InvoiceId
   customer : CustomerLegalName? = billedTo as CustomerLegalName
}[]
```

This compiles on `develop` against the worked example. Until Orbital runs it, the same answer comes
from the shared key type, as in the spike: ask for `CustomerLegalName` on an invoice and Orbital
looks the customer up by `CustomerId`.

## Mapping

Each part follows [the principle the RDF importer uses](rdf-import/execute-preserve-defer.md):
Taxi **executes** it, **preserves** it as metadata it doesn't interpret, or **defers** it and
reports that it was left out. The importer never writes something Auto Ontology doesn't say.

| Spec | Auto Ontology | Taxi | Group | Status |
|---|---|---|---|---|
| [M-01](#m-01) | Column attribute | Semantic type | Execute | :status[proposed] |
| [M-02](#m-02) | Concept | `concept` | Execute | :status[proposed] |
| [M-03](#m-03) | Concept key | Semantic ID type, shared by every column that holds it | Execute | :status[proposed] |
| [M-04](#m-04) | Term and its table | `model … satisfies` the concept, in the bindings package | Execute | :status[proposed] |
| [M-05](#m-05) | Semantic foreign key | The key's type on the column, and a `relationship` | Execute | :status[proposed] |
| [M-06](#m-06) | Certification, synonyms, source ids | Annotations | Preserve | :status[proposed] |
| [M-07](#m-07) | SQL attribute | A semantic type in the vocabulary; its SQL in the bindings, on Orbital's JDBC annotations | Execute | :status[open] |
| [M-08](#m-08) | Custom analysis | Left out and reported | Defer | :status[deferred] |
| [M-09](#m-09) | Sample values and code lists | An enum only where the profile asks | Execute | :status[proposed] |
| [M-10](#m-10) | The same entity in two databases | Stated in the profile | Execute | :status[proposed] |
| [M-11](#m-11) | Tags, zones, rules, term families | Left out and reported | Defer | :status[deferred] |

### M-01 · A column attribute becomes a semantic type

:status[proposed]

Each column attribute becomes one semantic type. It inherits the primitive for the column's database
type, and takes the attribute's description as its docs. The name is the term's name followed by the
attribute's, without repeating the term: "Invoice" / "Due Date" is `InvoiceDueDate`.

Columns that hold a concept key or point at one are the exception: they take the key's type
([M-03](#m-03), [M-05](#m-05)).

A column with no attribute still needs a type for its model field. It gets one named after the
table and column, and the report lists it.

### M-02 · A concept becomes a concept

:status[proposed]

An Auto Ontology Concept becomes a Taxi `concept`. Its members are the types of its terms'
attributes, and the relationships it's the source of.

A concept with one term takes that term's name, description and synonyms. A concept that merges
several terms takes the name and description Auto Ontology gave the merged concept.

An export from before Concepts existed has none. The importer then writes one concept per term,
which is what Auto Ontology does itself when it reads such a file.

**Only the key is required.** The concept's key is written bare (`CustomerId`). Every other member
is optional (`CustomerLegalName?`). Three reasons:

- A concept groups data; it isn't a structure. Which columns are nullable is a fact about a table,
  and the table's model already says it.
- A split entity needs it: `customer_ext` has the customer's key and credit limit, but not their
  name. Requiring the name would mean it isn't a `Customer`, which isn't what Auto Ontology says.
- It's what lets a row that holds only a customer's id stand as the target end of a relationship
  ([M-05](#m-05)).

A concept with no key (Auto Ontology found no single-column key) has every member optional, and the
report lists it.

### M-03 · A concept key becomes a shared ID type

:status[proposed]

A concept key becomes one semantic type, such as `CustomerId`. Every column that holds the key takes
that type: the key column in each of the concept's tables, and every foreign key column that points
at it.

This is the mapping that makes the output useful. Orbital joins by shared type, so `CustomerId` on
`invoices.cust_no` and on `customers.cust_no` is the join. It replaces the `identities` list in the
spike's crosswalk, for everything inside one database.

Keys are always a single column in Auto Ontology, so there are no composite keys to handle.

### M-04 · A term's table becomes a model that satisfies the concept

:status[proposed]

In the bindings package, each table becomes a model named after its term. Fields are named after
the columns, typed by [M-01](#m-01) and [M-03](#m-03), and nullable where the column is. The model
declares `satisfies` for its term's concept and for each relationship its foreign keys realise
([M-05](#m-05)), and carries Orbital's `@Table` annotation. One service per database exposes each
table as a `table` operation.

There are no write operations, because Auto Ontology has none.

### M-05 · A semantic foreign key becomes a type and a relationship

:status[proposed]

A semantic foreign key says "this column refers to that concept's key". It becomes two things.

**The column takes the key's type**, as in [M-03](#m-03). When that would put the same type on a
model twice, the column gets its own type that inherits the key's:

- a table that points at itself (`employees.manager_id` to `employees.emp_id`),
- two columns that point at the same key (`flights.origin_id` and `flights.destination_id`).

```taxi
type EmployeeId inherits Int
type EmployeeManagerId inherits EmployeeId
```

The subtype isn't invented: it's the column attribute Auto Ontology already has, with its own name
and description. Inheritance states the foreign key.

**A relationship is declared** from the column's concept to the key's concept. The target is exact
(`-> Customer`) when the column isn't nullable, and optional (`-> Customer?`) when it is. The
relationship takes the foreign key attribute's description, and the source concept lists it.

```taxi
relationship billedTo : Invoice -> Customer
```

Three things are unsettled here:

- **The name.** A semantic foreign key has no name. The candidate is the attribute's name in camel
  case, which gives `customerId` or `customer` more often than `billedTo`. The profile can name it.
- **Realisation.** The table's model declares `satisfies billedTo`. It holds the customer's id, and
  an id is all `Customer` requires ([M-02](#m-02)), so the row is one invoice-and-customer pair. This
  compiles today for a single foreign key to another concept. It doesn't for two foreign keys to the
  same concept, and it's unsafe for a table that points at itself; the importer leaves those
  unrealised and reports them ([G-01](#g-01)).
- **The other direction.** `Customer -> Invoice[]` is true, but Auto Ontology doesn't state it and
  Taxi's `inverse of` isn't in the grammar yet. It isn't written.

A foreign key with `use_in_join_paths: false` (a person turned the join off) is still typed and
declared, with the flag preserved.

### M-06 · Certification, synonyms and ids are preserved as annotations

:status[proposed]

Every generated declaration carries one annotation naming what it came from:

```taxi
@Source(id = "9590bc61-…", kind = "ColumnAttribute", certified = true, synonyms = ["Registered name"])
type CustomerLegalName inherits String
```

- `id` is Auto Ontology's id. It's what the lock file keys on ([T-04](#t-04)).
- `certified` is the person-set flag. An uncertified declaration also gets `@Draft`, so it can be
  found and filtered without reading parameters.
- `synonyms` are the term's, on its concept. Where it can, the importer also writes each one as a
  type alias, which Taxi does act on ([G-02](#g-02)).

Neither Taxi nor Orbital acts on these. TaxiHub and Orbital can show and search them.

### M-07 · A SQL attribute becomes a type, with its SQL in the bindings

:status[open]

A SQL attribute is a named measure or filter, such as "Recognised Revenue". It has a logical half and
a physical half, and they go in different packages.

**Vocabulary: the name.** A semantic type, a member of its term's concept, with the attribute's
description. No SQL.

```taxi
type RecognisedRevenue inherits Decimal
```

**Bindings: the SQL.** SQL is tied to one table and one database, so it's physical. It also has to be
something Orbital acts on, so that the database does the work. That rules out an annotation of the
importer's own: nothing would run it. The SQL goes on Orbital's JDBC annotations, next to `@Table`.

- **A whole `SELECT`** becomes an operation with Orbital's existing `@SqlQuery`, which the JDBC
  connector sends to the database as written:

  ```taxi
  @SqlQuery(sql = "SELECT SUM(CASE WHEN status_cd = 'P' THEN amount_usd ELSE 0 END) FROM billing.invoices")
  operation recognisedRevenue() : RecognisedRevenue
  ```

  This is the overall total, which is all the SQL says. The spike's `@SqlQuery` operation took a key
  and returned a model; one with no arguments that returns a single value hasn't been run in Orbital. "Revenue *per customer*" needs a grain, and
  Auto Ontology doesn't record one. The spike guessed it and rewrote the SQL (`SELECT cust_no,
  SUM(…) … GROUP BY cust_no`). Here the profile names the grain for each measure that needs one.
- **A fragment** (`amount_usd * fx_rate`, `sum(amount)`) can't be an operation. The candidate is the
  same `@SqlQuery`, on the type. The bindings package adds it with a type extension, so the
  vocabulary's type stays free of SQL:

  ```taxi
  // bindings package
  @SqlQuery(sql = "amount_usd * fx_rate")
  type extension InvoiceAmountLocal {}

  model Invoice satisfies acme.billing.Invoice {
     @Id inv_id : InvoiceId
     local : InvoiceAmountLocal   // the connector selects the expression for this field
  }
  ```

  This compiles on `develop`. Orbital doesn't act on it yet: it reads `@SqlQuery` only from
  operations ([G-03](#g-03)). Until it does, fragments are written this way and reported as not run.

**Stretch: translate the SQL into a Taxi expression.** For simple SQL this is possible, and it turns
a definition tied to one table and one dialect into one any source can use. The useful move is to
split the SQL in two:

```taxi
// Vocabulary: the part that is true of one invoice. No table, no grain.
type InvoiceRecognisedAmount inherits Decimal =
   when { InvoiceStatus == 'P' -> InvoiceAmountUsd  else -> 0.0 }

// The aggregate, over whichever invoices the query has in scope.
type RecognisedRevenue inherits Decimal = sum(Invoice[], (Invoice) -> InvoiceRecognisedAmount)
```

Both compile on `develop` (with `Invoice` as the table's model). Splitting also answers the grain
problem: "revenue per customer" is the same sum over one customer's invoices, so nobody has to guess
a grain up front.

- **What can be translated:** one table, `SUM` / `COUNT` / `AVG` / `MIN` / `MAX`, `CASE WHEN`,
  arithmetic, comparisons and a `WHERE` (as `filter`). Columns map to types through the attributes
  the importer already has.
- **What can't:** joins, subqueries, window functions, `GROUP BY`, and functions particular to one
  database. These stay as preserved SQL and are reported.
- **It must be exact or not done.** SQL and Taxi can differ on nulls (`SUM` skips them), integer
  division and string comparison. The translator handles a construct only when the meaning is known
  to match, and marks the result `@Draft` until a person certifies it.
- **Keep the SQL as well.** Orbital would work the Taxi expression out from fetched rows, where the
  database could do the sum itself. I haven't checked whether Orbital pushes such an expression down.
- **It needs a real SQL parser** that covers Auto Ontology's ten dialects, not pattern matching.

### M-08 · Custom analyses are left out

:status[deferred]

A custom analysis is a whole saved query with joins. It's closer to a saved TaxiQL query than to a
type, and translating SQL to TaxiQL is out of scope. The report lists each one.

### M-09 · Code lists become enums only when asked

:status[proposed]

Auto Ontology samples values but has no code list. A status column with values `P`, `O`, `V` is a
`String` attribute. The importer writes `type InvoiceStatus inherits String` and doesn't guess that
the three sampled values are all there are.

The profile can name attributes to write as enums, with their values. That makes the closed list the
person's statement. The enum is `lenient`.

Sample values are never written to the output unless the profile turns them on. They're real data,
and the package may be published.

### M-10 · The same entity in two databases is stated in the profile

:status[proposed]

Auto Ontology doesn't relate databases. If the CRM's `account_id` and billing's `cust_no` are the
same customer, a person has to say so. The profile lists the concept keys that are one identity, and
the importer writes a single type for them.

Value mappings between vocabularies (`USA`, `US`, `United States`) are written by hand as enum
synonyms, in a package that depends on the generated one. Synonyms declared in an enum extension
apply (ORBI-54), so the hand-written package doesn't touch generated files.

### M-11 · Tags, zones, rules and term families are left out

:status[deferred]

They're governance and build aids inside Auto Ontology. PII tags are the one worth coming back to:
they could become an annotation that a Taxi policy is written against.

## Worked example

A billing database with a customer split across two tables, invoices that point at the customer, and
employees that point at their manager.

:::compare
```yaml title="In · Auto Ontology export (abridged)"
data_layer:
  databases:
    - id: db-1
      dialect: postgres
      schemas:
        - name: billing
          tables:
            - { id: t-cust, name: customers, pk: [cust_no] }
            - { id: t-ext,  name: customer_ext, pk: [customer_id] }
            - { id: t-inv,  name: invoices, pk: [inv_id] }
semantic_layer:
  terms:
    - id: term-cust
      name: Customer
      represents: [t-cust]
      columns_attributes:
        - { id: a-1, name: Legal Name, column_id: c-legal-name }
    - id: term-ext
      name: Customer Extension
      represents: [t-ext]
    - id: term-inv
      name: Invoice
      represents: [t-inv]
  concepts:
    - id: concept-1
      name: Customer
      term_ids: [term-cust, term-ext]
      keys:
        - id: key-1
          name: Customer ID
          column_ids: [c-cust-no, c-ext-customer-id]
  semantic_fks:
    - column_id: c-inv-cust-no
      concept_key_id: key-1
  sql_attributes:
    manual:
      - id: sa-1
        name: Recognised Revenue
        term_id: term-inv
        sql: SELECT SUM(CASE WHEN status_cd = 'P' …
```

```taxi title="Out · vocabulary package"
namespace acme.billing {
   [[ Identifies a customer. ]]
   @Source(id = "key-1", kind = "ConceptKey", certified = true)
   type CustomerId inherits Int

   @Source(id = "a-1", kind = "ColumnAttribute", certified = false)
   @Draft
   type CustomerLegalName inherits String
   type CustomerCountryCode inherits String
   type CustomerCreditLimit inherits Decimal

   type InvoiceId inherits Int
   type InvoiceAmountUsd inherits Decimal
   type InvoiceStatus inherits String

   type RecognisedRevenue inherits Decimal

   type EmployeeId inherits Int
   type EmployeeManagerId inherits EmployeeId
   type EmployeeName inherits String

   @Source(id = "concept-1", kind = "Concept", certified = true, synonyms = ["Client", "Account"])
   concept Customer {
      CustomerId,
      CustomerLegalName?,
      CustomerCountryCode?,
      CustomerCreditLimit?
   }

   concept Invoice {
      InvoiceId,
      InvoiceAmountUsd?,
      InvoiceStatus?,
      RecognisedRevenue?,
      billedTo
   }

   concept Employee { EmployeeId, EmployeeName?, reportsTo }

   [[ The customer an invoice was issued to. ]]
   relationship billedTo : Invoice -> Customer
   relationship reportsTo : Employee -> Employee?
}
```
:::

```taxi title="Out · bindings package"
import com.orbitalhq.jdbc.Table
import com.orbitalhq.jdbc.DatabaseService
import com.orbitalhq.jdbc.SqlQuery

namespace acme.billing.postgres {
   @Table(connection = "billing", schema = "billing", table = "customers")
   model Customer satisfies acme.billing.Customer {
      @Id cust_no : acme.billing.CustomerId
      legal_name : acme.billing.CustomerLegalName
      iso_country : acme.billing.CustomerCountryCode?
   }

   @Table(connection = "billing", schema = "billing", table = "customer_ext")
   model CustomerExtension satisfies acme.billing.Customer {
      @Id customer_id : acme.billing.CustomerId
      credit_limit : acme.billing.CustomerCreditLimit?
   }

   @Table(connection = "billing", schema = "billing", table = "invoices")
   model Invoice satisfies acme.billing.Invoice, acme.billing.billedTo {
      @Id inv_id : acme.billing.InvoiceId
      cust_no : acme.billing.CustomerId
      amount_usd : acme.billing.InvoiceAmountUsd
      status_cd : acme.billing.InvoiceStatus
   }

   @Table(connection = "billing", schema = "billing", table = "employees")
   model Employee satisfies acme.billing.Employee {
      @Id emp_id : acme.billing.EmployeeId
      full_name : acme.billing.EmployeeName
      manager_id : acme.billing.EmployeeManagerId?
   }

   @DatabaseService(connection = "billing")
   service BillingDatabase {
      table customers : Customer[]
      table customer_ext : CustomerExtension[]
      table invoices : Invoice[]
      table employees : Employee[]

      @SqlQuery(sql = "SELECT SUM(CASE WHEN status_cd = 'P' …")
      operation recognisedRevenue() : acme.billing.RecognisedRevenue
   }
}
```

The full version of this example compiles on `develop` with no errors, as does the query in
[how the output will be queried](#how-the-output-will-be-queried). The check declared stand-ins for
Orbital's two annotations, since the bare compiler doesn't have them.

Three things to notice:

- `Invoice` realises `billedTo`. `Employee` doesn't realise `reportsTo` ([G-01](#g-01)).
- Both `Customer` and `CustomerExtension` satisfy `Customer`, so `find { Customer[] }` will be
  refused as ambiguous ([G-06](#g-06)).
- None of it has been run in Orbital. Joining through a subtype such as `EmployeeManagerId` is
  untested there; the spike only ran the plain shared-type join.

## Packages

| Spec | Subject | Status |
|---|---|---|
| [K-01](#k-01) | Two packages: vocabulary and bindings | :status[proposed] |
| [K-02](#k-02) | One vocabulary namespace per database | :status[proposed] |
| [K-03](#k-03) | The annotations live in their own published package | :status[proposed] |
| [K-04](#k-04) | Drafts are published, and marked | :status[open] |

### K-01 · Two packages: vocabulary and bindings

:status[proposed]

The split follows Taxi's general rule: a `concept` models the logical, a `model` or `service` models
the physical, and both are written in terms of `type`.

- **Vocabulary** (logical): semantic types, concepts, relationships, enums. No connection names,
  table names or Orbital annotations. This is the package for TaxiHub. Anyone can bind another
  source to it: an API, a Kafka topic, a file.
- **Bindings** (physical): a model per table, and a service per database whose `table` declarations
  publish those models. It depends on the vocabulary and on Orbital's JDBC annotations. It names
  internal systems, so it would usually stay private.

Both are part of the result. The models can be queried directly today (`find { Customer[] }` on the
table's model); the concepts add a name for the entity that doesn't belong to any one table.

Auto Ontology being database-only limits the bindings package, not the vocabulary. That's the
point of exporting: the definitions stop being tied to SQL.

### K-02 · One vocabulary namespace per database

:status[proposed]

Auto Ontology scopes names by database, so two databases can each have a "Customer". The profile maps
each database to a namespace. Types the profile merges across databases ([M-10](#m-10)) go in a
namespace the profile names.

### K-03 · The annotations live in their own published package

:status[proposed]

`@Source` and `@Draft` are declared once, in a package the generated vocabulary depends on,
as the RDF importer does with `taxi/rdf-annotations`. The spike wrote them into every generated
package, which breaks as soon as a workspace has two.

Namespace `lang.taxi.formats.autoontology`, package `taxi/auto-ontology-annotations`.

It holds only what describes where a declaration came from. Anything Orbital has to act on, such as
SQL to run in the database, belongs with Orbital's connector annotations ([M-07](#m-07)), so every
importer and every hand-written schema uses the same one.

### K-04 · Drafts are published, and marked

:status[open]

Candidate: write everything, with `@Draft` on what nobody has certified, and let the profile restrict
the output to certified definitions. The spike did the first half. The risk is that a public package
of mostly LLM-written, unreviewed definitions looks more authoritative than it is. In the spike's
run, 14 of 21 types were drafts.

## Tooling

| Spec | Subject | Status |
|---|---|---|
| [T-01](#t-01) | `taxi import auto-ontology`, a Kotlin module | :status[proposed] |
| [T-02](#t-02) | Read Auto Ontology's own export | :status[proposed] |
| [T-03](#t-03) | Certification and synonyms come from the REST API | :status[proposed] |
| [T-04](#t-04) | A profile, a lock file and a report, as for RDF | :status[proposed] |
| [T-05](#t-05) | A general Ossie converter | :status[deferred] |
| [T-06](#t-06) | Publishing without a git repository | :status[open] |

### T-01 · `taxi import auto-ontology`

:status[proposed]

A new module, `auto-ontology-to-taxi`, beside `rdf-to-taxi`, and a second format for the existing
`taxi import` command. It follows that importer's shape: a profile in, packages, a report and a lock
file out. Per the CLI rules it needs smoke tests on both the Java and native builds, and it parses
YAML into typed classes, so the native build needs checking.

Putting it in the CLI means it works for anyone with an export file. A converter inside Auto Ontology
would need NVIDIA to accept it.

### T-02 · Read Auto Ontology's own export

:status[proposed]

Auto Ontology's own YAML (`format: auto_ontology`) is the input. Compared with its Ossie export:

| | Own export | Ossie export |
|---|---|---|
| Concepts and concept keys | Yes | No |
| Semantic foreign keys | Yes, pointing at a key | As joins between datasets |
| A term over several tables | Kept | One table kept, the others dropped |
| Nullability and uniqueness | Yes | No |
| Names | As written | Rewritten to `snake_case` |
| SQL attributes | Yes | As computed fields, per dialect |

The Ossie file also embeds the whole native document as a vendor extension so it can be read back,
which says the same thing: the native form is the complete one.

The cost is depending on a format NVIDIA can change without notice. It changed in November, when
Concepts were added. The reader accepts files with and without them ([M-02](#m-02)).

### T-03 · Certification and synonyms come from the REST API

:status[proposed]

Neither export carries them. The importer can be given the Auto Ontology URL and a token, and reads
`/api/terms` and each term's attributes for the flags and synonyms. Without that, it runs from the
file alone, treats everything as a draft, and says so in the report.

Asking NVIDIA to add both to the export is worth doing regardless ([asks](#asks-of-others)).

### T-04 · A profile, a lock file and a report

:status[proposed]

The profile holds what a person decides:

```hocon
source: { file: "auto_ontology-model.yaml", api: "https://ontology.acme.example" }
package: { organisation: "acme", version: "1.4.0" }
namespaces: { billing: "acme.billing", crm: "acme.crm" }
identities: [ { type: "acme.CustomerId", keys: ["crm.accounts.account_id", "billing.customers.cust_no"] } ]
names:      { "billing.invoices.cust_no": "billedTo" }
enums:      { "billing.invoices.status_cd": ["P", "O", "V"] }
measures:   { "Recognised Revenue": { grain: "acme.CustomerId" } }
include: all            // or: certified
sampleValues: false
```

The lock file records the Taxi name given to each Auto Ontology id. A later import takes names from
it, so rewording "Customer" to "Client" in Auto Ontology changes the docs and not the published type
name. The importer reports renames, removals and anything that breaks consumers, and exits non-zero
on a breaking change unless told to allow it. `rdf-to-taxi` already has this (`NameLock`); it should
be shared, not copied.

The report lists what was left out and why: custom analyses, columns with no attribute, measures
with no grain, foreign keys that needed a name.

### T-05 · A general Ossie converter

:status[deferred]

Reading Ossie itself would reach every tool with an Ossie converter, not only Auto Ontology: dbt,
Snowflake, Databricks, Tableau, Power BI and two dozen more. And Taxi as an Ossie converter, in
`apache/ossie-converters`, would put Taxi in that list.

It's deferred because it's a different design. Ossie's semantic model is datasets, fields, metrics
and joins; its ontology is fact-based with n-ary relationships; and it's an unreleased draft that's
changing quickly. It deserves its own note once the Auto Ontology importer has shown what the
mapping looks like.

### T-06 · Publishing without a git repository

:status[open]

`taxi publish` for TaxiHub (the note `taxi-publish-to-taxihub.md`, not yet on `develop`) is designed
around a tagged git commit that the hub clones. A person exporting from Auto Ontology's UI may not have a repository for
the output, and for them "publish" is three git steps and a public remote. Is that acceptable for a
first version, or does a generated package need a path that uploads?

## Gaps

| Spec | Gap | Where | Status |
|---|---|---|---|
| [G-01](#g-01) | A relationship can't be realised by naming the field that holds the key | Language | :status[open] |
| [G-02](#g-02) | Synonyms: a type alias where the name is unique, an annotation otherwise | Importer | :status[proposed] |
| [G-03](#g-03) | No measure | Language, Orbital | :status[open] |
| [G-04](#g-04) | The bindings package needs Orbital's annotations as a package | TaxiHub, Orbital | :status[open] |
| [G-05](#g-05) | `taxi publish` to TaxiHub isn't built | CLI | :status[proposed] |
| [G-06](#g-06) | An entity split across tables can't be the target of a `find` | Language, Orbital | :status[open] |

### G-01 · Realising a relationship by key

:status[open]

Auto Ontology's joins are all by key: an invoice row holds a customer's id, not a customer. The
ontology spec defers saying so directly (`cust_no : CustomerId satisfies billedTo`, "reference
realisation", R12), waiting on a design for concept identity.

Without it, a row can still realise a relationship "flat": the row is the pair, and it counts as
holding a `Customer` because it has everything `Customer` requires. With only the key required
([M-02](#m-02)), that covers the common case. Compiled on `develop`:

| Case | Result |
|---|---|
| One foreign key to another concept: `model Invoice satisfies Invoice, billedTo` | **Compiles.** Realised flat. |
| The same, if `Customer` also required `CustomerLegalName` | Error: "Invoice does not realise billedTo: its target is Customer (exactly one), and no field holds it." |
| Two foreign keys to one concept: a flight's `origin_id` and `destination_id`, realising `departsFrom` and `arrivesAt` | Error, the same message for each. Neither field is an `AirportId`; each is a subtype of it. |
| A table that points at itself: `model Employee satisfies Employee, reportsTo` | **Compiles, and shouldn't be used.** The row is both ends, and nothing says the target end is `manager_id` and not `emp_id`. |
| Naming the field: `cust_no : CustomerId satisfies billedTo` | Error: "its type is not a model that satisfies Customer". This is R12. |

So the importer realises a relationship only in the first case, and leaves the others declared,
unrealised and reported. Those are the cases reference realisation is for: the field has to be named,
because the type alone doesn't pick it out.

Auto Ontology is a useful input to the concept identity design. Its Concept key is exactly "the type
that identifies this concept", and a semantic foreign key is exactly "this field refers to that
concept by its key".

### G-02 · Synonyms

:status[proposed]

Auto Ontology keeps synonyms on a term, as free text ("Client", "Registered name"). A type alias can
carry one, and unlike an annotation it does something: a query can use the name, and the catalog and
TaxiHub find it.

```taxi
concept Customer { CustomerId, CustomerLegalName? }
type alias Client as Customer
```

This compiles on `develop`, and so does `find { Client[] }`. So the importer writes a synonym as an
alias of the term's concept when it can, and keeps it in `@Source` and reports it when it can't:

- **Two terms share a synonym.** "Account" on both `Customer` and `LedgerAccount` can't be one name.
  Neither gets the alias.
- **The synonym isn't a usable name**, or clashes with a type that already exists.
- **An alias says "the same thing", and a synonym may only mean "often called".** Auto Ontology has
  no certified flag for synonyms, so an LLM's suggestion would become a public name. The candidate
  rule is to write aliases only for terms whose name is certified; the profile can widen that.

Alias names go in the lock file like any other, so a published one doesn't change.

One thing found on the way: `model CustomerRow satisfies Client` is refused ("it is not a concept or
a relationship"), although `Client` is an alias of one.

### G-03 · Measures

:status[open]

A measure is an aggregate with a grain. Taxi can name its result type and Orbital can run it as an
`@SqlQuery` operation, but only once someone fixes the grain, and the SQL is tied to one dialect.
Ossie has made measures first-class. Whether Taxi needs the same is a larger question than this
importer.

The smaller, nearer piece is in Orbital: act on `@SqlQuery` when it's on a type, and not only on an
operation, so the JDBC connector puts the expression in the `SELECT` it sends. No new annotation is
needed. Auto Ontology's SQL fragments are the first thing that needs it, and an Ossie converter would
be the second ([M-07](#m-07)). Three things to settle there:

- **Which table.** A fragment names columns, so it only means something against one table. A field
  of that type on a table's model gives it one. A fragment with no such field has nowhere to run.
- **Aggregates.** `amount_usd * fx_rate` is true of one row and fits a field. `sum(amount)` isn't,
  and needs a grouping; it's the measure question above again.
- **Two sources, one type.** A type carries one `@SqlQuery`. If two databases work the same measure
  out differently, the SQL has to go on each model's field instead. That also compiles today.

### G-04 · Orbital's annotations as a package

:status[open]

The bindings package imports `com.orbitalhq.jdbc.Table` and its neighbours. The bare compiler doesn't
have them, so the spike's bindings package doesn't compile outside Orbital, and TaxiHub couldn't host
it. If Orbital's connector annotations were a package on TaxiHub, the bindings package would declare
a dependency like any other. I haven't checked whether one already exists.

### G-05 · `taxi publish` to TaxiHub

:status[proposed]

The last step of the flow depends on the publish design, which is proposed and not built.

### G-06 · Finding an entity that is split across tables

:status[open]

The spec resolves `find { Customer[] }` to one satisfying model. If more than one can be reached, the
query is refused as ambiguous (spec §2, `QUERY_CONCEPT_AMBIGUOUS`). In the worked example `customers`
and `customer_ext` both satisfy `Customer` and both are plain tables, so both can be reached.

This is the case Auto Ontology's Concept exists for: several tables, one entity, one key. The same
thing happens when an entity is in two databases ([M-10](#m-10)), which is the case Orbital is for.
What "reachable" means is still open in Orbital's design (its D-01), so this is the time to raise it.

Two ways out:

- **In the importer.** One table per concept declares `satisfies`; the profile names it. The others
  keep the key type, so `find { Customer[] } as { CustomerCreditLimit }` still reaches `customer_ext`
  by `CustomerId`. It works with the design as it stands, but drops a statement Auto Ontology makes
  (that `customer_ext` is a `Customer`), and Auto Ontology doesn't say which table is the main one.
- **In the language.** Models that satisfy the same concept and share its key are parts of one
  entity, and a `find` on the concept reads them together by key. This needs concept identity, the
  same design [G-01](#g-01) waits on.

The importer writes `satisfies` on every table of the concept, because it's true, and the report
lists each concept with more than one. The profile can name one table to carry it alone, for people
who need `find` on that concept before the language answers this.

## Design friction

Auto Ontology wasn't designed for sharing an ontology widely, and parts of how it's built make that
hard. These aren't gaps in Taxi. They limit what any tooling around Auto Ontology can do, and they're
worth raising with NVIDIA.

The short version: we can take an ontology out of Auto Ontology, package it, version it and publish
it. Auto Ontology will hold a shared ontology if one is pushed in, but it won't decide to use one.
The matching has to be done outside it ([F-01](#f-01)).

| Spec | Friction | Status |
|---|---|---|
| [F-01](#f-01) | It won't choose a concept that already exists | :status[open] |
| [F-02](#f-02) | A term needs a table | :status[open] |
| [F-03](#f-03) | One store, one document, one set of names | :status[open] |
| [F-04](#f-04) | Each database is separate | :status[open] |
| [F-05](#f-05) | The export carries the physical catalog | :status[open] |
| [F-06](#f-06) | The export format has no name, no version, and leaves things out | :status[open] |

### F-01 · It won't choose a concept that already exists

:status[open]

This is the main one. Say FIBO is imported to Taxi, published, and written back out in Auto
Ontology's format. Auto Ontology still won't pick FIBO's `Bond` for a newly found `bonds` table.

- When it names a table, the model sees that table, its columns, their descriptions and a summary of
  the domain. It isn't shown the terms already in the store (`semantic/term_extractor.py`).
- If the name it picks already belongs to a term for another table, it moves to a more specific name
  rather than share the term (`dal/terms.py`: "instead of sharing its Term"). Each table gets a term
  of its own.

So Auto Ontology never makes the match itself. But its store can hold the result of a match made
somewhere else, and that gives three workarounds. They come from reading the code. None has been
run.

We don't plan to build on them:

- A term that represents several tables is tested by NVIDIA for import and export, but the compiler
  never makes one. How the rest of the pipeline and the agent treat it is unknown.
- The domain summary file is undocumented.
- Steering a name through a description is a matter of chance.
- Writing back makes two copies of the ontology that have to be kept in step. An import replaces
  what is there by default, so an edit made in Auto Ontology since the last export is lost.

The preferred direction is to extend Auto Ontology so it can import an existing ontology and match
its own terms to it. That design is in
[Letting Auto Ontology use an existing ontology](./auto-ontology-reference-ontologies.md).

**1. Make the match outside, and import it.**

- Compilation only names tables that have no term (`fetch_all_tables_without_term`). A term that was
  imported is left alone on every later run. This is why a re-run gives the same names.
- An imported term can list several tables under `represents`, and they can be in different
  databases. The store, the term list and the import all handle this. Only the compiler never
  produces it. So one `Customer` term for a CRM table and a billing table can be pushed in.
- Import matches on ids, so importing the same document again updates the terms it made before.

The flow is: Auto Ontology compiles and finds the terms. We export them, match each one to a core
Taxi term, rename and merge the terms to fit, and import the result. Auto Ontology does the
discovery. The matching is a tool of ours.

**2. Steer the names before compiling.** The naming prompt includes the table's description, each
column's description, and a domain summary. All three can be set first.

- Descriptions can be written through the API (`PATCH /api/nodes/{id}`), or come from comments in
  the database. A description that says "Legal entity, also known as customer" will usually give
  that name, and "also known as" is picked up as a synonym.
- The domain summary is read from `.semantic_summaries/<database>.json`, and its `core_entities`
  list goes into the prompt. Nothing in Auto Ontology writes this file, and it isn't documented.
  Only the first 12 entries are used.

This only makes a name more likely. Two tables steered to the same name still get two terms, the
second with the table name added.

**3. Rename afterwards.** `PATCH /api/terms/{id}` sets a term's name and marks it certified. This
works for one table per name. Term names are unique across the store, so two terms can't both be
renamed to `Customer`. They have to be merged into one term, which only the import can do.

What the workarounds don't cover:

- A core term with no table can be imported but is hidden. Terms without a table are left out of
  every list ([F-02](#f-02)).
- Concepts stay inside one database. The import refuses to merge concepts across databases, the same
  as the compiler ([F-04](#f-04)).
- The Ossie export keeps one table of a term that represents several, and drops the rest.
- We haven't checked how the question-answering agent treats a term that represents several tables.
- A table added after the import is named from scratch, so the match has to be run again.

Its README lists "connect existing ontologies and semantic models" as a goal, so NVIDIA probably
wants this.

### F-02 · A term needs a table

:status[open]

A term is the business name of one or more tables, and an attribute is the business name of a
column. A term with no table can be stored but is never shown. There is no class hierarchy: the
naming prompt tells the model not to propose is-a, part-of or role relationships. A shared
vocabulary such as FIBO is mostly concepts without tables, arranged in a hierarchy, so most of it
has nowhere to go. Only the terms that match a table can be used.

### F-03 · One store, one document, one set of names

:status[open]

There are no namespaces, packages, versions, or references from one file to another. Term names are
unique across the whole instance, and SQL attribute names too. Two teams can't both have an
"Account". Importing several files piles them into the one store.

### F-04 · Each database is separate

:status[open]

Merging concepts across databases is refused in code, and so is a foreign key from one database to
another. Two databases that both hold customers get two unrelated `Customer` concepts, and nothing
can say they're the same. This is why [M-10](#m-10) has to state it in the profile.

### F-05 · The export carries the physical catalog

:status[open]

One file holds the databases, schemas, tables, columns and sample values together with the business
terms, and terms refer to tables by id. There's no export of the business terms alone. Publishing the
file as it is publishes someone's internal table names and samples of their data. That's the reason
this design writes a separate vocabulary package ([K-01](#k-01)), and the obstacle to publishing
Auto Ontology's own output directly.

### F-06 · The export format has no name, no version, and leaves things out

:status[open]

The format is the internal model written as YAML. It has no version field, and it changed in
November when Concepts were added. Certification and synonyms aren't in it ([T-03](#t-03)).
NVIDIA's documentation only describes the Ossie export, which loses more ([T-02](#t-02)).

## Asks of others

- **NVIDIA:** the items under [design friction](#design-friction). In rough order of value: let
  compilation reuse terms that already exist ([F-01](#f-01)); an export of the business terms without
  the catalog ([F-05](#f-05)); certification and synonyms in the export, with a version
  ([F-06](#f-06), the spike's AO6).
- **Orbital and Taxi:** take [G-06](#g-06) into the open question of what "reachable" means for a
  concept, and [G-01](#g-01) into concept identity. Auto Ontology gives both a concrete case.
- **Orbital:** confirm a join through a type that inherits a key type ([M-05](#m-05)). The spike's
  own findings also stand, in particular a renamed column coming back as null with no error (O6),
  which is how drift would show up before a regenerate.

## Order of work

1. The importer: [M-01](#m-01) to [M-06](#m-06), [M-09](#m-09), [M-10](#m-10), with the profile, lock
   file and report. Relationships are realised where a table has one foreign key to another concept
   ([G-01](#g-01)). This reproduces the spike's result from Auto Ontology's own data, with less in the
   hand-written profile.
2. The annotations package, and the generated vocabulary published to a TaxiHub instance by hand.
3. Run the spike's checks against the new output in Orbital, including a self-referencing table.
4. When Orbital follows relationships (its Q-01 and Q-06), run the concept query from
   [how the output will be queried](#how-the-output-will-be-queried) against the same data.
5. Decide [G-01](#g-01) and [G-06](#g-06) with the concept identity design, then realise the
   remaining relationships.
6. Measures ([M-07](#m-07), [G-03](#g-03)) and the Ossie converter ([T-05](#t-05)), each as its own note.
