---
title: Source transpilers in Taxi
description: Move the loading of a project's Avro, OpenAPI, Protobuf, XSD and WSDL files from Orbital into Taxi, as RDF now does, and cache what they convert to.
status: proposed
updated: 2026-12-07
tags: [packages, additional-sources, language-server, rdf, openapi, avro, caching]
---

> [!NOTE]
> The Taxi side is built: the interface, the cache, a transpiler for each format, the CLI and the language
> server. The Orbital and taxihub steps ([D-02](#d-02), [S-04](#s-04), and what's still to do in the
> [order of work](#order-of-work)) aren't.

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
for the converted Taxi. The rule it follows:

> **If `taxi.conf` declares it, Taxi decides what it means.** Orbital decides what happens when it runs.

| Spec | Subject | Status |
|---|---|---|
| [D-01](#d-01) | Taxi loads the files a project keeps in other formats | :status[implemented] |
| [D-02](#d-02) | What stays in Orbital | :status[proposed] |
| [S-01](#s-01) | The loader reads the files and passes them in | :status[implemented] |
| [S-02](#s-02) | A transpiler returns messages placed in the original file | :status[implemented] |
| [S-03](#s-03) | A `@taxi/` key with no transpiler is an error | :status[implemented] |
| [S-04](#s-04) | Settings live in the project | :status[proposed] |
| [S-05](#s-05) | A transpiler reads its `@taxi/` key and its older `@orbital/` key | :status[implemented] |
| [C-01](#c-01) | One cache, in the loader | :status[implemented] |
| [C-02](#c-02) | The cache key is what the transpiler read | :status[implemented] |
| [C-03](#c-03) | One cache entry per transpiler per project | :status[implemented] |
| [C-04](#c-04) | A cache on disk for the CLI | :status[open] |
| [C-05](#c-05) | Converted Taxi published with the package | :status[deferred] |
| [H-01](#h-01) | Every host carries every transpiler | :status[proposed] |
| [H-02](#h-02) | The language server stops depending on Orbital | :status[implemented] |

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
- **Nothing is cached.** Every load converts every file again: in the editor whenever the workspace
  reloads, in Orbital whenever a project changes, and in `taxi build` twice for RDF (once for the name
  lock, once in the loader; see taxi-lang!718).

## Direction

### D-01 · Taxi loads the files a project keeps in other formats

:status[implemented]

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

> [!NOTE] Source maps
> Orbital's loaders keep the converter's source map with the package (`@taxi/sourcemaps`). Two things
> read it at run time: `AvroFormatSpec`, to find the Avro schema a type came from, and `SoapInvoker`, to
> find a service's WSDL.
>
> `TranspileResult` carries the source map, and `TaxiPackageSources` has the one for the project and its
> dependencies. `SourceMap` and `MemberRef` moved from `lang-to-taxi-api` into the compiler for this, in
> the same package, so nothing that imports them changes.
>
> Generated sources and the names converters are given use each file's path from the project root, as
> Orbital's do, so the source map has the same keys as today.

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
   /** The `additionalSources` keys this transpiler reads. The first is the name to use. */
   val sourcesTypes: List<SourcesType>

   /** Whether a file with this name holds settings this transpiler reads. */
   fun isSettingsFile(fileName: String): Boolean = false

   fun transpile(project: TaxiPackageProject, files: List<SourceCode>): TranspileResult
}
```

Orbital can then call the same transpiler for packages pushed as content, and drop its own copy of the
logic.

A format's settings files (the RDF profile and name lock, `xsd.taxi.conf`, an OpenAPI spec's
`<spec>.taxi.conf`) have to be passed in too.

A transpiler says which file names are its settings files (`isSettingsFile`). The loader looks for them in
each directory holding a matched file, and in each directory above it up to the project root, and passes
them in with the matched files. When a glob matches no files but settings files are found, the transpiler
is still called with those, so RDF can report every name its lock file records as removed. That's a short, exact list, and it's the list the cache needs
([C-02](#c-02)). Passing every file under the directory the glob starts from was the other candidate. It
was turned down because a glob such as `**/*.yaml` starts at the project root, so every file in the
project would be read and hashed.

`SourceTranspilers` runs the transpilers. It has one entry point for a project on disk, and one that takes
the files as content, which is the one Orbital calls for a pushed package.

> [!WARNING] Two formats still read files they weren't given
> The XSD and WSDL converters find imported files by location, and changing that means changing the
> converters, which is out of scope.
>
> - **WSDL** is converted from its path when the project is on disk, so the XSDs it imports are found
>   beside it. A WSDL held only as content isn't converted: it's an error on the WSDL.
> - **XSD** imports with a full URL, or listed in `xsdImportOverrides`, are read from there. An import
>   with a relative location fails, as it does in Orbital today.
>
> The cache key doesn't cover those imported files. Editing an imported XSD without touching the file
> that imports it serves the old conversion until the process restarts.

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

Before this, they went to a log line (OpenAPI's "Converted OpenAPI spec … with n errors") or a thrown
exception.

What's built: a file that can't be converted gives an error on that file, and the project's other files
still convert. Messages a converter reports are passed on with their severity. Most are placed at the
start of the file, because the converters don't say where in the file a problem is. Only XSD and RDF
parse errors have a line and column. Placing the rest needs the converters to report positions, which is
outside this work. Problems with the project as a whole go on `taxi.conf`: a transpiler that throws, a
pattern that matches no files, and a `@taxi/` key nothing reads ([S-03](#s-03)).

Files are read as UTF-8 text. A file in another encoding isn't supported.

A transpiler can also return `filesToKeep`: files it wants written into the project, so the next
conversion gives the same result. RDF's name lock is the only one. Only `taxi build` writes them, once the
project compiles without errors, and only when their content changed. The editor, Orbital and plain
loading only read them. A project that isn't on disk has nowhere to write them, so it gets none.

### S-03 · A `@taxi/` key with no transpiler is an error

:status[implemented]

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

### S-05 · A transpiler reads its `@taxi/` key and its older `@orbital/` key

:status[implemented]

The formats were keyed `@orbital/avro`, `@orbital/openapi`, `@orbital/protobuf`, `@orbital/xsd` and
`@orbital/wsdl`. The names to use are now `@taxi/avro` and so on, as RDF moved from `@orbital/rdf` to
`@taxi/rdf` (vyne!2530).

RDF made a clean break, because RDF projects had no users. OpenAPI and Avro projects do. So a transpiler
lists every key it reads (`sourcesTypes`): the `@taxi/` name first, then the older `@orbital/` name.
Existing projects keep working unchanged, and can move to the new name when they like. A project that has
both keys for one format gets the files of both converted together.

The earlier candidate, Orbital renaming the old keys for one release, was turned down: it leaves the CLI
and the editor unable to load a project Orbital can.

One difference between the names: with `@taxi/protobuf`, a proto `import` is found relative to the
directory the glob starts from, as protobuf tools expect. With `@orbital/protobuf` it's relative to the
project root, as Orbital did it.

## Caching

### C-01 · One cache, in the loader

:status[implemented]

`TaxiSourcesLoader` caches what transpilers return. Transpilers don't each build their own cache. The
cache lives in memory for as long as the process does, so the language server and Orbital, which run for
a long time, get the most out of it.

`SourceTranspilers`, which the loader calls, holds the cache.

`taxi build` converts each file once, through the loader. It used to convert RDF a second time for the
name lock. Now everything the build needed from that is in the `TranspileResult`: breaking name changes
are an error on the lock file, each term needing a decision is a warning, and the lock file is one of the
result's `filesToKeep` ([S-02](#s-02)). The build loads, compiles, then writes those files.

### C-02 · The cache key is what the transpiler read

:status[implemented]

The key is:

- the transpiler;
- the project, as read from `taxi.conf`, which includes its `additionalSources` entries;
- the name and content hash of every file passed in ([S-01](#s-01)), settings files included.

The key covers the content, not file paths or modification times. A file saved unchanged hits the cache,
and so does the same dependency used by two projects. The version of the transpiler's module isn't in the
key yet: it can't change while a process runs, so it only matters for a cache on disk ([C-04](#c-04)),
which must add it. A stored entry holds the whole `TranspileResult`, messages
included, so a cached load reports the same problems as a fresh one.

Because transpilers read nothing except what they're given, the key covers everything that can change the
output. That's the main reason [S-01](#s-01) comes first. XSD and WSDL imports are the exception (see
[S-01](#s-01)). A conversion that throws isn't cached, so the next load tries again.

### C-03 · One cache entry per transpiler per project

:status[implemented]

A cache entry is one transpiler's whole conversion for one project. RDF has to convert an ontology
together, because terms in one file refer to terms in others. Changing one file converts that project's
files of that format again. Other formats and other projects are unaffected.

Caching each file separately for converters that work file by file (Avro, OpenAPI) would make an edit
cheaper still. It's left out until the editor shows it's needed.

### C-04 · A cache on disk for the CLI

:status[open]

The memory cache does nothing for `taxi build`, which starts a new process each run. On something the
size of FIBO, conversion is most of the build.

Candidate: the same key ([C-02](#c-02)) indexes files under `~/.taxi/cache/transpiled/`, used by the CLI.
Still to decide: whether the language server and Orbital use it too, and how old entries are removed.

### C-05 · Converted Taxi published with the package

:status[deferred]

A published package version never changes, so taxihub could convert it once and serve the Taxi alongside
the original files. Consumers wouldn't need to convert it at all. That's left out: with [C-02](#c-02),
each machine converts a dependency once anyway.

## Hosts

### H-01 · Every host carries every transpiler

:status[proposed]

The `taxi` CLI (Java and native), the standalone language server, taxihub's worker and Orbital's schema
server each depend on every converter module. With [S-03](#s-03), a host that leaves one out gets a clear
error instead of missing types.

The native CLI needs reachability metadata for each transpiler's `ServiceLoader` entry and its reflection,
as RDF's has. Each format gets a smoke test that builds a project using it, on both CLI versions.

What's built: the `taxi` CLI and the standalone language server carry all six. taxihub's worker and
Orbital's schema server don't yet.

WSDL is the exception on the native CLI. Its converter generates Java classes and compiles them while it
runs, which a native binary can't do, so `taxi build` there reports an error on the WSDL file. On the
Java CLI it needs a JDK, not a JRE. Fixing that means changing how `soap-to-taxi` reads a WSDL.

A host that packs its dependencies into one jar has to merge the `META-INF/services` files, or only one
transpiler is found. The language server's jar does this.

### H-02 · The language server stops depending on Orbital

:status[implemented]

`taxi-lang-server-standalone` no longer depends on `schema-server-core`, and with it `vyne-spring`, jOOQ,
`kafka-avro-serializer` and `soap-connector`. It depends on the Taxi converter modules instead.
`TranspilingWorkspaceSourceService` is gone: the plain `FileBasedWorkspaceSourceService` loads through
`TaxiSourcesLoader`, which runs the transpilers. The VS Code and IntelliJ extensions get every format
without Orbital.

The server also shows conversion problems on the file they're about, and reloads a project when one of
its files in another format, or a settings file, changes on disk. It didn't before.

## Order of work

Done, in Taxi:

1. **The interface** ([S-01](#s-01), [S-02](#s-02), [S-03](#s-03), [S-05](#s-05)), with `RdfTranspiler`
   moved to it.
2. **The cache** ([C-01](#c-01), [C-02](#c-02), [C-03](#c-03)).
3. **The formats** ([D-01](#d-01)): Avro, Protobuf, OpenAPI, XSD and WSDL, each with transpiler tests and
   a CLI smoke test ([H-01](#h-01)).
4. **Orbital removed from the language server** ([H-02](#h-02)).
5. **One conversion in `taxi build`** ([C-01](#c-01)). RDF's name lock, breaking changes and terms
   needing a decision come back in the `TranspileResult`, so the build only loads and compiles.

Still to do:

1. **Make the registry sync write `<spec>.taxi.conf`** ([S-04](#s-04)) and delete
   `RegistryManifestOpenApiSpecProvider`. In Orbital.
2. **Remove the ported loaders from Orbital** ([D-02](#d-02)), and call `SourceTranspilers` for packages
   pushed as content, which brings back what vyne!2531 drops. This has to land with the Taxi upgrade:
   once Orbital is on a Taxi that reads the `@orbital/` keys, its own loaders would convert the same
   files a second time.
3. **Add every converter to the taxihub worker** ([H-01](#h-01)). Until then taxihub rejects a package
   that uses a `@taxi/` key, with the error from [S-03](#s-03).
4. **Decide on the disk cache** ([C-04](#c-04)).

Until Orbital's loaders are removed there are two ways of loading these files. That's acceptable only
while the move is under way.

## Not in scope

- Changing what the converters produce. This moves where they're called from, not their output.
- `taxi import` and a possible `taxi convert`, for people who want Taxi text written out from a native
  format.
- Moving the built-in annotation files (such as RDF's) into taxihub packages. Planned separately. Until
  then, each RDF project keeps its own copy of the annotations, and duplicates are removed on load.
  New formats shouldn't copy that approach.
