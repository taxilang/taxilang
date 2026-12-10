---
title: Source transpilers in Taxi
description: Move the loading of a project's Avro, OpenAPI, Protobuf, XSD and WSDL files from Orbital into Taxi, as RDF now does, and cache what they convert to.
status: proposed
updated: 2026-12-08
tags: [packages, additional-sources, language-server, rdf, openapi, avro, caching, publishing, taxihub]
---

> [!NOTE]
> Items marked implemented are built on the `feat/source-transpilers` branch (taxi-lang!724), the
> `feat/self-contained-loading` branch stacked on it, the `feat/transpiler-disk-cache` branch stacked on that, and
> `feat/rdf-annotations-package` ([S-07](#s-07)) on top, not yet merged. Those branches also move the Avro,
> OpenAPI, Protobuf, XSD and WSDL loaders into Taxi ([D-01](#d-01), Taxi's side only), and the CLI and
> standalone language server carry every transpiler ([H-01](#h-01), not yet taxihub or Orbital). The cache
> ([C-01](#c-01) to [C-04](#c-04)) is described as built under [Caching](#caching). taxihub's
> use of Check ([S-06](#s-06)) and of the self-contained load ([L-03](#l-03)), and its guard test
> ([S-08](#s-08)), belong to taxihub.
>
> Three departures from the text below. Settings files are passed to a transpiler as `SourceCode` whose
> content is the settings already read, written out as JSON, rather than as a parsed `Config` ([L-02](#l-02)).
> In a normal load, one of the project's own that the loader can't read is passed as it is, and the
> transpiler reports on it. A transpiler declares its state files (`stateFileNames`) apart from its
> settings files, so the loader knows which files are HOCON ([S-06](#s-06)). A dependency's `taxi.conf` is
> read without its `include`s on every load, not only a self-contained one, as fetching dependencies reads
> it before any rule is checked ([L-02](#l-02)). A dependency's settings files are read by the
> self-contained rules on every load too, so a package can't read the environment of whoever builds a
> project that depends on it.

## Summary

A Taxi project can keep files in other formats, listed in `taxi.conf` under `additionalSources`. They're
converted to Taxi when the project loads. Each format needs two pieces:

- a **converter**, which turns files in format X into Taxi;
- a **loader**, which reads the `additionalSources` entry, finds the files and their settings, calls the
  converter and adds the result to the project.

The converters are all in Taxi already (`avro-to-taxi`, `swagger2taxi`, `protobuf-to-taxi`, `xsd2taxi`,
`soap-to-taxi`, `rdf-to-taxi`). The loaders aren't: apart from RDF they're in Orbital, as the
`SourceGenerator`s that `TaxiSourceTranspiler` in `schema-server-core` runs.

This note moves the loaders into Taxi, behind the `SourceTranspiler` interface RDF uses, and adds a cache
for the converted Taxi. It also says how a project is loaded for publishing, so that `taxi publish` and
taxihub get the same answer without knowing anything about the formats. The rules it follows:

> **If `taxi.conf` declares it, Taxi decides what it means.** Orbital decides what happens when it runs.
>
> **Only a format's own module knows about that format.** The CLI, the hub and the compiler only see the
> transpiler interface.

| Spec | Subject | Status |
|---|---|---|
| [D-01](#d-01) | Taxi loads the files a project keeps in other formats | :status[proposed] |
| [D-02](#d-02) | What stays in Orbital | :status[proposed] |
| [S-01](#s-01) | The loader reads the files and passes them in | :status[implemented] |
| [S-02](#s-02) | A transpiler returns messages placed in the original file | :status[implemented] |
| [S-03](#s-03) | A `@taxi/` key with no transpiler is an error | :status[rejected] |
| [S-04](#s-04) | Settings live in the project | :status[proposed] |
| [S-05](#s-05) | A transpiler declares the keys it reads | :status[implemented] |
| [S-06](#s-06) | A transpiler declares its state files; the loader reads, writes or checks them | :status[implemented] |
| [S-07](#s-07) | Declarations generated code needs come from a dependency | :status[implemented] |
| [S-08](#s-08) | Only a format's module knows about the format | :status[implemented] |
| [L-01](#l-01) | Taxi can load a project self-contained | :status[implemented] |
| [L-02](#l-02) | What self-contained rules out | :status[implemented] |
| [L-03](#l-03) | `taxi publish` and taxihub both load self-contained | :status[implemented] |
| [L-04](#l-04) | Files Taxi doesn't load are packaged as they are | :status[implemented] |
| [L-05](#l-05) | No network while loading self-contained | :status[deferred] |
| [C-01](#c-01) | One cache, in the loader | :status[implemented] |
| [C-02](#c-02) | The cache key is what the transpiler read | :status[implemented] |
| [C-03](#c-03) | One cache entry per transpiler per project | :status[implemented] |
| [C-04](#c-04) | The cache is on disk, in the project's `.taxi` folder | :status[implemented] |
| [C-05](#c-05) | Converted Taxi published with the package | :status[deferred] |
| [H-01](#h-01) | Every host carries every transpiler | :status[proposed] |
| [H-02](#h-02) | The language server stops depending on Orbital | :status[proposed] |

## Where things are today

```mermaid
flowchart LR
  conf[taxi.conf additionalSources] --> orb[Orbital loaders<br/>TaxiSourceTranspiler]
  conf --> rdf[Taxi loader<br/>SourceTranspiler]
  orb --> conv[Taxi converters<br/>avro-to-taxi, swagger2taxi, ...]
  rdf --> rdfconv[rdf-to-taxi]
  lsp[Taxi language server] -->|depends on| orb
  cli[taxi build] --> rdf
  hub[taxihub] -.->|nothing| conf
```

Because Orbital owns what `additionalSources` means, everything else that compiles a Taxi project has to
depend on Orbital, keep a copy of its logic, or give a different answer:

- **The language server depends on Orbital.** `language-server/taxi-lang-server-standalone/pom.xml`
  depends on `com.orbitalhq:schema-server-core:0.36.0-M11`, which brings `vyne-spring`, jOOQ,
  `kafka-avro-serializer` and `soap-connector` with it. It needs exclusions on `org.taxilang`, because
  Orbital depends on Taxi in turn. `TranspilingWorkspaceSourceService` runs Orbital's whole
  `TaxiSchemaSourcesAdaptor` to get Taxi out of an OpenAPI file. Public Taxi depends on private Orbital,
  pinned to an old milestone so a snapshot doesn't break it.
- **`taxi build` ignores Avro, OpenAPI, Protobuf, XSD and WSDL files.** A project that compiles in Orbital
  and in the editor can fail in the CLI, or compile without the types those files declare.
- **taxihub converts nothing.** Its worker has no converters, so a published package's types from other
  formats are missing from the hub's compiled schema and search.
- **RDF is handled by name outside its module.** Because the interface only returns sources, every
  caller that needs more reaches past it into `rdf-to-taxi`:
  - `CompileProject.kt` in `taxi-cli`, used by `taxi build` and `taxi publish`, reads RDF's profile,
    writes or checks its lock file, fails on its breaking changes, prints its decisions, and hides one
    compiler warning about generated RDF code.
  - taxihub's `PackageSources` imports `RdfAnnotations` to know which source every RDF package shares.
  - `rdf-to-taxi` enforces rules that belong to whoever loads the project: files must be inside the
    project, and the profile can't read the environment. The next format would need its own copy.
- **Nothing is cached.** Every load converts every file again: in the editor whenever the workspace
  reloads, in Orbital whenever a project changes, and in `taxi build` twice for RDF (once for the name
  lock, once in the loader; see taxi-lang!718).

## Direction

### D-01 · Taxi loads the files a project keeps in other formats

:status[proposed]

Each format's loader moves into its Taxi converter module as a `SourceTranspiler`, found with
`java.util.ServiceLoader` and run by `TaxiSourcesLoader` (the compiler can't depend on the converter
modules, as they depend on the compiler). This is what `RdfTranspiler` does in `rdf-to-taxi`.

The CLI, the language server, taxihub and Orbital then load a project the same way, with the same code.
The dependency points one way: Orbital depends on Taxi, never the reverse.

Most of each port is moving code that already exists in Orbital:

| Format | Orbital loader today | Taxi module |
|---|---|---|
| Avro | `AvroTaxiSourceGenerator` | `avro-to-taxi` |
| OpenAPI | `OpenApiSourceGenerator` | `swagger2taxi` |
| Protobuf | `ProtobufTaxiSourceGenerator` | `protobuf-to-taxi` |
| XSD | `XsdSchemaSourceGenerator` | `xsd2taxi` |
| WSDL | `SoapSchemaSourceGenerator` (converting part only, see [D-02](#d-02)) | `soap-to-taxi` |
| RDF | removed in vyne!2531 | `rdf-to-taxi` (done) |

### D-02 · What stays in Orbital

:status[proposed]

What happens when Orbital runs the schema stays in Orbital:

- Wrapping a loaded project as a `SourcePackage`, and keeping the original files with it.
- Custom functions (`@orbital/function-jar`, `@orbital/function-kts`): Orbital loads and runs that code.
- Attaching a WSDL to its package so the SOAP connector can call the service. Converting the WSDL to
  Taxi moves.
- Orbital's own config keys (`@orbital/config`, `@orbital/nebula`).
- The loaders that read one spec from a URL with no project (for example `AvroPackageLoaderSpec`,
  `OpenApiPackageLoaderSpec`). They call Taxi's converters directly, as they do now.

`TaxiSourceTranspiler` is left running only the custom function generators.

## The transpiler interface

Change these before porting another format. RDF is the only user today, so changing it is cheap now and
expensive later.

### S-01 · The loader reads the files and passes them in

:status[implemented]

Today a transpiler is given the project and reads the files itself:

```kotlin
fun transpile(project: TaxiPackageProject): List<SourceCode>
```

That only works when the project is on disk. It's why vyne!2531 stops converting RDF in packages pushed
to Orbital as content only (`PushedSchemaReceiver`, `SchemaServerSourceManager.submitPackage`). The
playground and anything else holding files in memory hit the same wall.

Instead, `TaxiSourcesLoader` reads the files an entry names and passes them in. A transpiler never touches
the file system:

```kotlin
interface SourceTranspiler {
   /** The `additionalSources` keys this transpiler reads, such as `@taxi/rdf`. See S-05. */
   val sourcesTypes: Set<SourcesType>

   fun transpile(project: TaxiPackageProject, files: List<SourceCode>): TranspileResult
}
```

Orbital can then call the same transpiler for packages pushed as content, and drop its own copy of the
logic.

A format's settings files (the RDF profile and name lock, `xsd.taxi.conf`, an OpenAPI spec's
`<spec>.taxi.conf`) have to be passed in too. They're found by naming convention, as they are today:

- **Next to a source file:** `petstore.yaml` has its settings in `petstore.taxi.conf`.
- **For the whole entry:** a fixed file name in the directory the entry's glob starts from, such as
  `xsd.taxi.conf`, or RDF's `ontology-import.conf`.

Each transpiler declares the names it uses, and the loader passes in the source files with whichever of
those settings files exist. That's also exactly the list the cache needs ([C-02](#c-02)).

The XSD and WSDL converters are the exception for now. They read the files a schema imports from disk
themselves, so a change to an imported file the entry's glob doesn't match isn't seen by the cache.

RDF has to change to fit. Today it searches parent directories for its profile, and the profile can put
the lock file anywhere (`lockFile`). Both become fixed names in the directory the glob starts from.

### S-02 · A transpiler returns messages placed in the original file

:status[implemented]

```kotlin
data class TranspileResult(
   val sources: List<SourceCode>,
   val messages: List<CompilationMessage>,
)
```

Conversion problems become ordinary compiler messages, placed in the `.yaml`, `.avsc`, `.proto` or `.ttl`
file they came from. The editor shows them on that file, `taxi build` reports them with the compiler's
other messages, and Orbital shows them in its problems list. Avro and OpenAPI already produce source maps,
which give the positions.

Today these go to a log line (OpenAPI's "Converted OpenAPI spec … with n errors") or a thrown exception.

### S-03 · A `@taxi/` key with no transpiler is an error

:status[rejected]

Turned down: a key's prefix says nothing about whether a transpiler reads it. A transpiler can read a key
under any prefix ([S-05](#s-05)), and some `additionalSources` entries aren't converted at all. The
original proposal is kept below.

`ServiceLoader` makes the result depend on what's on the classpath. If a project names `@taxi/openapi`
and no OpenAPI transpiler is present, the types just aren't there, with no message. That's what happens
to an RDF package on taxihub today.

The rule: an `additionalSources` key starting `@taxi/` that no transpiler on the classpath reads is a
compile error, naming the key and the module that reads it. Keys under any other prefix belong to a host
(`@orbital/config`, `@orbital/function-jar`) and Taxi leaves them alone.

### S-04 · Settings live in the project

:status[proposed]

Everything a transpiler needs comes from the project's own files, so the project compiles the same in the
CLI, the editor, Orbital and taxihub, before and after it's published.

Most settings already work this way: RDF's profile and lock, `xsd.taxi.conf`, OpenAPI's
`<spec>.taxi.conf`. The exception is `RegistryManifestOpenApiSpecProvider` in Orbital. For a spec pulled
in by a registry sync, it reads the namespace and base URL from a manifest that the sync writes to a
bookkeeping folder.

Change: the registry sync writes the normal `<spec>.taxi.conf` next to the spec it pulls, and the
manifest provider is deleted.

### S-05 · A transpiler declares the keys it reads

:status[implemented]

Each transpiler declares the `additionalSources` keys it reads ([S-01](#s-01)). The loader gives each
entry to the transpiler that declares its key, and leaves entries no transpiler declares alone. Those
belong to someone else, such as Orbital's `@orbital/config` or `@orbital/function-jar`.

Nothing in Taxi depends on a key's prefix. Moving a format from `@orbital/openapi` to `@taxi/openapi`
is decided format by format: for example, the OpenAPI transpiler can declare both keys while projects
move over, then drop the old one. RDF already made a clean break (`@orbital/rdf` to `@taxi/rdf`,
vyne!2530), because RDF projects had no users. OpenAPI and Avro projects do.

Two transpilers declaring the same key is an error when the loader starts.

### S-06 · A transpiler declares its state files; the loader reads, writes or checks them

:status[implemented]

Some formats keep state between conversions in the project. RDF's lock file records the Taxi name given
to every term, so a reworded label never renames a type. Today `taxi-cli` knows the lock file exists,
where it is, and when to write it.

Instead, a transpiler returns the state it would write, and the loader decides what to do with it:

```kotlin
data class TranspileResult(
   val sources: List<SourceCode>,
   val messages: List<CompilationMessage>,
   /** Files the transpiler keeps in the project, with the content this conversion gives them. */
   val stateFiles: List<StateFile>,
)

data class StateFile(val path: Path, val content: String)
```

The caller tells the loader which of three things to do with state files:

| Use | What the loader does | Who uses it |
|---|---|---|
| **Read** | Passes the existing files in. Never writes them. | the editor, Orbital |
| **Write** | Writes each file whose content changed, once the project compiles. | `taxi build` |
| **Check** | Fails if a file is missing or its content differs, naming the file and saying to run `taxi build`. | `taxi publish`, taxihub |

Rules that decide whether a change is allowed, such as RDF failing on a renamed term unless the profile
allows breaking changes, stay in the transpiler. It reports them as error messages ([S-02](#s-02)), so
every caller fails the same way without knowing why.

`taxi publish` also requires every state file to be in the tagged commit, because the hub clones the tag.
That check is about state files in general, so it needs no knowledge of RDF.

### S-07 · Declarations generated code needs come from a dependency

:status[implemented]

Code generated from RDF uses annotations such as `@Iri`. Today the RDF transpiler adds their
declarations to every project that uses it, so two such packages compiled together declare them twice,
and taxihub drops one copy by name. That's special handling for one emitter.

Instead, the declarations are an ordinary Taxi package, published to taxihub, that a project depends on
like any other. A transpiler emits only the code converted from the project's own files.

If a project's generated code needs the package and `taxi.conf` doesn't depend on it, the build fails.
The transpiler reports it ([S-02](#s-02)), naming the dependency to add, rather than leaving the
compiler to report unknown annotations. This is how Maven works: a missing dependency is the user's to
add, not something the build adds silently.

> [!NOTE] Alternative considered
> A transpiler could add the dependency itself. Turned down for now: the dependencies a project compiles
> with would no longer be the ones its `taxi.conf` lists, which makes `taxi.conf` hard to reason about.
> Open to other ideas.

What was built:

- RDF's annotations (`@Iri`, `@OwlStatement`, `@Deprecated`) are the package `taxi/rdf`, version 0.1.0, in
  `taxi-packages/rdf` in the Taxi repository. Its `src/rdf.taxi` is the only copy of the declarations: `rdf-to-taxi`'s
  tests read it from there.
- `RdfTranspiler` returns only the Taxi converted from the project's files.
- A project with RDF files that doesn't depend on `taxi/rdf` (any version) gets one error, placed at the start of
  `taxi.conf`, where the fix goes, giving the line to add:

  ```text
  This project has RDF files, so it needs the taxi/rdf package, which declares the annotations on the Taxi
  converted from them. Add this line to taxi.conf:
    dependencies: { "taxi/rdf": "0.1.0" }
  ```

  The converted Taxi is still returned. The compiler accepts an annotation it has no declaration for, so
  leaving the package out causes no other errors, and the project's own Taxi that uses the converted types still
  compiles.

> [!NOTE] Relaxed for now
> The dependency is optional, as Avro's would be: a project with RDF files and no `taxi/rdf` dependency builds,
> since the compiler accepts annotations it has no declaration for. Until `taxi/rdf` is published, requiring it
> stopped such projects loading anywhere they couldn't install it (Orbital, build servers). `rdf-to-taxi` ships the
> package's `rdf.taxi` as `RdfAnnotations.taxi`, so Orbital can compile the declarations once, as it does Avro's.

Still open:

- The name `taxi/rdf` is provisional. It's one constant in `rdf-to-taxi` (`RdfAnnotations.PACKAGE`), so it's
  cheap to change.
- Publishing the package waits for the public taxihub. Until then it's installed from the repository with
  `taxi install` in `taxi-packages/rdf`, which is what the RDF docs say to do.
- Until then, a project with RDF files can't be published to taxihub (the hub can't fetch the package), and
  every machine that loads one, Orbital included, needs the package installed by hand.

### S-08 · Only a format's module knows about the format

:status[implemented]

Nothing outside `rdf-to-taxi` (or, later, `swagger2taxi` and the rest) imports from it, except the
`ServiceLoader` entry that finds the transpiler. The build enforces it: `taxi-cli` and the standalone
language server depend on the format modules at runtime scope, so code importing from one doesn't
compile. The compiler can't depend on them (they depend on it), and `taxi-lang-service` has them only
for its tests. taxihub's worker needs its own guard.

What moves out of `taxi-cli`'s `CompileProject.kt` and into `rdf-to-taxi`, behind [S-02](#s-02) and
[S-06](#s-06):

- Reading the profile, and where the lock file goes.
- Reporting terms that need a decision. These become warning messages placed in the RDF file.
- Failing on breaking changes. This becomes an error message.
- Hiding the compiler's warning about a relationship no concept takes part in, which repeats a decision
  RDF already reported. RDF decides which of the two to keep, so callers don't filter compiler messages.

`CompileProject.kt` is left compiling the project, printing messages, and passing the state file use to
the loader.

## Loading a project for publishing

A published package is compiled away from the machine that wrote it: by taxihub, and later by everyone who
depends on it. It has to give the same result there. These rules make sure of it, in Taxi, so the CLI and
the hub don't each keep a copy.

### L-01 · Taxi can load a project self-contained

:status[implemented]

`TaxiSourcesLoader` takes one more option: load the project **self-contained**. A self-contained project
uses only the files committed in the package and the packages it depends on. Anything else it reaches for
is an error that names the file and what it reached for, for example:

> taxi.conf reads `GH_PAT` from the environment. A published package must be self-contained: it can only
> use its own files and the packages it depends on.

Every rule is applied by the loader, not by a transpiler. Because of [S-01](#s-01), a transpiler only
sees the files the loader passes in, so a new format gets the rules without doing anything.

A normal load (`taxi build`, the editor, Orbital) isn't self-contained, and works as it does today.

### L-02 · What self-contained rules out

:status[implemented]

- **Environment variables and system properties** in `taxi.conf` and in a format's settings files (`${X}`
  and `${?X}`). A `${...}` naming another key in the same file is fine.
- **`include`** in `taxi.conf` and in settings files.
- **Files outside the package**, through a path, a glob or a symbolic link. This replaces `ProjectPaths`
  in `rdf-to-taxi`. Only the files the loader finds are checked: `sourceRoot`, the files `additionalSources`
  globs match, and the settings files and state files beside them. Files that a format's converter opens
  itself, such as another file an OpenAPI `$ref` names, or a WSDL or XSD import, aren't checked yet.

The network isn't covered yet ([L-05](#l-05)).

Settings files are parsed by the loader, with these rules in a self-contained load, and passed to the transpiler
already read. That way no transpiler can parse them differently.

This replaces two changes made on taxi-lang!727 that applied these rules to every load, not just
self-contained ones: the import profile refusing the environment (123bf3d8), and the unmerged
`PackageHocon` change to `taxi.conf`. Those broke reasonable local use, such as a credential read from the
environment in `~/.taxi/taxi.conf`.

### L-03 · `taxi publish` and taxihub both load self-contained

:status[implemented]

- **`taxi publish`** loads the project self-contained, with state files checked ([S-06](#s-06)), before it
  calls the hub. Problems show on the publisher's machine with a message saying what to change.
- **taxihub** loads the published commit the same way, with the same Taxi code. It keeps no rules of its
  own about formats or config, so a package that skips the CLI fails with the same message.

The hub's worker also runs with no secrets in its environment, and can reach only the git hosts and the
hub. That isn't a second copy of the rules. It's a backstop for code that bypasses the loader, such as a
library inside a converter that opens a URL by itself.

Private git dependencies are fetched with git's own credential helper, as `git clone` is, rather than a
token written into `taxi.conf`. That's why `taxi.conf` doesn't need the environment.

Only the `taxi` CLI does this, as it runs as the person whose credentials they are. The package manager
uses no git credentials unless its caller passes some, so the hub's worker, Orbital and the editor don't
lend theirs to the projects they load.

### L-04 · Files Taxi doesn't load are packaged as they are

:status[implemented]

A package contains every file in the project that git doesn't ignore, including Orbital's config files
(`auth.conf`, `connections.conf`, `env.conf`, `services.conf`). Those are meant to read the environment:
each place Orbital runs supplies its own secrets. Taxi doesn't evaluate them, and neither does taxihub,
so self-contained loading doesn't touch them. They're published as they are, and read later by Orbital.

The user's own `~/.taxi/taxi.conf` isn't part of any project, so it's never published, and can read the
environment.

The line is whether Taxi evaluates a file. If it does, the file follows [L-02](#l-02) when loading
self-contained. If it doesn't, whatever reads it later decides.

### L-05 · No network while loading self-contained

:status[deferred]

A format that can name another file by URL, such as `owl:imports` in RDF or an OpenAPI `$ref`, could
fetch it while taxihub compiles the package. Ruling that out means changes inside each converter, for a
risk that's mostly limited to RDF. Left until the actual risk is clearer. Worth checking first whether
`rdf-to-taxi` fetches `owl:imports` today.

## Caching

> [!NOTE]
> As built ([C-01](#c-01) to [C-04](#c-04)):
>
> - `TranspilerCache` is the one cache. `SourceTranspilerRunner` (which `TaxiSourcesLoader` uses) asks it before
>   running a transpiler. It keeps entries in memory, for the editor's frequent reloads, and on disk, in
>   `.taxi/transpiled/<transpiler class>.json`. Both are found by the same key, so they can't disagree. A
>   project held as content (no directory) is only kept in memory. A self-contained load uses neither.
> - The key is a SHA-256 of: Taxi's version; the transpiler's class; the project's absolute root and its
>   `sourceRoot`; the `additionalSources` entries (key and glob) for the keys the transpiler reads; the
>   project's dependencies (name and version), as a transpiler can report one that's missing ([S-07](#s-07)); and, for
>   each file passed in (settings and state files included), its name, path, language and content. Nothing else
>   in `taxi.conf` is in it: transpilers only use those parts of the project, which `SourceTranspiler`'s
>   documentation now says.
> - The version is Taxi's, from a properties file the compiler's build writes. Every transpiler is released
>   with Taxi, so a transpiler module's own version isn't read. A development build keeps the same
>   `-SNAPSHOT` version as it's rebuilt, so someone changing a transpiler deletes the `.taxi` folder of the project
>   they try it on.
> - Because the key holds the project's location, a moved project is converted again. Paths in an entry are
>   written relative to the project, and an entry naming a path outside it is ignored. So is an entry with a
>   state file that isn't one of the transpiler's, where the loader looks for them, or that's outside the
>   project through a symbolic link. So an entry can't make `taxi build` write a state file anywhere else.
> - An entry is JSON, written and read with Typesafe Config (already used for `taxi.conf`), which needs no
>   reflection in the native CLI. The exception behind a message isn't kept.
> - A glob never passes a transpiler the files in the project's `.taxi` folder.
> - `taxi init` already ignored `.taxi/` (it holds the CLI's `debug.log` too). `taxi publish` warns when the
>   folder exists and git doesn't ignore it.
> - A package never carries the `.taxi` folder, even when git tracks it, and a `.taxi` folder in a package is
>   deleted when the package is unpacked. So a dependency's entries are only ever the ones written on this
>   machine, in its folder under `~/.taxi/repository` (its files are read-only, its folders aren't).
> - `taxi build` already converted once. `Compiler.forPackageWithDependencies` converted twice (once only to read
>   `taxi.conf`), and now converts once.
> - Known gap, as before: the WSDL and XSD converters read the files their files import from disk, and the
>   OpenAPI converter reads the file an external `$ref` names (by an absolute path, or a path from the process's
>   working directory). A change to one the project's glob doesn't match isn't noticed until something else
>   changes, or `.taxi` is deleted.
> - Because a state file is one of the inputs, the build after one that writes a state file converts again
>   once, then uses the cache.

### C-01 · One cache, in the loader

:status[implemented]

`TaxiSourcesLoader` caches what transpilers return. Transpilers don't each build their own cache. Where
it's stored is [C-04](#c-04).

Caching also removes the double conversion in `taxi build` (taxi-lang!718): the name-lock step and the
loader ask for the same conversion, and the second is served from the cache.

### C-02 · The cache key is what the transpiler read

:status[implemented]

The key is:

- the transpiler, and Taxi's version (every transpiler is released with Taxi);
- where the project is, and its `additionalSources` entry;
- the project's dependencies, as a transpiler can report one that's missing ([S-07](#s-07));
- the name, path and content of every file passed in ([S-01](#s-01)), settings files included.

The key covers the content, not modification times. A file saved unchanged hits the cache. The project's
location is part of the key, so a moved project is converted again. Upgrading Taxi changes the version, so
nothing converted by an older converter is reused. A stored entry holds the whole `TranspileResult`, messages
included, so a cached load reports the same problems as a fresh one.

Because transpilers read nothing except what they're given, the key covers everything that can change the
output. That's the main reason [S-01](#s-01) comes first.

### C-03 · One cache entry per transpiler per project

:status[implemented]

A cache entry is one transpiler's whole conversion for one project. RDF has to convert an ontology
together, because terms in one file refer to terms in others. Changing one file converts that project's
files of that format again. Other formats and other projects are unaffected.

Caching each file separately for converters that work file by file (Avro, OpenAPI) would make an edit
cheaper still. It's left out until the editor shows it's needed.

### C-04 · The cache is on disk, in the project's `.taxi` folder

:status[implemented]

The cache is stored in a `.taxi` folder at the project's root, next to `taxi.conf`. It's on disk so that
`taxi build`, which starts a new process each run, gets it too. On something the size of FIBO,
conversion is most of the build. The editor and Orbital use the same folder, so a project converted by
one is converted for all of them.

Keeping it in the project rather than under `~/.taxi` means:

- deleting the folder clears the cache for that project, and nothing else;
- old entries don't build up. The folder holds only the latest entry per transpiler ([C-03](#c-03)), and
  each new entry replaces the last.

Rules:

- **It's never published.** `taxi init` adds `.taxi/` to `.gitignore`. A self-contained load
  ([L-01](#l-01)) never reads the cache, so a cache committed by mistake can't supply Taxi that doesn't
  match the package's files, on taxihub or anywhere else. `taxi publish` warns if `.taxi/` isn't ignored.
- **Dependencies are cached next to the dependency**, in its folder under `~/.taxi/repository`, rather than
  in each project that uses it. A published version never changes, so it's converted once on each machine.
- **Writes are atomic.** The editor and `taxi build` can write the same entry at the same time. Because the
  key is the content, they write the same thing, and the last one wins.
- **A project folder that can't be written is fine.** Orbital often reads projects from a read-only
  mount. The loader then converts without caching, and logs that once.

### C-05 · Converted Taxi published with the package

:status[deferred]

A published package version never changes, so taxihub could convert it once and serve the Taxi alongside
the original files. Consumers wouldn't need to convert it at all. That's left out: with [C-02](#c-02),
each machine converts a dependency once anyway.

## Hosts

### H-01 · Every host carries every transpiler

:status[proposed]

The `taxi` CLI (Java and native), the standalone language server, taxihub's worker and Orbital's schema
server each depend on every converter module.

The native CLI needs reachability metadata for each transpiler's `ServiceLoader` entry and its reflection,
as RDF's has. Each format gets a smoke test that builds a project using it, on both CLI versions.

### H-02 · The language server stops depending on Orbital

:status[proposed]

Once every format is ported, `taxi-lang-server-standalone` drops `schema-server-core`, `vyne-spring`,
jOOQ, `kafka-avro-serializer` and `soap-connector`, and depends on the Taxi converter modules instead.
`TranspilingWorkspaceSourceService` goes: the plain `FileBasedWorkspaceSourceService` loads through
`TaxiSourcesLoader`, which runs the transpilers. The VS Code and IntelliJ extensions then get every
format without Orbital.

## Order of work

1. **Change the interface and load self-contained** ([S-01](#s-01), [S-02](#s-02), [S-05](#s-05),
   [S-06](#s-06), [S-07](#s-07), [S-08](#s-08), [L-01](#l-01) to [L-04](#l-04)). Move `RdfTranspiler` to
   it, and take RDF out of `taxi-cli`. This replaces taxi-lang!727, keeping what still holds from it (the
   public `transpile` entry point, retry messages, docs fixes). taxihub!24 shrinks to loading the
   commit self-contained and mapping errors. Done when FIBO publishes to a local hub and Orbital uses it as
   a dependency, and nothing outside `rdf-to-taxi` imports from it.
2. **Add the cache** ([C-01](#c-01) to [C-04](#c-04)) in `TaxiSourcesLoader`. Then take out
   the double conversion in `taxi build`.
3. **Port the formats** ([D-01](#d-01)), one MR each: Avro, Protobuf, OpenAPI, XSD, then WSDL. Each comes
   with transpiler tests and a CLI smoke test ([H-01](#h-01)). Decide how each one's key moves to `@taxi/`
   ([S-05](#s-05)).
4. **Make the registry sync write `<spec>.taxi.conf`** ([S-04](#s-04)) and delete
   `RegistryManifestOpenApiSpecProvider`.
5. **Remove the ported loaders from Orbital** ([D-02](#d-02)), and call Taxi's transpilers for packages
   pushed as content, which brings back what vyne!2531 drops.
6. **Remove Orbital from the language server** ([H-02](#h-02)).
7. **Add every converter to the taxihub worker** ([H-01](#h-01)).

Until step 5 is done there are two ways of loading these files, Taxi's for RDF and Orbital's for the
rest. That's acceptable only while the move is under way.

## Not in scope

- Changing what the converters produce. This moves where they're called from, not their output.
- `taxi import` and a possible `taxi convert`, for people who want Taxi text written out from a native
  format.
- Moving Taxi's other built-in declarations into taxihub packages. RDF's annotations move as part of
  [S-07](#s-07); the rest are planned separately.
