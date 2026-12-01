---
title: taxi publish for taxihub
description: How taxi publish publishes a tagged git commit to a taxihub instance, now that Nexus support is removed.
status: proposed
updated: 2026-12-01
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
  CLI->>Git: read taxi.conf, tag, commit, tree hash
  CLI->>CLI: compile locally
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

A repository's `type` now defaults to `taxihub`. A `taxi.conf` that says `type: nexus`, in
`repositories` or in `publishToRepository`, fails with a message saying Nexus repositories are no
longer supported and that `taxihub` is the type to use.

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
| `--no-wait` | Print the job id and status URL and return once the hub has accepted the request. |
| `--timeout <duration>` | How long to wait for the job. Default 5 minutes. |
| `--skip-local-build` | Do not compile locally first ([G-03](#g-03)). |

`--dry-run` and `--no-wait` cannot be combined.

## Reading the checkout

### G-01 · What is read from git

:status[proposed]

The hub's request needs six values. The CLI works all of them out:

| Field | Source |
|---|---|
| `version` | `version` in `taxi.conf` |
| `repository` | The `origin` remote, rewritten to its https form (`git@github.com:acme/orders.git` becomes `https://github.com/acme/orders`). `--repository` overrides it. |
| `path` | The directory holding `taxi.conf`, relative to the repository root. `.` at the root. |
| `tag` | See [G-02](#g-02). |
| `commit` | The commit the tag points at (an annotated tag is followed to its commit). |
| `treeHash` | The git tree of `path` at that commit: `git rev-parse <tag>^{tree}` at the root, `git rev-parse <tag>:<path>` otherwise. |

These are read with JGit, which `package-manager` already uses, so the CLI does not need `git` on
the path and makes no network call here.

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
2. There are no uncommitted changes under `path`. Changes elsewhere in the repository are ignored.
3. The project compiles locally, with its dependencies. `--skip-local-build` turns this off.
4. The tag exists on the remote at the same commit (`git ls-remote`). The check uses the https URL
   the hub will clone, with no credentials, as the hub does. If the remote cannot be reached, this
   is a warning, not a failure: the hub is the one that has to be able to clone it.

### G-04 · Catching what the hub will refuse

:status[proposed]

The hub refuses some projects outright. Each of these can be seen in `taxi.conf` or the checkout, so
the CLI says so before sending anything, in the same words as the hub where it can:

| Refused by the hub | Checked locally as |
|---|---|
| A name that is not `org/name` in lower-case letters, digits and `-` (the org may also contain `.`), up to 64 characters each | The `name` in `taxi.conf` |
| A version that is not a semantic version | The `version` in `taxi.conf` |
| Plugins | A non-empty `plugins` or a changed `pluginSettings` |
| Dependencies given as git URLs or `github:` / `gitlab:` shorthands | The `dependencies` block. Hub dependencies are versions or ranges. |
| Submodules | A `.gitmodules` entry under `path` |
| A repository URL that is not https, or that contains a username or token | The URL from [G-01](#g-01), after rewriting. A username or token in the `origin` remote is dropped, because CI checkouts put one there. One passed with `--repository` is refused. |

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

A `credentials` entry holds a `token`. With Nexus gone, `username` and `password` have no use and
are removed:

```hocon
credentials: [
   { repositoryName: "taxihub", token: "thp_…" }
]
```

An entry is only checked when a command needs it. An entry written for an older version, with a
username and password, must not stop `taxi build` from working; it fails only when `taxi publish`
looks for a token in it. For the same reason the entry should not be written as
`token: ${?TAXIHUB_TOKEN}`: the environment variable is read directly, first.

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

The swap happens just before the publish request, not when the token is looked up, because the
token it returns lasts 15 minutes. If a CI identity token is found and the hub refuses it, the
command fails; it does not go on to try a `credentials` entry.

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
| 202 with a job id | Poll `GET /v1/jobs/{id}` every two seconds. Print each step as it finishes. |
| 200, already published from this commit | Print "Already published" and succeed. Re-running a pipeline is not an error. |
| 409 `JOB_IN_PROGRESS` | The response carries the running job's id. Wait on that job instead. If the hub will not let this caller read it (the job belongs to someone else), say that a publish of this version is already running and fail. |
| 409 `VERSION_EXISTS` | Fail: the version exists from a different commit. Versions cannot be replaced. |
| Any other problem response | Fail, as in [R-02](#r-02). |

On a terminal, steps are drawn in place. Otherwise each finished step is one plain line, so CI logs
stay readable. On timeout the CLI prints the job's status URL and fails; the job itself carries on.

Request and response classes are written by hand in `package-manager`. There are three endpoints,
and generating a client from the hub's OpenAPI file would add a build step for little gain.

### R-02 · Reporting failures

:status[proposed]

The hub returns a machine-readable code with every failure. The CLI prints the hub's title and
detail, and adds advice for the codes a publisher can act on:

| Code | Shown as |
|---|---|
| `COMPILE_FAILED` | Each diagnostic as `file:line:char message`, in the same format `taxi build` uses. |
| `TAG_SHA_MISMATCH`, `TREE_HASH_MISMATCH` | Expected and actual values, and "the tag on the remote is not the one in this checkout". |
| `DEPENDENCY_NOT_FOUND` | The package and range, and "publish it to this hub first". |
| `CLONE_FAILED` | The repository URL the hub tried, and a pointer to `--repository`. |
| 403 on the package | "You do not own the namespace `acme`, or your token is not scoped to this package", with the hub's namespace page. |
| 401 | Where the token was read from ([A-01](#a-01)), without the token. |
| `RATE_LIMITED` | When to retry, from the response. |

Anything else prints the code, title and detail as the hub sent them.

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
