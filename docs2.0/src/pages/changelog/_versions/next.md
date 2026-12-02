---
version: next
aggregateVersion: 'next'
releaseDate: 2026-12-02
title: next release notes
---
## next
2026-12-02

* feat(cli)!: publish to taxihub, and remove Nexus support ([a9ff438](https://gitlab.com/taxi-lang/taxi-lang/commit/a9ff43881e67539263c04cc503bf11b9efe42b39))


### Bug Fixes

* **cli:** land the smoke tests and plain-language errors on develop, and update the CLI docs (ORBI-36) ([65f0769](https://gitlab.com/taxi-lang/taxi-lang/commit/65f0769a6480a1b933364faa2c8eb59af6bc566a))
* **compiler:** apply @Format declared in a type extension (ORBI-109) ([7be5286](https://gitlab.com/taxi-lang/taxi-lang/commit/7be528603eb56aedb7340632774fc42505e5554c))
* **compiler:** apply synonyms declared in enum extensions (ORBI-54) ([00fbaf3](https://gitlab.com/taxi-lang/taxi-lang/commit/00fbaf30890256cd0b5af6ce114867366f182afd))


### Features

* **cli:** ship taxi as a native binary that runs without Java ([36253e1](https://gitlab.com/taxi-lang/taxi-lang/commit/36253e10872e25ee9958211060aa75cabda479b0))
* **compiler:** project a relationship's target end with 'as' (ORBI-73) ([00a9ab1](https://gitlab.com/taxi-lang/taxi-lang/commit/00a9ab1f8c20e1c1ed11d8d5a445bb43ce2c3b05))
* **compiler:** relationships without a fixed source or target (ORBI-73) ([508b2bc](https://gitlab.com/taxi-lang/taxi-lang/commit/508b2bcd8ecd9bcc7f7656dea45a89d490f54cee))
* **language-server:** complete editor support for concepts, intents and relationships (ORB-1245) ([dbd0e2d](https://gitlab.com/taxi-lang/taxi-lang/commit/dbd0e2d18cd84015705b23b5c0c24dc517395941))
* ontology primitives — concept, intent, relationship (ORB-1245) ([7b035fc](https://gitlab.com/taxi-lang/taxi-lang/commit/7b035fc699ea8c89344efcf5a072b955d1926ff8))
* **package-manager:** resolve the dependencies of several projects together ([b568239](https://gitlab.com/taxi-lang/taxi-lang/commit/b5682393a9ec09ff1c083dbcd68104adde1b66dd))
* **policies:** deprecate internal and external rule scopes (ORBI-22) ([c0249eb](https://gitlab.com/taxi-lang/taxi-lang/commit/c0249eb26aa7f3b6aa14784415f8d87fc7c742d7))
* **policies:** write rules, and policies against services and operations (ORBI-22) ([a77bd58](https://gitlab.com/taxi-lang/taxi-lang/commit/a77bd58135ce408564cd60b4d90878fb2858b44f))
* **rdf-to-taxi:** import object properties as relationships concepts take part in (ORBI-73) ([bb64b9e](https://gitlab.com/taxi-lang/taxi-lang/commit/bb64b9e25a5169c3ddf6be27e98c55671097160a))
* **rdf-to-taxi:** import OWL/RDF ontologies as Taxi packages (ORBI-73) ([e0ff7e6](https://gitlab.com/taxi-lang/taxi-lang/commit/e0ff7e62c45a123b1877de2166ad4c0e494e2df4))
* **rdf-to-taxi:** write unmapped vocabularies in their own namespace (ORBI-73) ([91be57f](https://gitlab.com/taxi-lang/taxi-lang/commit/91be57fd647db64a09faa90c2194e7eb43d0f8a2))


### BREAKING CHANGES

* Nexus repositories are no longer supported, for reading
or publishing. A repository's type now defaults to taxihub. A
credentials entry must hold a token; username and password are no
longer accepted.

Co-Authored-By: Claude Fable 5.2 <noreply@anthropic.com>



