---
title: Letting Auto Ontology use an existing ontology
description: A proposed change to NVIDIA Auto Ontology so it can import an ontology that already exists and match the terms it discovers to it. Covers the state of the codebase, the design, the tests to write first, and what it unlocks.
status: proposed
updated: 2026-12-02
tags: [ontology, auto-ontology, interop]
---

> [!NOTE]
> Nothing on this page is built. It's a design for a change to Auto Ontology, not to Taxi. It comes
> from reading Auto Ontology's source at commit `ee42eff6`. Nothing here has been run.

## Summary

Auto Ontology builds a vocabulary for each database from nothing. It can't use one that already
exists ([F-01](./auto-ontology-to-taxi.md#f-01) in the Taxi interop note). That keeps every database
in its own vocabulary, which limits its value across an enterprise.

This note proposes a change to Auto Ontology that fixes that:

- An existing ontology is imported as a **reference ontology**: a named, versioned list of terms and
  attributes that aren't tied to any table.
- A new step, run after compilation, **matches** each discovered term and attribute to a reference
  term or attribute, or to none.
- A match is a suggestion until a person certifies it, like everything else Auto Ontology produces.
- Matches are exported, shown to the question-answering agent, and searchable across databases.

The reference ontology arrives in Auto Ontology's own format. Where it came from is not Auto
Ontology's concern. Writing a Taxi package out in that format is a Taxi concern, and isn't covered
here.

```mermaid
flowchart LR
  src[Existing ontology: FIBO, a glossary, another instance] -->|Auto Ontology format| imp[Import]
  imp --> ref[Reference ontology]
  db[(Database)] --> comp[Compile, unchanged]
  comp --> terms[Discovered terms and attributes]
  ref --> match[Match step]
  terms --> match
  match --> sug[Suggested matches]
  sug -->|person certifies| cert[Certified matches]
  cert --> exp[Export]
  cert --> agent[Question-answering agent]
  cert --> find[Search across databases]
```

Nothing changes for a deployment that doesn't import a reference ontology. That matters for
NVIDIA, who measure every change against their benchmarks.

## The state of the codebase

It's a young, fast-moving, well-kept codebase. A change like this is practical to make test-first.

| | |
|---|---|
| Age and pace | First commit April 2026. About 1,400 commits, 184 of them in the last 60 days. Version 1.3.0. |
| People | 22 authors in the last 90 days. |
| Size | About 72,000 lines of Python and 44,000 lines of Python tests, in 161 test files. A separate TypeScript frontend. |
| Licence | Apache-2.0. Commits must be signed off (DCO). |
| Tests | `pytest`. Pure logic is tested with no database. Store code is tested against a real Postgres with pgvector, started in Docker. Model calls are replaced with `unittest.mock`. |
| Schema changes | Alembic migrations. CI fails if the schema and migrations disagree. |
| API changes | The OpenAPI spec is committed. CI fails if it drifts from the code. |
| Review | A code owner must approve. An automated reviewer comments on every pull request. |
| Larger changes | The contributing guide asks for an issue with the proposed design first. |

Three things in the code make this change easier than it sounds:

- **A term can already represent tables in several databases.** The store allows it, and NVIDIA
  test the import and export of it (`test_a_cross_database_term_stays_importable`).
- **Imports already match on stable ids.** Importing the same document twice updates what the first
  import made. The reference import can reuse this.
- **Compilation is already a series of steps.** Naming is followed by steps for term families,
  concepts and joins. A match step fits the same pattern.

Two things make it harder:

- **The naming step runs once per table.** Compilation skips any table that already has a term. So a
  change inside the naming step would never reach a store that's already compiled. This is the main
  reason matching is its own step ([X-03](#x-03)).
- **The Ossie converter is a separate project** (`apache/ossie-converters`). Carrying matches through
  an Ossie export is a change there, not here.

## What NVIDIA are planning

Read from their README, architecture doc and public issues on 2 Dec 2026. A plan that isn't written
down publicly wouldn't show up here.

The README lists "connect existing ontologies and semantic models" as a goal. Their architecture doc
says where that happens today: the Ossie import. That import brings in a finished model of specific
tables. It doesn't affect how any other table is named. No issue or branch covers a shared
vocabulary, matching to existing terms, or terms across databases.

Their open work is about keeping one ontology trustworthy. It's tracked in issue #661, and it
touches this design in five places:

| Their work | What it is | What we do about it |
|---|---|---|
| #268 Versions | Each published ontology gets a stable version id. Reviewed versions are promoted in one step. First slice: one source. | A match belongs to the ontology it's in, so it's versioned with it. We add no version scheme of our own for discovered terms ([X-10](#x-10) is about the reference ontology only). |
| #269 Curation | Split and merge terms, change which tables a term represents, with history. | Matches must follow a split or merge ([X-11](#x-11)). |
| #573 Certification at answer time | An open pull request that makes the agent use certified definitions. | [X-08](#x-08) follows the same rule: only certified matches reach the agent. |
| #267 Import conflicts | An import whose ids or names clash returns a server error. | The reference import reports a clash as a clear client error, and tests it (V-20). |
| #254 Term isolation | Each generated term belongs to one table, and candidates stay inside their database. They treat this as current, deliberate behaviour. | We keep it. Matching links terms; it doesn't merge them ([X-06](#x-06)). |

Two more that matter less: #682 (their pinned Ossie converter only accepts Ossie 0.2) and #527
(grounding compilation in documentation, which is the same idea as this one with documents as the
source).

So this fills a gap in a goal they've published, and nobody there appears to be working on it. It
overlaps their curation and versioning work, so it should be shown to them early
([Q-05](#q-05)).

## Words used here

| Word | Meaning |
|---|---|
| Reference ontology | A named, versioned set of reference terms, imported from outside. |
| Reference term | A business concept in a reference ontology, such as `Legal Entity`. It has no table. |
| Reference attribute | A property of a reference term, such as `Legal Name`. It has no column. |
| Match | A link from a discovered term to a reference term, or from a discovered attribute to a reference attribute. |

## Design

| Spec | What | Status |
|---|---|---|
| [X-01](#x-01) | Reference ontologies are stored apart from discovered terms | :status[proposed] |
| [X-02](#x-02) | They're imported in Auto Ontology's format | :status[proposed] |
| [X-03](#x-03) | Matching is its own step, after compilation | :status[proposed] |
| [X-04](#x-04) | How one term is matched | :status[proposed] |
| [X-05](#x-05) | A match is a suggestion until certified | :status[proposed] |
| [X-06](#x-06) | Matching doesn't rename anything | :status[proposed] |
| [X-07](#x-07) | The export carries matches | :status[proposed] |
| [X-08](#x-08) | The agent can be asked in reference vocabulary | :status[proposed] |
| [X-09](#x-09) | Search across databases by reference term | :status[proposed] |
| [X-10](#x-10) | Replacing a reference ontology with a new version | :status[proposed] |
| [X-11](#x-11) | Matches follow a term that is merged, split or removed | :status[proposed] |

### X-01 · Reference ontologies are stored apart from discovered terms

:status[proposed]

Four new tables. Nothing existing changes.

| Table | Holds |
|---|---|
| `reference_ontology` | Name, version, description. The name is unique. |
| `reference_term` | Name, description, synonyms, the ontology it belongs to, and the id it was imported with. |
| `reference_attribute` | Name, description, datatype, and the reference term it belongs to. |
| `reference_match` | The discovered term or attribute, the reference term or attribute, a status, who set it and when. |

Why not put reference terms in the existing `term` table? It would work: that table has a `source`
column, and every read filters on `source = 'semantic'`. But a term with no table is hidden from
every list today, attributes can't exist without a column, and one read that forgets the filter
would leak reference terms into the agent. New tables can't affect existing behaviour.

Names are unique inside one reference ontology, not across them. Two ontologies can both define
`Customer`.

### X-02 · They're imported in Auto Ontology's format

:status[proposed]

The existing import route takes the document. A new top-level section holds the reference ontology:

```yaml
reference_ontology:
  name: acme-core
  version: 2.1.0
  description: Acme's core business vocabulary
  terms:
    - id: acme.party.LegalEntity
      name: Legal Entity
      description: A person or organisation that can enter into a contract.
      synonyms: [Counterparty, Customer]
      attributes:
        - id: acme.party.LegalName
          name: Legal Name
          description: The registered name of the legal entity.
          datatype: text
```

- A document can hold a reference ontology, a model of a database, or both.
- Ids are chosen by whoever writes the document, and must stay the same between versions. They're
  how a later import finds the same term.
- The import is one transaction, like today. A bad document changes nothing.
- A clash is refused with a clear error that lists every problem: a blank name or id, an id used
  twice, a name used twice in the ontology.
- Term and attribute ids share one set within an ontology. An attribute can move to another term
  between versions and keep its matches.
- The import's existing `replace` setting applies. With it on, the document is the new version: terms
  are updated, added and removed to fit ([X-10](#x-10)). With it off, the import only adds. This
  matters because an import that doesn't replace needs only view permission.
- A reset of a database, or of everything, leaves reference ontologies in place. They're an input,
  like tags and zones, and nothing would rebuild them.
- Reference term vectors are kept apart from the ones the agent searches, so the agent can't find a
  reference term as if it were a table, and a reset doesn't wipe them.
- Reference terms have to be embedded before they can be matched. The existing import already
  embeds terms, and the reference import does the same. This part is built with the match step,
  which is the first thing to use it.

### X-03 · Matching is its own step, after compilation

:status[proposed]

Matching runs as a separate step, not inside the naming step. Four reasons:

- It works on a store that's already compiled. The naming step never runs again for a table that has
  a term.
- It can be run again when a new version of a reference ontology is imported.
- The naming prompt doesn't change, so benchmark scores without a reference ontology can't move.
- It can be tested alone.

It runs at the end of compilation, and on demand through a new route. With no reference ontology
imported it does nothing.

It looks at every discovered term and attribute that has no certified match. It never touches a
match a person has decided.

It doesn't ask about the same term twice. Compilation also runs every 24 hours, and a model call per
term on every run would be wasteful. So each check is recorded. A term is checked again only when the
reference ontology has changed since, or when a person asks for a fresh run.

### X-04 · How one term is matched

:status[proposed]

1. **Find candidates.** Search the reference terms by embedding, using the discovered term's name,
   description and synonyms. Add any reference term whose name or synonym equals the discovered
   term's name. Keep the best few.
2. **Ask the model.** Show it the table, its columns, the discovered term, and the candidates with
   their descriptions. It answers with one candidate or "none". "None" is the right answer when
   unsure.
3. **Check the answer.** An answer that isn't one of the candidates shown is thrown away.
4. **Match the attributes.** Only if the term matched. Each discovered attribute is offered the
   attributes of the matched reference term, and is matched to one or to none, in a single model
   call per table.

If the model call fails, the term isn't recorded as checked, so the next run tries again.

A term has at most one match in each reference ontology. Two discovered terms can match the same
reference term. That's the point: a `customers` table in the CRM and a `clients` table in billing
both match `Legal Entity`.

A wrong match is worse than no match. So the step prefers "none", and every match starts as a
suggestion ([X-05](#x-05)).

### X-05 · A match is a suggestion until certified

:status[proposed]

A match has one of three states:

| State | Meaning | Changed by the match step? |
|---|---|---|
| Suggested | The step proposed it. | Yes. Replaced on the next run. |
| Certified | A person confirmed it, or set it by hand. | No. |
| Rejected | A person said no. | No. It isn't proposed again. |

This follows how Auto Ontology already treats names, descriptions and concepts: generated first,
certified by a person. Rejections are kept so the same wrong suggestion doesn't come back.

A match can also be set by hand through the API, with no suggestion first. That covers the case
where the mapping is already known.

### X-06 · Matching doesn't rename anything

:status[proposed]

A matched term keeps the name Auto Ontology gave it. The reference name is shown beside it.

Renaming looks attractive, but term names must be unique across the whole store. Two tables that
match `Legal Entity` can't both be called that. The second would get the table name added, which is
worse than what it had.

Whether a certified match should offer its name and description as a suggestion is an open question
([Q-02](#q-02)).

### X-07 · The export carries matches

:status[proposed]

Each exported term and attribute gains its matches:

```yaml
terms:
  - id: 7f3a…
    name: Client
    represents: [tbl-41]
    matches:
      - ontology: acme-core
        version: 2.1.0
        id: acme.party.LegalEntity
        status: certified
```

- The export carries the reference to the term, not a copy of the reference ontology.
- Importing a document with matches needs the reference ontology to be there already. A match to an
  ontology or term that isn't there is skipped and reported, not an error. The import already treats
  unknown table references this way.
- The Ossie export drops matches until the converter project supports them.

### X-08 · The agent can be asked in reference vocabulary

:status[proposed]

When the agent searches the semantic layer, a certified match makes the discovered term findable by
the reference term's name and synonyms. A user can ask about "legal entities" and reach the
`clients` table.

- Only certified matches are used. A suggestion that might be wrong doesn't reach the agent.
- The term's search text already includes its own synonyms. The reference name and synonyms are
  added to the same text.
- The agent still writes all the SQL, against one database. This changes what it can find, not what
  it can do.

### X-09 · Search across databases by reference term

:status[proposed]

A new read: given a reference term, list every discovered term matched to it, with its database and
tables. The same for a reference attribute and columns.

This answers "where do we hold legal entities?" across every connected database. Auto Ontology has
no way to answer that today, because each database's vocabulary is separate. It's exposed through the
API and as a read-only tool on the MCP server.

Auto Ontology still won't query across databases. It refuses a query that names two. This is
discovery only.

### X-10 · Replacing a reference ontology with a new version

:status[proposed]

Importing a reference ontology with a name that's already there replaces it:

- A term with the same id is updated. Its matches are kept.
- A new term is added. The next match run can use it.
- A term that's gone is removed. Its suggested matches are removed. Its certified matches are
  removed too, and the import response lists them, so a person's decision is never lost silently.

Two versions of one ontology aren't held side by side. That keeps the first version small
([Q-04](#q-04)).

### X-11 · Matches follow a term that is merged, split or removed

:status[proposed]

Terms change after they're matched. Compilation can be reset, and NVIDIA plan to let people merge
and split terms (#269).

- **Removed.** A term's matches are removed with it.
- **Merged.** The surviving term keeps its own matches and takes the other term's. If both have a
  certified match to different reference terms in one ontology, both are kept as suggestions and a
  person decides.
- **Split.** Each attribute keeps its match. The new term starts with no match of its own.
- **Reset.** Resetting a database's semantic layer removes suggested matches. Certified matches are
  kept if NVIDIA's work on keeping certified edits through a reset (#259) has landed, and follow
  whatever rule that work sets.

Merge and split don't exist yet, so only "removed" and "reset" can be built and tested now.

## What doesn't change

- Naming, concepts, joins and SQL attributes work as they do now.
- A term still belongs to its tables. Reference terms are never the agent's source for SQL.
- Concepts stay inside one database.
- With no reference ontology imported, no new code path runs.

## Tests to write first

Test-driven development is normal in Python, and this codebase is set up for it. The tests fall
into the same three kinds the project already has.

| Spec | Kind | Test |
|---|---|---|
| V-01 | Store | Importing a reference ontology creates its terms and attributes. |
| V-02 | Store | Importing it twice changes nothing the second time. |
| V-03 | Store | A document that fails part-way leaves nothing behind. |
| V-04 | Store | Two reference ontologies can both hold a term called `Customer`. |
| V-05 | Store | Reference terms don't appear in the term list, the term count or the agent's search. |
| V-06 | Pure | The match step throws away an answer that wasn't one of the candidates. |
| V-07 | Pure | "None" from the model produces no match. |
| V-08 | Pure | Attributes are only matched when their term matched. |
| V-09 | Store | Two terms in two databases can match the same reference term. |
| V-10 | Store | A certified match survives a match run. |
| V-11 | Store | A rejected match isn't proposed again. |
| V-12 | Store | A suggested match is replaced when a run picks a different term. |
| V-13 | Store | With no reference ontology, the match step makes no model call. |
| V-14 | Store | An export carries matches, and importing it restores them. |
| V-15 | Store | Importing a match to a missing reference term skips it and reports it. |
| V-16 | Store | A new version keeps matches to terms that stayed, and reports certified matches to terms that went. |
| V-17 | Store | A certified match makes a term findable by the reference name. A suggested one doesn't. |
| V-18 | Store | The search by reference term returns terms from every database. |
| V-19 | API | A user without edit permission on a term can't certify its match. |
| V-20 | API | A reference import whose ids or names clash is refused with a clear error, not a server error. |
| V-21 | Store | Removing a term removes its matches. A scoped reset removes suggested matches only for that database. |

"Pure" tests need no database and no model. "Store" tests run against Postgres, with the model call
replaced. None of them calls a real model.

One thing tests can't show is whether the matches are any good. That needs a small evaluation: a few
databases, a reference ontology, and the right answers written by hand. NVIDIA's separate evaluation
project (`auto-ontology-eval`) is the natural home for it.

## Progress

On the branch `feat/reference-ontologies`, cut from NVIDIA's `main` on 1 Dec 2026. It's pushed as
one commit to the fork `orbitalapi/auto-ontology`. Nothing has gone to NVIDIA's repository.

| Step | State |
|---|---|
| 1. Store and import | Built. 49 new tests. NVIDIA's suite still passes. |
| 2. The match step | Built. 49 more tests. |
| 3. Export and re-import | Built. 28 more tests. |
| 4. The agent and the cross-database search | Built. 37 more tests. Search quality with a real model is unknown. |
| 5. API routes and permissions | Built. 80 more tests. |
| 6. The web UI | Not started. |
| 7. Evaluation | First trial run on 8 Dec 2026. It works end to end but suggests too many wrong matches. See below. |

After step 5, NVIDIA's suite plus ours is 4,244 passing tests, up from 4,002.

What step 2 settled:

- **Checks are recorded per term and ontology.** Each reference ontology has a revision number that
  goes up whenever an import changes it. A term is checked again when that number has moved.
- **Reference vectors have their own collection.** Nothing that searches today reads it, and no reset
  touches it.
- **Only reference terms are embedded.** Attributes are offered from the matched term, so they need
  no search.
- **Attributes are matched in one model call per term.**
- **Setting a match by hand replaces the term's other match in that ontology.**
- **A reset of a database removes its matches, certified ones included.** They go with the terms.
  Keeping them waits on NVIDIA's own work on keeping certified edits through a reset (#259).

What step 3 settled:

- **All three states are exported**, so a rejection is remembered after a round trip.
- **A person's decision wins on import.** If the store has a certified or rejected match and the
  document disagrees, the stored one is kept and the difference is reported.
- **A match that can't be found is skipped and listed**, with the reason: no such ontology, or no
  such term in it.
- **A document that gives one term two matches in one ontology is refused.**
- **Matches are taken out before an Ossie export.** The Ossie converter would otherwise embed them
  in its output unread.

What step 4 settled:

- **What the agent's search text gains.** A term with a certified match to `Legal Entity` (synonym
  `Counterparty`) is embedded as "Term: Client. A business that buys from us. Reference term: Legal
  Entity (Counterparty)." With no certified match the text is exactly what it is today, and a test
  pins that.
- **What the agent reads.** A table whose term has a certified match shows one more line:
  `Reference term: Legal Entity (acme-core)`.
- **Vectors are kept in step.** Certifying, rejecting, importing a match, or renaming a reference
  term re-embeds the discovered terms it affects.
- **Coverage is readable.** For an ontology: how many discovered terms match each reference term.
  For a database: how many of its terms are certified, suggested or unmatched.
- **The glossary's text search isn't changed.** Finding a term there by a reference name would mean
  showing reference names as the term's own synonyms. It's left for later ([X-09](#x-09) covers the
  need in a different way).
- **One small cost without an ontology.** Each time a term is embedded, one database read looks for
  certified matches. So "no new code path runs" isn't strictly true. The embedded text is still
  unchanged.

What step 5 settled:

- **Routes.** List reference ontologies and their terms. Read, set, certify, reject and remove a
  match on a term or an attribute. Ask where a reference term or attribute is held. Start a match run
  and read its status. Delete an ontology, and rebuild its vectors.
- **No route creates or edits a reference ontology.** That only happens by importing a document.
- **Who can decide a match.** Whoever can edit the term, by the same rule as editing its name.
- **Importing a reference ontology, or a certified or rejected match, needs edit permission.** Before
  this, an import that doesn't replace needed only view permission.
- **A match run happens in the background.** It's refused while a compilation is running, because
  compilation runs the same step.
- **Zones aren't applied in the routes.** Auto Ontology's own routes stopped using zones to decide
  access, so these follow suit. The reads underneath do support it.

Still to do before a browser can use any of this:

- A gateway handler in the frontend for each new route. That's where Auto Ontology checks
  permissions for browser calls.
- The frontend's generated API client, which needs Node.
- A read-only tool on the MCP server for "where is this held?".
- The skills pages that document the write API.

Known limits of what's built:

- Run status is kept in memory. It's lost on restart.
- An attribute's match can be decided only by someone with the edit role, not by the term's owner
  group. That copies what Auto Ontology does today for attribute edits.
- A reset of a database removes certified matches with its terms.

### The first trial with a real model

Run on 8 Dec 2026 against Wide World Importers, with NVIDIA's default models and a 15-term
reference ontology written for the trial. Three of its terms have nothing to match in the data.

- Import, embedding, compilation, the match step, certifying a match, coverage and "where is this
  held?" all worked on the first run.
- Compilation produced 57 terms from 51 tables. The match step took 105 seconds of the 478.
- It suggested a reference term for 35 of the 57. By my reading about 21 are right and 14 are wrong.
- Right: Customer to Legal Entity, Supplier to Vendor, Stock Item to Sellable Item, Invoice to Bill,
  City to Municipality, People to Worker. None of these share a word.
- Wrong: State Province to Sellable Item, Vehicle Temperature Reading to Sales Order Line,
  Application Settings to Marketing Campaign, Invoice Line to Sales Order Line when Bill Line was
  available.
- It suggested 48 attribute matches. Where the term match was right they're mostly right. The
  misses are near neighbours, such as Extended Price to Ordered Quantity.

The prompt already tells the model that a wrong match is worse than none. The default model still
picks a candidate too readily. Things to try next: a larger model for this step, a second call that
checks the chosen match, and a cut-off on how close a candidate must be before it's offered.

Not yet tried: whether a certified match changes what the agent answers.

### The Taxi round trip

Built on 11 Dec 2026, in a worktree of the exporter project (`auto-ontology-taxi-exporter`, branch
`feat/taxi-to-ao`) and on the fork. Nothing from this is committed yet.

How Taxi maps to a reference ontology:

| Taxi | Reference ontology |
|---|---|
| Package name and version | Ontology name and version |
| `concept` | Reference term. Its id is the concept's full name. |
| A member of a concept | Reference attribute. Its id is `Concept::Type`, as one type can sit in several concepts. |
| `T` and `T[]` members | Required |
| `T?` members | Optional |

What was built:

- **Auto Ontology:** a reference attribute says whether it's required.
- **`ao-to-taxi taxi-to-ao`:** a new command. It reads a Taxi project and writes or posts the
  reference ontology. `--replace` updates a copy Auto Ontology already holds.
- **`ao-to-taxi`:** for a certified term match the model is written with `satisfies`. For a
  certified attribute match the field uses the existing Taxi type and no new type is generated. The
  bindings package depends on the original Taxi package at the matched version.
- **Checks before writing `satisfies`:** every required member has a matched column, and no member
  is matched twice where Taxi would call that ambiguous. When a check fails the model is written
  without `satisfies` and a warning names what's missing.

It was run end to end against Wide World Importers with a Taxi project of ten concepts:

- The project converted to 10 reference terms and 28 attributes and imported.
- Matching suggested 32 term matches. Seven were right for the main tables. It missed
  Supplier to Vendor, which was added by hand through the API.
- All 18 attribute suggestions under the right term matches were correct.
- After certifying, the export wrote seven models with `satisfies`, such as
  `model Customer satisfies acme.trading.Customer`.
- The exported packages compiled together with the original Taxi project in the Taxi compiler.

The live run found one bug the tests couldn't: the tool's HTTP client asked Auto Ontology's API
server to switch to HTTP/2, and the server then dropped the body of the import. The client now
uses HTTP/1.1.

Left out on purpose: semantic types that are in no concept, relationship members of a concept, and
members that are themselves concepts. The converter reports each of these and skips them.

## Order of work

1. **Store and import.** Tables, migration, the import of a reference ontology. V-01 to V-05, V-20.
2. **The match step.** Candidates, the model call, the three states. V-06 to V-13, V-21.
3. **Export and re-import.** V-14 to V-16.
4. **The agent and the cross-database search.** V-17, V-18.
5. **API routes and permissions.** Set, certify and reject a match. V-19.
6. **The web UI.** Show a match on a term, with accept and reject. Not sized here.
7. **Evaluation.** Match quality on real databases.

Steps 1 to 3 are the smallest thing worth showing NVIDIA: an ontology goes in, matches come out in
the export. A rough size for those is one to two weeks. Steps 4 and 5 are about another week. This is
an estimate from reading the code, not from trying it.

The work is done on a branch of a local clone, from NVIDIA's `main`. Steps 1 to 3 are built first as
a prototype. The design is then raised with NVIDIA as an issue linked from #661, with the prototype
to show, before anything is sent as a pull request. Their contributing guide asks for the issue
first, and their curation and versioning work may change the shape.

## What this unlocks, beyond Taxi

None of these needs Taxi. Any tool that can write Auto Ontology's format can supply the ontology.

- **Industry standards.** A bank can map its databases to FIBO, a hospital to FHIR, once someone
  writes those out in the format.
- **The glossary a company already has.** Most large companies keep a business glossary in a
  catalog tool. Today Auto Ontology ignores it and writes a new one for each database.
- **One instance teaching another.** A team certifies the vocabulary for one database. That
  vocabulary is exported as a reference ontology and used when the next database is compiled. This
  is Auto Ontology reusing its own work, which it can't do today.
- **"Where is this held?"** One question across every database: which tables hold customers, which
  columns hold a tax id. Useful for privacy requests, migrations and audits.
- **Less to certify.** A reference term comes with a description someone already approved. The
  expert confirms a match, which is quicker than writing and checking a description.
- **A measure of coverage.** How much of each database is mapped to the company's vocabulary, and
  what isn't.
- **Stable ids for other agents.** A tool using the MCP server can refer to `acme.party.LegalEntity`
  and get the right table in whichever database it's working on.
- **A path to Ossie reuse.** An Ossie ontology document could be imported the same way, once the
  converter project supports it. Today an Ossie import can only bring in a finished model of
  specific tables.
- **A base for cross-database concepts.** Auto Ontology refuses to merge concepts across databases.
  Two terms certified as the same reference term is the evidence that step would need.

## Open questions

| Spec | Question | Status |
|---|---|---|
| [Q-01](#q-01) | Should reference terms have a hierarchy? | :status[open] |
| [Q-02](#q-02) | Should a certified match suggest a name and description? | :status[open] |
| [Q-03](#q-03) | Should the naming step see reference terms too? | :status[open] |
| [Q-04](#q-04) | Should two versions of a reference ontology be held at once? | :status[open] |
| [Q-05](#q-05) | How does this fit NVIDIA's own plans? | :status[open] |

### Q-01 · Should reference terms have a hierarchy?

:status[open]

FIBO and most real ontologies are hierarchies: a bond is a debt instrument. Auto Ontology has none,
and its naming prompt forbids proposing one. This design keeps reference terms flat. A parent link
could be stored and shown to the model as context when matching, with no other behaviour. That's
cheap, and worth asking NVIDIA about, but it isn't needed for the first version.

### Q-02 · Should a certified match suggest a name and description?

:status[open]

Auto Ontology already has a "description suggestion" on attributes. A certified match could fill it
from the reference term. It can't safely do the same for names ([X-06](#x-06)).

### Q-03 · Should the naming step see reference terms too?

:status[open]

Showing the naming step the closest reference terms would give better first names for new tables.
It also changes the prompt NVIDIA benchmark. It's left out of the first version, and could be added
behind a setting once match quality is known.

### Q-04 · Should two versions of a reference ontology be held at once?

:status[open]

Not in this design. If a company needs to move databases from one version to the next gradually,
this would need revisiting.

### Q-05 · How does this fit NVIDIA's own plans?

:status[open]

[What NVIDIA are planning](#what-nvidia-are-planning) is what we could find in public. Three things
to ask them:

- Is anyone working on shared vocabulary or matching to existing terms?
- Should a reference ontology use the version ids from #268, or its own version label?
- Would they want this as one pull request per step, or designed with them first?
