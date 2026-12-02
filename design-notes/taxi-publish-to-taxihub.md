---
title: taxi publish for taxihub
description: How taxi publish publishes a tagged git commit to a taxihub instance, now that Nexus support is removed.
status: proposed
updated: 2026-12-02
tags: [cli, taxihub, packages]
---

> [!NOTE]
> The taxihub endpoints this note calls already exist. On the CLI side, removing Nexus
> ([N-01](#n-01)) and reading from a hub ([N-02](#n-02)) come first; the rest follows in the order
> under [Build order](#build-order).

## Summary

`taxi publish` already exists. Until now it zipped the project and uploaded it to a Nexus repository
named by `publishToRepository` in `taxi.conf`. Nexus support is removed, and taxihub becomes the one
kind of repository the CLI reads from and publishes to.

Publishing to taxihub differs from the old upload in one important way: nothing is uploaded. The CLI tells the hub
"version 1.2.0 of `acme/orders` is tag `v1.2.0` in this git repository", and the hub clones the tag
itself, checks it, compiles it and records it. So the CLI's job is to work out those facts from the
local checkout, send one request, and report what the hub did with it.

```bash
$ git tag v1.2.0 && git push origin v1.2.0
$ taxi publish
Compilation succeeded
Publishing acme/orders 1.2.0 to https://hub.taxilang.org
  repository  https://github.com/acme/orders
  tag         v1.2.0 (commit 9f3c1e2)
  path        .
✓ clone
✓ dependencies
✓ compile
✓ commit
Published acme/orders 1.2.0
  https://hub.taxilang.org/p/acme/orders/1.2.0
```

```mermaid
sequenceDiagram
  participant CLI as taxi publish
  participant Git as local checkout
  participant Hub as taxihub
  participant Remote as git remote
  CLI->>CLI: compile locally
  CLI->>Git: read tag, commit, tree hash
  CLI->>Hub: POST /v1/packages/{org}/{name}/versions
  Hub-->>CLI: 202 job id
  Hub->>Remote: clone the tag
  Hub->>Hub: verify, compile, store
  loop until finished
    CLI->>Hub: GET /v1/jobs/{id}
    Hub-->>CLI: state and steps
  end
```

| Spec | Subject | Status |
|---|---|---|
| [N-01](#n-01) | Nexus support is removed | :status[proposed] |
| [N-02](#n-02) | Reading packages from a hub | :status[proposed] |
| [N-03](#n-03) | The public hub becomes the default | :status[deferred] |
| [P-01](#p-01) | One command, one kind of repository | :status[proposed] |
| [P-02](#p-02) | Configuration in `taxi.conf` | :status[proposed] |
| [P-03](#p-03) | Flags | :status[proposed] |
| [G-01](#g-01) | What is read from git | :status[proposed] |
| [G-02](#g-02) | Which tag is published | :status[proposed] |
| [G-03](#g-03) | Checks before calling the hub | :status[proposed] |
| [G-04](#g-04) | Catching what the hub will refuse | :status[proposed] |
| [A-01](#a-01) | Where the token comes from | :status[proposed] |
| [A-02](#a-02) | Publishing from CI without a stored token | :status[proposed] |
| [A-03](#a-03) | `taxi login` | :status[deferred] |
| [R-01](#r-01) | The request, and waiting for the job | :status[proposed] |
| [R-02](#r-02) | Reporting failures | :status[proposed] |
| [R-03](#r-03) | Exit codes | :status[proposed] |
| [X-01](#x-01) | Creating and pushing the tag | :status[open] |
| [X-02](#x-02) | A default hub when none is configured | :status[open] |
| [X-03](#x-03) | Claiming the namespace from the CLI | :status[deferred] |
| [X-04](#x-04) | Yank and unyank | :status[deferred] |

## Repositories

### N-01 · Nexus support is removed

:status[proposed]

The CLI no longer reads from or publishes to Nexus. The upload code, its tests and its documentation
are deleted, with no compatibility layer.

A repository's `type` now defaults to `taxihub`, and it is the only type packages can be read from.
A `repositories` entry of any other type (`nexus` included) gets no special handling: a dependency
looked for there is reported like any other dependency that can't be fetched, naming the
repository and its type.

`taxi package` still writes the project as a zip. Git dependencies are unchanged.

### N-02 · Reading packages from a hub

:status[proposed]

```hocon
repositories: [
   { name: "taxihub", url: "https://hub.taxilang.org" }
]
```

For a dependency `acme/orders` at `1.2.0`, the CLI fetches two files from each hub listed:

- `{url}/repository/taxi/acme/orders/1.2.0/taxi.conf`
- `{url}/repository/taxi/acme/orders/1.2.0/orders-1.2.0.zip`

These are the read paths the hub already serves. The `taxi` segment is fixed. The Nexus code put the
repository's `name` there, so a hub only worked when the entry happened to be named `taxi`; that is
fixed by this change. `settings` is not used.

### N-03 · The public hub becomes the default

:status[deferred]

Once the public hub is live, a dependency written as a bare name is fetched from it without any
`repositories` entry, the way Maven Central and npm work:

```hocon
dependencies: {
   "acme/orders": "1.2.0"                      // the public hub
   "acme/pricing": "github:acme/pricing#1.0.0" // still fetched from git
}
```

- A `repositories` entry is then only needed for another hub: a company's own, a test instance or
  one running locally.
- The `github:` and `gitlab:` forms keep working, for packages that are not on a hub.

Until then nothing is assumed: a project lists every hub it reads from, and any URL works.
Whether `taxi publish` also defaults to the public hub is a separate question, [X-02](#x-02).

## The command

### P-01 · One command, one kind of repository

:status[proposed]

`taxi publish` stays one command, and `publishToRepository` names the hub it publishes to.

A separate command (`taxi hub publish`) was considered. It was turned down because a project
publishes to exactly one place, `taxi.conf` already says where, and a consumer reads from a hub
through the `repositories` list in the same file.

In the code, the publisher lives in `package-manager` under `repository/taxihub`, next to `git`, so
the language server and other tools can call it without the CLI.

### P-02 · Configuration in `taxi.conf`

:status[proposed]

```hocon
name: acme/orders
version: 1.2.0

publishToRepository: {
   name: taxihub                      // looked up in `credentials`
   url: "https://hub.taxilang.org"
}
```

No new top-level keys. `type` may be written as `taxihub` or left out. `settings` is not used. The package name, version and
dependencies the hub records come from the `taxi.conf` it clones, not from the request, so there is
nothing else to configure.

### P-03 · Flags

:status[proposed]

| Flag | Meaning |
|---|---|
| `--dry-run` | Ask the hub to run every check and record nothing (`versions:validate`). |
| `--tag <name>` | Publish this tag instead of the one found by [G-02](#g-02). |
| `--repository <url>` | The clone URL to give the hub, instead of the `origin` remote. |
| `--no-wait` | Print the job id and the package's page, and return once the hub has accepted the request. |
| `--timeout <duration>` | How long to wait for the job: a number followed by `s`, `m` or `h`. Default `5m`. |
| `--skip-local-build` | Do not compile locally first ([G-03](#g-03)). |

`--dry-run` and `--no-wait` cannot be combined.

## Reading the checkout

### G-01 · What is read from git

:status[proposed]

The hub's request needs six values. The CLI works all of them out:

| Field | Source |
|---|---|
| `version` | `version` in `taxi.conf` |
| `repository` | The `origin` remote, rewritten to its https form without a username or token (`git@github.com:acme/orders.git` becomes `https://github.com/acme/orders`). `--repository` overrides it. |
| `path` | The directory holding `taxi.conf`, relative to the repository root. `.` at the root. |
| `tag` | See [G-02](#g-02). |
| `commit` | The commit the tag points at (an annotated tag is followed to its commit). |
| `treeHash` | The git tree of `path` at that commit: `git rev-parse <tag>^{tree}` at the root, `git rev-parse <tag>:<path>` otherwise. |

These are read with JGit, which `package-manager` already uses, so the CLI does not need `git` on
the path and makes no network call here. A JGit error (a bare repository, a file it can't read) is
reported as an ordinary failure. JGit 6.8 can't open a linked worktree (one made with
`git worktree add`), so publishing from one fails, saying to publish from the main checkout or a
clone.

The hub checks `commit` and `treeHash` against what it clones and refuses on a difference. That is
what stops a tag that was moved after publishing started from being recorded.

### G-02 · Which tag is published

:status[proposed]

Without `--tag`, the CLI looks for a tag on `HEAD` named `v<version>` or `<version>`, in that order.

- Exactly one found: use it.
- Neither found: stop, and say which tag to create and push.
- A tag with that name exists but points at a different commit: stop, and show both commits.

With `--tag`, any tag name is accepted, but it must still point at `HEAD`.

Requiring the tag to be on `HEAD` means the files in the working directory are the files the hub
will clone, so the local build in [G-03](#g-03) tests the right thing.

### G-03 · Checks before calling the hub

:status[proposed]

Each of these fails fast with a message that says what to do. None of them replaces the hub's own
checks.

1. The project is inside a git repository and has an `origin` remote (or `--repository`).
2. No tracked file under `path` has uncommitted changes. Untracked files, and changes elsewhere in
   the repository, are ignored: they aren't in the commit the hub clones.
3. The project compiles locally, with its dependencies. `--skip-local-build` turns this off.

The CLI doesn't check that the tag has been pushed. The hub clones the tag itself, and reports a
missing tag (`TAG_NOT_FOUND`) or one that has moved (`TAG_SHA_MISMATCH`) as the job's error.

### G-04 · Catching what the hub will refuse

:status[proposed]

The hub publishes its API as a jar (`com.orbitalhq.taxihub:taxihub-api`): the request and response
types, the error codes, the endpoint paths, and the rules it applies to a publish request. The CLI
uses it, so nothing about the hub's API is declared twice.

Before sending anything, the CLI checks the request with the jar's own rules
(`PublishRequestRules`), which the hub's publish endpoint applies too:

- the package name is `org/name`, in lower-case letters, digits and `-` (the org may also contain
  `.`), up to 64 characters each
- the version is a semantic version (checked first, as the tag is found from it)
- the repository URL is https, with no username or token, and not a private address
- the tag, commit, tree hash and path are well formed

What the hub only finds out when it clones the tag (plugins, git dependencies, submodules) is
reported as the job's error.

`--dry-run` still asks the hub, which remains the authority.

## Signing in

### A-01 · Where the token comes from

:status[proposed]

Publishing needs a hub token (`thp_…`) scoped to the package, for example `publish:acme/*`. A
person mints one in the hub's web UI. The CLI looks in this order and uses the first it finds:

1. The `TAXIHUB_TOKEN` environment variable.
2. A CI identity token, exchanged as in [A-02](#a-02).
3. A `credentials` entry whose `repositoryName` matches `publishToRepository.name`. This normally
   lives in `~/.taxi/taxi.conf`, so it stays out of the repository.

A `credentials` entry holds a `token`, which it must have. With Nexus gone, `username` and
`password` have no use and are removed:

```hocon
credentials: [
   { repositoryName: "taxihub", token: "thp_…" }
]
```

An entry without a `token` is an error in the `taxi.conf` that holds it. The entry should not be
written as `token: ${?TAXIHUB_TOKEN}`: the environment variable is read directly, first.

The token is never printed, including in debug logging. If none is found, the message names all
three places and links to the hub's token page.

### A-02 · Publishing from CI without a stored token

:status[proposed]

The hub can swap a CI run's identity token for a 15-minute token that may publish one package, once
an owner has added a trusted publisher to that package. The CLI does the swap itself
(`POST /v1/auth/exchange`) when it finds an identity token:

- **GitLab CI:** the `TAXIHUB_ID_TOKEN` variable, which the pipeline declares under `id_tokens` with
  the hub's audience.
- **GitHub Actions:** when `ACTIONS_ID_TOKEN_REQUEST_URL` and `ACTIONS_ID_TOKEN_REQUEST_TOKEN` are
  set (the job has `id-token: write`), the CLI requests a token for the hub's audience.

The audience defaults to `taxihub` and can be set with `TAXIHUB_AUDIENCE`.

A whole publishing job becomes:

```yaml
publish:
  rules:
    - if: $CI_COMMIT_TAG =~ /^v/
  id_tokens:
    TAXIHUB_ID_TOKEN:
      aud: taxihub
  script:
    - taxi publish
```

This replaces the roughly 80 lines of curl and jq in taxihub's `docs/examples/`.

The default shallow checkout of a tag is enough: the CLI only needs the tagged commit and its tree.

The swap happens just before the publish request, because the token it returns lasts 15 minutes.
If a CI identity token is found and the hub refuses it, the command fails with the hub's own
detail, and a hint for the status (401: the issuer or audience; 403: the package's trusted
publishers; 429: try later). It does not go on to try a `credentials` entry; when there is one, the
message says it wasn't used, and that `TAXIHUB_TOKEN` overrides both.

In CI, `HEAD` is usually detached at the tag, which [G-02](#g-02) handles. When `CI_COMMIT_TAG` or
`GITHUB_REF_NAME` names a tag, the CLI uses it as if `--tag` had been passed.

### A-03 · `taxi login`

:status[deferred]

A command that opens the browser, signs in and saves a token would remove the copy-and-paste step.
It needs a sign-in flow for command-line tools on the hub, which does not exist. Until then the
token is minted in the web UI.

## Talking to the hub

### R-01 · The request, and waiting for the job

:status[proposed]

The CLI sends `POST /v1/packages/{org}/{name}/versions` (or `…/versions:validate` for `--dry-run`)
with the six fields from [G-01](#g-01). The hub answers one of:

| Answer | What the CLI does |
|---|---|
| 202 with a job id | Poll `GET /v1/jobs/{id}` every two seconds. Print each step as it finishes. A server error or no answer while polling is retried until the timeout. |
| 200, already published from this commit | Print "Already published" and succeed. Re-running a pipeline is not an error. |
| 409 `JOB_IN_PROGRESS` | The response carries the running job's id. Wait on that job instead. If the hub will not let this caller read it (the job belongs to someone else), say that a publish of this version is already running and fail. If that job is a dry run and this isn't (or the other way round), fail rather than report its result. |
| 409 `VERSION_EXISTS` | Fail: the version exists from a different commit. Versions cannot be replaced. |
| Any other problem response | Fail, as in [R-02](#r-02). |

On a terminal, steps are drawn in place. Otherwise each finished step is one plain line, so CI logs
stay readable. On timeout the CLI prints the job's id and the package's page on the hub, and fails;
the job itself carries on. (The job's API URL isn't printed: it needs a token to open.)

JSON is read and written straight into the hub API jar's types with Jackson. The jar has no type
for the hub's error body (an RFC 9457 problem document), so the CLI reads its `code`, `detail` and
`jobId` members, in one place.

### R-02 · Reporting failures

:status[proposed]

A refusal of the request shows the hub's own detail, with one hint for each status a publisher
can act on: 401 (where the token came from, without the token), 403 (the namespace's owner and the
token's scope), 409 `VERSION_EXISTS` (publish a new version) and 429 (try later).

A failed job shows the error's code and title. For `COMPILE_FAILED` each diagnostic follows, as
`file:line:char: error: message`, in the format `taxi build` uses. `COMPILE_FAILED`,
`TAG_NOT_FOUND` and `TAG_SHA_MISMATCH` also get a hint. The jar has no constants for job error codes,
so those three are written out where the hints are.

### R-03 · Exit codes

:status[proposed]

`0` when the version is published, was already published, or a dry run passed. `1` for every
failure, including a timeout. `2` when the flags are wrong, as for every other command.

## Open and deferred

### X-01 · Creating and pushing the tag

:status[open]

`taxi publish --create-tag` could create `v<version>` on `HEAD` and push it, making a release one
command. The candidate answer is to leave it out of the first version: pushing to someone's remote
is a bigger step than the rest of the command takes, and `git tag && git push` is two short lines.

### X-02 · A default hub when none is configured

:status[open]

Should `taxi publish` with no `publishToRepository` publish to the public hub? The candidate answer
is no: keep today's error, and extend it to show the three lines of config to add. Publishing
somewhere public should be something the project states.

### X-03 · Claiming the namespace from the CLI

:status[deferred]

A first publish to a new organisation fails until someone claims the namespace in the web UI. The
hub's claim endpoint needs a signed-in user, not a hub token, so this waits for [A-03](#a-03).

### X-04 · Yank and unyank

:status[deferred]

`taxi yank acme/orders 1.2.0 --reason "…"` maps directly onto the hub's endpoints and can follow
once publish has settled.

## Not in scope

- **Compiler version.** The hub no longer takes one on the request. If a project needs to state it,
  it belongs in `taxi.conf` and is a separate note.
- **Repositories the hub cannot clone.** The CLI reports the hub's `CLONE_FAILED`; giving the hub
  access to private repositories is a hub feature.
- **Version ranges when reading.** The hub records ranges between its packages, but the CLI still
  resolves a dependency at the exact version written in `taxi.conf`.

## Build order

1. Remove Nexus and read from a hub: [N-01](#n-01), [N-02](#n-02).
2. Publish with a token: reading the checkout ([G-01](#g-01) to [G-04](#g-04)), the request and the
   job ([R-01](#r-01) to [R-03](#r-03)), the flags ([P-03](#p-03)), and `TAXIHUB_TOKEN` or a
   `credentials` entry ([A-01](#a-01)).
3. Publish from CI without a stored token ([A-02](#a-02)).
4. Documentation, and replacing the curl workflows in taxihub's `docs/examples/`.
