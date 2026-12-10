---
version: next
aggregateVersion: 'next'
releaseDate: 2026-12-10
title: next release notes
---
## next
2026-12-10

* feat(cli)!: publish to taxihub, and remove Nexus support ([a9ff438](https://gitlab.com/taxi-lang/taxi-lang/commit/a9ff43881e67539263c04cc503bf11b9efe42b39))


### Bug Fixes

* **ci:** get the native taxi CLI builds passing again ([f52129f](https://gitlab.com/taxi-lang/taxi-lang/commit/f52129fe45fa801b7edb6654fbcf9b15448e9c90))
* **cli:** land the smoke tests and plain-language errors on develop, and update the CLI docs (ORBI-36) ([65f0769](https://gitlab.com/taxi-lang/taxi-lang/commit/65f0769a6480a1b933364faa2c8eb59af6bc566a))
* **cli:** publish checks RDF like build, and CLI fixes from the FIBO run (ORBI-73) ([774a431](https://gitlab.com/taxi-lang/taxi-lang/commit/774a43102b1ea8dfd9f97605bc243a2ecc3bf090))
* **cli:** the native binary builds projects with files in other formats, and fetches git dependencies ([f484e24](https://gitlab.com/taxi-lang/taxi-lang/commit/f484e247707b62ce59bfab320c2293b9ad9a59db))
* **compiler:** apply @Format declared in a type extension (ORBI-109) ([7be5286](https://gitlab.com/taxi-lang/taxi-lang/commit/7be528603eb56aedb7340632774fc42505e5554c))
* **compiler:** apply synonyms declared in enum extensions (ORBI-54) ([00fbaf3](https://gitlab.com/taxi-lang/taxi-lang/commit/00fbaf30890256cd0b5af6ce114867366f182afd))
* **core:** don't render a trailing dot for an argument reference with no path ([95fb219](https://gitlab.com/taxi-lang/taxi-lang/commit/95fb2192a6976440a40ad5d322e5d989839d4bf2))
* **core:** write a negated expression with its ! when generating taxi ([b64e613](https://gitlab.com/taxi-lang/taxi-lang/commit/b64e613b229d296f0a786f575b3a76b25cbf663e))
* **rdf-to-taxi:** name clashing terms after their module, not with a suffix (ORBI-73) ([fba543e](https://gitlab.com/taxi-lang/taxi-lang/commit/fba543e8059abe47105fbad192da520759c1107a))
* **rdf:** make the taxi/rdf dependency optional, as Avro's annotations are ([69b9a1b](https://gitlab.com/taxi-lang/taxi-lang/commit/69b9a1be4d85cd4a95e70a14d6d3be9cde2df7be))
* **schema-writer:** keep lenient enums and quotes inside strings ([6c58175](https://gitlab.com/taxi-lang/taxi-lang/commit/6c58175d51e5584cca0208effc13a9a08ac2004c))
* **taxiql-jvm:** deliver streamed results before a stream error ([11e2d0f](https://gitlab.com/taxi-lang/taxi-lang/commit/11e2d0f8235b0d9b4b8232ca6bbbfe8fd6d58253))


### Features

* **cli:** ship taxi as a native binary that runs without Java ([36253e1](https://gitlab.com/taxi-lang/taxi-lang/commit/36253e10872e25ee9958211060aa75cabda479b0))
* **compiler:** compile a project's RDF files with its sources (ORBI-73) ([9d4cdc0](https://gitlab.com/taxi-lang/taxi-lang/commit/9d4cdc034a2e5f51a5d48b5e0c4118324d1dffbd))
* **compiler:** project a relationship's target end with 'as' (ORBI-73) ([00a9ab1](https://gitlab.com/taxi-lang/taxi-lang/commit/00a9ab1f8c20e1c1ed11d8d5a445bb43ce2c3b05))
* **compiler:** relationships without a fixed source or target (ORBI-73) ([508b2bc](https://gitlab.com/taxi-lang/taxi-lang/commit/508b2bcd8ecd9bcc7f7656dea45a89d490f54cee))
* **language-server:** complete editor support for concepts, intents and relationships (ORB-1245) ([dbd0e2d](https://gitlab.com/taxi-lang/taxi-lang/commit/dbd0e2d18cd84015705b23b5c0c24dc517395941))
* ontology primitives — concept, intent, relationship (ORB-1245) ([7b035fc](https://gitlab.com/taxi-lang/taxi-lang/commit/7b035fc699ea8c89344efcf5a072b955d1926ff8))
* **openapi:** declare satisfies in OpenAPI specs with x-taxi-satisfies (ORBI-130) ([ba129b4](https://gitlab.com/taxi-lang/taxi-lang/commit/ba129b45977200863986fac2985c7a20c14a66b1))
* **package-manager:** packages carry every file git tracks (ORBI-73) ([3358315](https://gitlab.com/taxi-lang/taxi-lang/commit/3358315ff343d1647be9ba3400a211ef372013a9))
* **package-manager:** resolve the dependencies of several projects together ([b568239](https://gitlab.com/taxi-lang/taxi-lang/commit/b5682393a9ec09ff1c083dbcd68104adde1b66dd))
* **packages:** keep converted files on disk, in the project's .taxi folder ([dae8dbd](https://gitlab.com/taxi-lang/taxi-lang/commit/dae8dbdfc37da6883b14ef421ff2999f827e9fd7))
* **packages:** load a project self-contained, for publishing ([e9f61ac](https://gitlab.com/taxi-lang/taxi-lang/commit/e9f61aca8d944266022e336ee145903b9ba92c21))
* **policies:** allow policies against intents, reject concepts (ORBI-73) ([658f101](https://gitlab.com/taxi-lang/taxi-lang/commit/658f1013a9f60e963f519af4962c2bd6e8b37dab))
* **policies:** deprecate internal and external rule scopes (ORBI-22) ([c0249eb](https://gitlab.com/taxi-lang/taxi-lang/commit/c0249eb26aa7f3b6aa14784415f8d87fc7c742d7))
* **policies:** write rules, and policies against services and operations (ORBI-22) ([a77bd58](https://gitlab.com/taxi-lang/taxi-lang/commit/a77bd58135ce408564cd60b4d90878fb2858b44f))
* **rdf-to-taxi:** convert the RDF files a project names under @taxi/rdf (ORBI-73) ([84fde18](https://gitlab.com/taxi-lang/taxi-lang/commit/84fde188f601643c760cc8364b661e9f05af675c))
* **rdf-to-taxi:** import object properties as relationships concepts take part in (ORBI-73) ([bb64b9e](https://gitlab.com/taxi-lang/taxi-lang/commit/bb64b9e25a5169c3ddf6be27e98c55671097160a))
* **rdf-to-taxi:** import OWL/RDF ontologies as Taxi packages (ORBI-73) ([e0ff7e6](https://gitlab.com/taxi-lang/taxi-lang/commit/e0ff7e62c45a123b1877de2166ad4c0e494e2df4))
* **rdf-to-taxi:** the annotations on Taxi converted from RDF come from the taxi/rdf package ([a7513a1](https://gitlab.com/taxi-lang/taxi-lang/commit/a7513a167af8ab630709d23a1c37f4295c365622))
* **rdf-to-taxi:** write unmapped vocabularies in their own namespace (ORBI-73) ([91be57f](https://gitlab.com/taxi-lang/taxi-lang/commit/91be57fd647db64a09faa90c2194e7eb43d0f8a2))
* Taxi converts a project's Avro, OpenAPI, Protobuf, XSD and WSDL files ([033e1cf](https://gitlab.com/taxi-lang/taxi-lang/commit/033e1cfd8677857522bf81b36cb0445b79377564))


### BREAKING CHANGES

* Nexus repositories are no longer supported, for reading
or publishing. A repository's type now defaults to taxihub. A
credentials entry must hold a token; username and password are no
longer accepted.

Co-Authored-By: Claude Fable 5.2 <noreply@anthropic.com>



