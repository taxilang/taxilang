# Real ontologies used by `RealOntologiesTest`

Copies of published ontologies, so the importer is tested against real, non-trivial input.
They're pinned to the versions below, so upgrading one is a deliberate change.

## `fibo-and-commons.zip`

The production ontologies of FIBO, the Financial Industry Business Ontology, with the parts of the
OMG Commons Ontology Library that FIBO imports.

- FIBO: https://github.com/edmcouncil/fibo, commit `33a92cd342` (2026-10-27).
  Every `.rdf` file under `ACTUS`, `BE`, `BP`, `CAE`, `DER`, `FBC`, `FND`, `IND`, `LOAN`, `MD` and `SEC`,
  except the `All*`, `About*` and `Metadata*` files, which only import other files.
  MIT licence, copyright EDM Council, Inc.
- OMG Commons: https://www.omg.org/spec/Commons/, version 2022-11-01, under `commons/`.
  MIT licence, copyright Thematix Partners LLC and EDM Council, Inc.

## `qudt/`

The QUDT schema, `SCHEMA_QUDT.ttl` and `SCHEMA_QUDT-DATATYPE.ttl`, from
https://github.com/qudt/qudt-public-repo, commit `f78239ebda` (2026-11-23).
The QUDT vocabularies (units, quantity kinds and so on) aren't included: they're individuals, which the importer
counts and leaves out.

The QUDT Ontologies are issued under a Creative Commons Attribution 4.0 International License (CC BY 4.0),
available at https://creativecommons.org/licenses/by/4.0/. Attribution: QUDT.org.
