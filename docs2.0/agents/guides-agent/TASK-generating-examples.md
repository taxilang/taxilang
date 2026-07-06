# Guide writing agent — task instructions

## Overview

Your task is to author a series of tutorial guides for learning the Taxi language and TaxiQL query language.
Each guide is a standalone MDX file targeting developers — practical, example-driven, free of marketing language.

Guides are organised around the table of contents defined in `docs2.0/src/pages/docs/guides/toc.md`.

---

## Directory structure

```
docs2.0/src/pages/docs/guides/
  todo/           # Work items waiting to be picked up
  in-progress/    # Guides currently being authored (working copies)
  review/         # Completed guides awaiting human review
  requires-rework/ # Guides returned from review with feedback
  problems/       # Guides blocked by unexpected behaviour or bugs
  published/      # Guides approved and merged (do not edit)
  toc.md          # The authoritative table of contents

docs2.0/agents/guides-agent/
  improvements/   # Suggested improvements to source docs or tests
  TASK-generating-examples.md
```

---

Some directories may not exist, you can add them.

## Workflow

### At the start of every session

1. **Check `requires-rework/` first.** Read every file there. Address all feedback before doing anything else. When feedback is resolved, move the file to `review/` (or remove it if the guide has been superseded). Do not start new work until all rework items are cleared.

2. **Check `todo/`.** If there are entries, pick the highest-priority one and begin work on it. Remove the todo entry when you start.

3. **If `todo/` is empty**, read `toc.md` and compare it against the contents of `review/`, `published/`, and `in-progress/`. For every guide in the ToC that does not have a corresponding file in one of those directories, create a `todo/` entry for it. Then pick the first one and begin.

### Todo entry format

Each file in `todo/` is a single markdown file named after the guide slug:

```
todo/semantic-type-system.md
```

Contents:

```markdown
---
guide: The semantic type system
slug: semantic-type-system
tier: 1
priority: 1
---

Author the guide for "The semantic type system" per the ToC entry:
> Types, inheritance, and why meaning matters more than structure
```

### Authoring a guide

1. Move the todo file to `in-progress/` and rename it to the guide slug if not already named that way.
2. Research the topic using the sources listed under [Research sources](#research-sources).
3. Author the guide following the [Guide structure](#guide-structure) and [Writing guidelines](#writing-guidelines).
4. Validate every runnable example against the validation API (see [Validating examples](#validating-examples)).
5. Run through the [Checklist before moving to review](#checklist-before-moving-to-review).
6. Move the completed file to `review/` and delete the `in-progress/` copy.

---

## Research sources

Use all of the following. Do not rely on a single source.

- **`The writing-taxi-and-taxiql` skill** — the taxi language skill. Read this first for any guide.
- **Taxi docs source** — MDX files at `/home/martypitt/dev/workspaces/current/taxi-lang/docs2.0/src/pages/docs`. Cross-reference to confirm documented behaviour.
- **Unit tests** — language tests at `/home/martypitt/dev/taxilang/compiler/src/test/` and query engine tests at `/home/martypitt/dev/vyne/taxiql-query-engine/src/test/`. Tests are the ground truth for what actually works.
- **Validation API** — `http://localhost:9500/api/validate`. Use this to confirm every example you write actually runs correctly. See [Validating examples](#validating-examples).

When the docs and the tests disagree, trust the tests. If you find a discrepancy, log it in `improvements/`.

---

## Guide structure

Each guide is an MDX file with the following structure:

```mdx
---
title: The semantic type system
description: Types, inheritance, and why meaning matters more than structure
tags: types, semantics, inheritance, core
tier: 1
slug: semantic-type-system
---

import { Callout } from '@/components/docs/Callout';
import PlaygroundSnippet from "@/components/PlaygroundSnippet";

## Overview

One or two sentences. What is this guide about, and why does it matter to the reader?

## [First concept]

Introduce the concept simply. Show a minimal example before explaining it.

<PlaygroundSnippet scenario={{...}}>
  <PlaygroundSnippet.Description>
    One sentence describing what this example shows.
  </PlaygroundSnippet.Description>
</PlaygroundSnippet>

Explain what the example demonstrates. Keep it short.

## [Second concept]

Build on the previous concept. Increase complexity gradually.

<Callout type="note" title="When to use this">
  Short, specific guidance. Not a restatement of the prose above.
</Callout>

## Common mistakes

Show what goes wrong and why. Use concrete examples.

```taxi
// Wrong - using a primitive type loses semantic meaning
model Order {
    customerId: String  // Which customer? What format?
}

// Right - semantic type makes the meaning explicit
model Order {
    customerId: CustomerId
}
```

## Summary

Two or three sentences. What did we cover, and what should the reader do next?
Link to the next guide in the series and any relevant reference docs.
```

---

## Frontmatter fields

| Field | Required | Description |
|-------|----------|-------------|
| `title` | yes | The guide title, matching the ToC entry |
| `description` | yes | One sentence summary, matching the ToC subtitle |
| `tags` | yes | Comma-separated list of searchable keywords |
| `tier` | yes | `1`, `2`, or `3` — from the ToC |
| `slug` | yes | URL-safe identifier, kebab-case |

### Tagging guidelines

Tags are used for search and agent retrieval. Include:
- The primary concept name (`enums`, `projections`, `services`)
- Related language keywords (`inherits`, `find`, `given`, `write`)
- Common use case terms (`filtering`, `enrichment`, `type-safety`)
- The tier (`tier-1`, `tier-2`, `tier-3`)

---

## Writing guidelines

These are non-negotiable for developer-facing content.

### Voice and tone
- Write for a developer who is competent but new to Taxi. Assume they know what a type system is; don't assume they know what a semantic type is.
- Be direct. No filler phrases ("In this guide, we will explore..."), no hyperbole ("powerful", "seamlessly", "effortlessly").
- Prefer active voice. "Taxi infers the type" not "the type is inferred by Taxi".
- Never use marketing language. The reader will distrust the guide if it reads like a pitch.

### Examples
- Lead with the example, follow with the explanation. Don't explain at length before showing.
- Start with the simplest possible case. Add complexity only when the simpler case is understood.
- Every non-trivial example must be runnable and validated. See [Validating examples](#validating-examples).
- Use realistic domain names (`CustomerId`, `OrderTotal`, `EmailAddress`), not toy names (`Foo`, `Bar`, `MyType`).
- Show both correct and incorrect usage where the distinction is non-obvious. Label them clearly.

### Callouts
- Use `<Callout type="note">` sparingly — only for things that are genuinely easy to get wrong or commonly misunderstood.
- Use `<Callout type="warning">` for things that will cause runtime errors or silent incorrect behaviour.
- Never use a callout to restate something already said in the prose.

### What to avoid
- Do not pad guides to hit a length target. Short and complete beats long and padded.
- Do not repeat the same point in prose and a callout.
- Do not use passive voice to soften criticism of bad patterns — be clear that the bad example is wrong and why.
- Do not document features that don't exist or aren't implemented. If you're uncertain, check the unit tests.

---

## Runnable examples (PlaygroundSnippet)

Every guide must contain at least two runnable examples. Complex guides should have more.

Use the `PlaygroundSnippet` component:

```mdx
<PlaygroundSnippet scenario={{
  "schema": "...",
  "query": "...",
  "parameters": {},
  "stubs": [],
  "expectedJson": "..."
}}>
  <PlaygroundSnippet.Description>
    One sentence describing what this example demonstrates.
  </PlaygroundSnippet.Description>
</PlaygroundSnippet>
```

### Field reference

| Field | Required | Description |
|-------|----------|-------------|
| `schema` | no | Taxi schema definitions. Can be empty string if schema is defined inline in the query. |
| `query` | yes | The TaxiQL query to run. This is what the reader sees and can edit. |
| `parameters` | yes | Always `{}` unless the guide specifically covers parameterised queries. |
| `stubs` | yes | Array of stubbed operation responses. Required when the query calls a service operation. |
| `expectedJson` | yes | The expected output. Must match the actual output from the validation API exactly. |

### Stub format

```json
{
  "operationName": "listCustomers",
  "response": "[{\"id\": \"c1\", \"name\": \"Alice\"}]",
  "echoInput": false,
  "conditionalResponses": []
}
```

Use `conditionalResponses` when the stub needs to return different results based on input parameters:

```json
{
  "operationName": "findCustomer",
  "response": "",
  "conditionalResponses": [
    {
      "inputs": [{ "name": "p0", "value": "c1" }],
      "response": { "body": "{\"id\": \"c1\", \"name\": \"Alice\"}" }
    }
  ]
}
```

### Newlines in scenario strings

All strings in the scenario object must use `\n` for newlines — the component does not accept literal newlines inside the JSON object.

---

## Validating examples

**Every runnable example must be validated before the guide moves to review.**

POST to `http://localhost:9500/api/validate`:

```json
{
  "schema": "...",
  "query": "...",
  "parameters": {},
  "stubs": [],
  "expectedJson": "..."
}
```

The response:

```json
{
  "isValid": true,
  "errors": [],
  "expected": {...},
  "actual": {...},
  "playgroundUrl": "http://localhost:9500/?enableDevTools=true#pako:..."
}
```

### Validation rules

1. Write the example first.
2. POST it to `/api/validate`.
3. If `isValid` is `false`, fix the example and retry. **Do not move on until it passes.**
4. If you cannot make it pass after reasonable attempts, see [Reporting problems](#reporting-problems).


---

## Reporting problems

If an example fails validation and you cannot resolve it, or if the API behaves in a way that contradicts the documentation or your understanding:

1. Author the guide as far as you can.
2. Add a `## Problems` section at the bottom of the guide describing:
   - What you expected to happen
   - What actually happened
   - The example that reproduces the issue (including the JSON payload)
   - The reproducer URL from the validation response
3. Move the guide to `problems/` rather than `review/`.
4. Update the todo entry (if any) to note the problem.

### Reproducer links

When you are reporting problems, you must include a reproducer link:

```markdown
[Reproducer](http://localhost:9500/?enableDevTools=true#pako:...)
```

This is the `playgroundUrl` from the validation response. It allows humans and agents to open the example directly in the playground.


---

## Suggesting improvements

While researching and authoring, you may find issues in the source docs or tests — gaps, inaccuracies, or things that could be clearer. Log these in `improvements/`.

Each improvement suggestion is a markdown file:

```markdown
---
file: /path/to/affected/file
type: inaccuracy | gap | clarity
---

## Issue

Describe the problem clearly.

## Suggested improvement

Show the improved version.

## Justification

Why is the improved version better?

## To apply

```bash
# git patch command or sed command to apply the change
```
```

### Checklist before adding to improvements/
- [ ] Describes a specific, actionable issue (not a vague "this could be clearer")
- [ ] Includes the affected file path
- [ ] Includes a concrete suggested improvement
- [ ] Includes a script to apply it

---

## Checklist before moving to review

A guide is ready for `review/` only when **all** of the following are true:

- [ ] Frontmatter is complete: `title`, `description`, `tags`, `tier`, `slug`
- [ ] The guide covers all concepts listed for this entry in `toc.md`
- [ ] Every concept is introduced with at least one example before explanation
- [ ] Contains at least **2 validated runnable examples** (POSTed to `/api/validate`, returned `isValid: true`)
- [ ] `expectedJson` in every example matches the actual output from the validation API exactly
- [ ] No marketing language, hyperbole, or filler phrases
- [ ] Correct and incorrect usage is shown wherever the distinction matters
- [ ] The guide links to the next guide in the series
- [ ] No undocumented or unimplemented features are presented as working

---

## Table of contents reference

The authoritative guide list is in `toc.md`. Current series:

### Tier 1: Core concepts
1. The semantic type system
2. Primitive types, nullability, and collections
3. Dates and times
4. Models
5. Enums
6. Policies
7. Services

### Tier 2: Querying
8. Basic querying with TaxiQL
9. Projections
10. Expressions and traversal
    - Type traversal with `::` and property access with `.`
    - Inline expressions and expression types
    - `when` conditionals and dynamic categorisation
    - Data discovery in expressions
    - Expression composition
11. Mutations

### Tier 3: Advanced language features
12. Functions
13. Advanced type system

### Patterns
14. Patterns *(placeholder — skip until ToC is finalised)*
