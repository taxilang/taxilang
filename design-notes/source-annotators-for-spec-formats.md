# Source annotators for Avro, XSD, WSDL and Protobuf

Status: findings, before implementation (2026-10-12)

## 1. Summary

Each spec format Taxi generates from already has a convention for carrying taxi metadata inside
the spec. For example, a field can declare which taxi type it is, and the generator reads that
declaration:

| Format   | Convention                                                         | Reader                                        |
|----------|--------------------------------------------------------------------|-----------------------------------------------|
| OpenAPI  | `x-taxi-type: { name, create }` on a schema object                  | `swagger2taxi` (`TaxiExtension`)               |
| Avro     | `"taxi.dataType": "Name"` or `{ "name": …, "create": … }` on a field | `AvroTypeMapper` (`TAXI_TYPENAME`)             |
| XSD      | `taxi:type`, `taxi:create`, `taxi:createsType` (namespace `http://taxilang.org/`) | `XsdTaxiTypeDeclarations`       |
| WSDL     | XSD's convention, in the WSDL's `<types>` schema or in imported XSDs | `soap-to-taxi`, via `xsd2taxi`                 |
| Protobuf | the field option `[(taxi.dataType)="Name"]`                         | `ProtobufTypeMapper`                           |

Only OpenAPI can also go the other way: write metadata *into* the spec. That's what tools like
Orbital's import wizard need, so a user can link a field to a shared type and keep the spec as
the source of truth instead of editing generated Taxi. The contract for this already exists:
`SourceAnnotator` and `SourceMap.locations` in `lang-to-taxi-api`, added in `e413eb8e`
("source locations, source annotators and type recommendation, with OpenAPI first"). Its doc
comment already names the Avro, Protobuf and XSD conventions above as the intended ones.

This note records what each remaining format needs to reach parity with OpenAPI, and where the
formats differ in ways that affect the design. It's a precursor: no implementation decisions
here are final.

Why this matters downstream: Orbital's "add as-is" import mode keeps the original spec in the
project. Without a writer, edits made in the review step can't be stored anywhere for these
formats, so Orbital drops them with a warning (see §6).

## 2. How OpenAPI does it (the reference)

Two pieces, both in `swagger2taxi`:

**Locating elements, at generation time**

- `OpenApiSourceDocument` parses the spec text with Jackson (JSON or YAML), then streams it
  once more to index where every value starts: JSON pointer → `SourceLocation(line, column)`.
  Jackson's tree keeps no positions, hence the second pass.
- `OpenApiPointers` is the single place that builds pointers
  (`#/components/schemas/Pet/properties/id`, request and response body schemas, parameter
  schemas). The generator and the annotator both use it, so they agree on addresses.
- As the type and service mappers generate each member, `locate(member, pointer)` turns the
  pointer into a `CompilationUnit`: the file name, the element's text, and its line and column.
  It records that in `SourceMap.locations`, keyed by `MemberRef`.

**Writing, at edit time**

- `OpenApiSourceAnnotator.apply(document, edits)` takes edits that each carry the member's
  `CompilationUnit`. It re-indexes the document, maps each line and column back to a pointer
  (`pointerAt`), and resolves every edit before changing anything.
- `SetType` replaces `x-taxi-type` whole, as `{ name, create }`, so nothing from an old
  extension survives a change of type. `SetDescription` sets `description`.
- Edits that can't be applied are returned in `notApplied`, each with a reason worded for the
  user:
  - no element starts at that location (the document changed since it was generated);
  - the element isn't an object;
  - the element is a `$ref` (OpenAPI ignores siblings of `$ref`, so the user is told to edit
    the referenced component instead).

**Known limitations to carry forward or fix**

- **The whole tree is rewritten.** The spec is parsed into a tree, changed and serialised, so
  comments are lost and quoting and key order follow Jackson's. The doc comment names
  in-place text editing as the follow-up.
- **Elements are matched by line and column, not by pointer.** That's deliberate, because
  `CompilationUnit` is what generated objects already carry. But any change to the document
  between generating and annotating makes edits fail.

## 3. Where each format is today

| | OpenAPI | Avro | XSD | WSDL | Protobuf |
|---|---|---|---|---|---|
| Parser | Jackson + swagger-parser | Apache Avro `Schema.Parser` | XSOM | CXF + XSOM | Square Wire |
| Reads taxi metadata | yes | yes | yes | yes (XSD rules) | yes |
| Can express `create` | yes | yes (object form only) | yes | yes | **no** |
| Members that can carry metadata | schema objects | fields (full), type schemas (string form) | `xs:element` only, not `xs:attribute` | as XSD | fields only |
| `SourceMap.types` / `services` (which file) | yes | yes | **no** | yes | **no** |
| `SourceMap.locations` (where in the file) | yes | **no** | **no** | **no** | **no** |
| Element positions available from the parser | stream pass | stream pass needed (JSON) | `XSComponent.getLocator()` | `getLocator()`, but in the `.wsdl` file | `Location` on every element |
| `CompilationUnit` on generated members | per element, with position | per *type*: `schema.toString(true)`, no position | none | none | `CompilationUnit.unspecified()` everywhere |
| `SourceAnnotator` | `OpenApiSourceAnnotator` | none | none | none | none |

## 4. Per-format findings

### 4.1 Avro

**Reading**

- `Schema.Field.getTaxiMetadata` accepts two forms:
  - a string, `"taxi.dataType": "com.example.Actor"`, which uses the default for where it's
    declared: on a field, link to an existing type; on a model, create one;
  - an object, `"taxi.dataType": { "name": "com.example.StageHand", "create": true }`.
- `taxi.dataType` is also read from a *schema* (`schema.getProp`) for records, enums, maps and
  primitives. Through that path only the string form is read, so `create` comes from the
  default. That means **there are two places a declaration can live**:
  1. on the field object, next to `"name"` and `"type"`;
  2. on an inline type schema, as in `"type": { "type": "string", "taxi.dataType": "…" }`.

  The writer must choose one. The field is the natural target for a member edit, and it's the
  only place `create` is fully supported.

**Locating**

- `.avsc` is JSON, so OpenAPI's approach carries over almost unchanged: stream with Jackson and
  index pointers like `/fields/3`, or `/fields/1/type/fields/0` for a nested record.
- `avroCompilationUnit` builds one per *type*, holding the re-serialised schema
  (`schema.toString(true)`) rather than the original text, and no position. The generator would
  need to record a unit for each field, taken from the original text.
- **Named type references.** Here `"type": "Person"` refers to a record defined earlier. As with
  OpenAPI's `$ref`, an edit to the field is fine, but an edit meant for the *type* has to go to
  the defining record.
- **Unions.** Here `["null", {…}]`: the annotation goes on the field, not inside the union.

**Writing**

- **Always write the object form**, `{ "name", "create" }`, so `create` is explicit and isn't
  inferred from where the annotation sits.
- **Comments.** The test fixtures (`film.avsc`) contain `//` comments, and the Avro parser
  accepts them. Rewriting the whole tree, as OpenAPI does, would drop them. In-place text
  editing matters more here than for OpenAPI.
- **The field is the only place to edit.** Avro fields have no `$ref`-style indirection, so
  every field can be annotated.

**Downstream: the original file is needed at runtime.** Orbital decodes Avro messages with the
original schema, so for Avro "add as-is" is the only import mode that keeps working. Converting
to Taxi throws the schema away. That's a reason for annotators to exist, not something they
change.

### 4.2 XSD

**Reading**

- `XsdTaxiTypeDeclarations` reads foreign attributes in the `http://taxilang.org/` namespace:
  - `taxi:type="Name"` plus an optional `taxi:create="true"`;
  - or the shorthand `taxi:createsType="Name"`.
- **Only element declarations are read.** `xsd2taxi`'s `TaxiGenerator.parseElement` reads
  `taxi:*` attributes from the `XSElementDecl`'s foreign attributes. There's no reader for
  `xs:attribute`, `complexType` or `simpleType`. So:
  - a member generated from an XML *attribute* can't carry a taxi type at all today;
  - a type can't be named once on a shared named type; it has to be named on each element that
    uses it.

  Either the reader is extended, which is a reader change and has to land with or before the
  writer, or those edits are `notApplied`.
- On a global element the annotation applies wherever the element is used with `ref="…"`.
- The deprecated `TaxiTypeReference` still exists next to `SchemaMetadataTaxiDefinition`.

**Locating**

- Every XSOM component exposes `getLocator()` (a SAX `Locator` giving system id, line and
  column). The generator can record a `CompilationUnit` per element and attribute cheaply.
- xsd2taxi produces **no `SourceMap` at all**, not even the type-to-file map. Avro and WSDL
  have that map.
- **Imports and includes** (`xs:import`, `xs:include`) mean a member can come from a file other
  than the one being imported. The locator's system id identifies the file. The annotator
  contract is one document at a time, so callers have to group edits by file.

**Writing**

- XML must be rewritten while keeping namespace prefixes, formatting and comments. This is
  harder to get exactly right than JSON. The two options:
  - a DOM round trip, which is simple but reformats the file;
  - targeted text insertion at the element's start tag, using the locator, which keeps the
    file as written.
- **The `taxi` namespace may need declaring.** If `xmlns:taxi="http://taxilang.org/"` isn't
  declared, the writer adds it to the schema root. The prefix may already be in use for
  another namespace, so the writer should look up the prefix bound to the taxi namespace
  rather than assume `taxi`.
- **Which attribute form to write.** One option is the explicit pair (`taxi:type` plus
  `taxi:create`) every time; the other uses `createsType` when `create` is true. Explicit is
  simpler to replace cleanly.
- **Where the annotation goes.** Always on the `xs:element`, because that's all the reader
  understands. A `ref="…"` element points at a global element, as `$ref` does. It's a
  `notApplied` case: the user is pointed at the global element. Members from `xs:attribute` are
  `notApplied` until the reader supports them.

**Orbital-side observation.** A project's `xsd.taxi.conf` (or equivalent per-format config)
isn't applied when previewing an import. That's the importer's gap, not taxi's, but it means a
previewed result can differ from what the project loader produces.

### 4.3 WSDL

**Reading**

- Types come from the WSDL's embedded `<types>` schema, plus any imported XSDs
  (`soapTypeMapper.parseTypes`), all through xsd2taxi. So the convention is XSD's.
- `generateTaxiDocument(wsdlSource: String)` writes the source to a **temp file** and generates
  from its URL. Each generated service's `@SoapService` annotation then carries that temp file's
  URL (`SoapAnnotations.soapService(wsdlURL.toExternalForm())`).
  - In Orbital, if the generated Taxi is kept ("convert to Taxi" mode), the service points at a
    file that no longer exists.
  - So, as with Avro, the original file is needed at runtime, and as-is is the only import mode
    that keeps working.

**Locating**

- The XSOM locator for the embedded schema gives positions in the `.wsdl` file. Whether XSOM
  reports positions relative to the WSDL file or to the extracted `<types>` fragment has to be
  checked: it depends on how CXF / `SoapTypeMapper` hands the schema to XSOM. **This is the
  main unknown for WSDL.**
- `SourceMap.forMembers(sourceNames, …)` maps every type and service to *all* the WSDL and XSD
  sources. That says "one of these files", not which one.

**Writing**

- **Reuse the XSD annotator** on the `<types>` fragment, or on an imported XSD. That needs:
  - the XSD annotator to work on an XML element inside a larger document, not only on a
    standalone schema file;
  - the `xmlns:taxi` declaration placed correctly: on the embedded `xs:schema` element, or on
    the WSDL root.
- **Operations and messages** (`wsdl:operation`, `wsdl:message`) have no taxi convention. Only
  types can be annotated. `canApply` / `notApplied` should say so for edits aimed at service
  members.

### 4.4 Protobuf

**Reading**

- `ProtobufTypeMapper.getFieldTypeOrCollectionMemberType` reads field options whose member is
  `taxi.dataType`. A declared name is always treated as an **import**
  (`UnresolvedImportedType`).
- **There's no `create` equivalent.** Protobuf can only link to types that already exist. Adding
  creation needs a second option (for example `taxi.createType`), or an option whose value is a
  message, plus generator support.
- Only fields are read. There's no message-level option for naming the generated model.

**Locating**

- Wire attaches a `Location` (path, line, column) to every `ProtoFile`, `MessageType` and
  `Field`, so recording positions is just passing them through.
- Today every `CompilationUnit` is `unspecified()`, and **no `SourceMap` is produced at all**.

**Writing**

- **The option must be declared, or the file won't compile.** `(taxi.dataType)` resolves only
  if the file imports a proto that declares it. The test fixture uses
  `import "org/taxilang/dataType.proto"` with
  `extend google.protobuf.FieldOptions { optional string dataType = 50002; }`. The first time
  the writer annotates a file, it has to:
  - add the import, unless it's already there;
  - make sure the declaring proto can be resolved. Either Taxi ships it, put on the loader's
    import path, or the caller writes it next to the specs.

  **This needs a decision.** It also means:
  - the field number `50002` becomes a published contract;
  - the canonical package and path of `dataType.proto` need fixing.
- **Text editing is straightforward.** Wire can print a schema back out (`toSchema()`), but that
  reformats the file. Field declarations have a regular shape, `type name = tag [options];`, so
  editing in place is low-risk. The writer:
  - adds `[(taxi.dataType)="…"]` before the `;`;
  - or adds an entry to an existing `[...]` list;
  - or replaces an existing `taxi.dataType` value.

  This keeps comments and layout, which OpenAPI's writer doesn't yet do.
- `SetType(create = true)` is a `canApply = false` case until §4.4's `create` question is
  settled.

**Downstream.** Orbital locates imports between `.proto` files assuming they're under the
project's `protobuf/` folder.

## 5. Cross-cutting challenges

1. **Rewrite the tree or edit the text in place.** OpenAPI rewrites the whole tree. For Avro
   (comments in practice), XSD/WSDL (prefixes, formatting) and Protobuf (formatting, comments),
   that's a worse trade, because users read these files. Proposal: make in-place text editing
   the default for the new annotators, using the recorded position. Drop to a tree rewrite only
   where in-place editing can't be made safe. Then decide whether OpenAPI follows.
2. **Declaring what the annotation needs.**
   - XSD/WSDL need the namespace declared.
   - Protobuf needs an import, and a declaring file that exists.
   - Avro and OpenAPI need nothing.

   The annotator contract returns one rewritten document. Protobuf's declaring file may be a
   second file, so the contract may need a way to report "this file also needs to exist", or
   Taxi ships the file and adds it to the import path itself.
3. **`create` isn't supported the same way everywhere.**
   - OpenAPI and XSD: explicit.
   - Avro: explicit only in the object form, on fields.
   - Protobuf: not supported.

   `canApply` covers the difference, but Orbital's UI will need to know per format whether
   "create a new type" is possible. That's worth exposing as a capability of the annotator.
4. **Indirection.** OpenAPI's `$ref`, Avro's named type references, and XSD's `ref=` elements
   and named types all separate *where a member is used* from *where its type is declared*.
   Each annotator needs the same rule and the same user-facing message as OpenAPI: annotate the
   declaration, and report the use as `notApplied` with a pointer to the declaration.
5. **Several files.** Imported and included XSDs, a WSDL plus its XSDs, and Protobuf imports
   all mean one generation spans several files. `SourceMap.locations` already carries the file
   in each `CompilationUnit`. Callers group edits by file and call the annotator once per file.
   Nothing to change in the contract, but each generator must record the *right* file in its
   `CompilationUnit`, not the entry file. Today's `forMembers(allSourceNames, …)` doesn't do
   that.
6. **Consistent `SourceMap`s.** XSD and Protobuf produce none, Avro and WSDL produce the
   type-to-file map only, and only OpenAPI produces locations. Bringing every generator up to
   the same level is a precondition, and it's useful by itself: Orbital uses `SourceMap.types`
   to find which file to re-parse for Avro and Protobuf serde.
7. **Round-trip tests as the contract.** For each format: generate, annotate, regenerate, and
   check the member now has the requested type and `create`. Using the existing reader as the
   oracle keeps the writer and the reader from drifting apart, which is the property
   `OpenApiPointers` gives OpenAPI.

## 6. Downstream: how Orbital uses this

- Orbital's import pipeline has a `SourceAnnotatingConverter` hook. `SwaggerSchemaConverter`
  implements it using `OpenApiSourceAnnotator`.
- The new converters for Avro, XSD and WSDL (Orbital `SourceGeneratorSchemaConverter`, wrapping
  Taxi's source generators) don't implement it yet, so in "add as-is" mode, type edits from the
  review step are dropped with a warning.
- Once an annotator exists for a format, the Orbital change is small: implement
  `SourceAnnotatingConverter` with that annotator.
- For Avro and WSDL, "add as-is" is the only import mode that works at runtime (§4.1, §4.3), so
  without annotators, linking types for these formats isn't possible at all through the UI.

## 7. Suggested order

1. **Avro.** JSON, so it reuses the OpenAPI indexing approach. Has `create`. Most valuable,
   because as-is is its only working import mode.
2. **XSD.** Locator positions are free. The main work is a safe XML writer and namespace
   handling.
3. **WSDL.** Reuses the XSD writer, after resolving how the embedded schema's positions are
   reported (§4.3).
4. **Protobuf.** Positions are free and text editing is easy, but it first needs decisions on
   where `dataType.proto` lives and whether, and how, to support `create`.

For each format:

1. generator records `SourceMap.locations` (and `types`/`services` if missing);
2. `SourceAnnotator` implementation in the format's module, next to its reader;
3. round-trip tests (§5.7);
4. Orbital wiring as a separate change.

## 8. Open questions

- In-place text editing as the default for new annotators? And does OpenAPI move to it too?
- Protobuf:
  - Where does `dataType.proto` live: shipped by Taxi, or written into the project?
  - Is field number `50002` the published one?
  - Should Protobuf gain `create`?
- Avro: write only on fields (object form), or also on inline type schemas?
- XSD: should the reader learn `taxi:type` on `xs:attribute` (and on named types) before the
  writer is built, so that every generated member can be annotated?
- Should annotators expose their capabilities (for example `supportsCreate`) as a property,
  rather than callers probing `canApply` with sample edits?
