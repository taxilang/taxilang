---
version: next
aggregateVersion: 'next'
releaseDate: 2026-04-24
title: next release notes
---
## next
2026-04-24

### Bug Fixes

* **assignability:** fix isAssignable() for arrays when not using structural compatibility ([0b3270c](https://gitlab.com/taxi-lang/taxi-lang/commit/0b3270c184208900fbfb907d423fb18c5d06e5bd))
* **compiler:** fix incorrect "Enum does not contain a member of" errors ([671aa45](https://gitlab.com/taxi-lang/taxi-lang/commit/671aa45bc4f32e8e589c46405c6f1d746bc25792))
* **compiler:** fix incorrect error in else block type matching ([3dfdbdb](https://gitlab.com/taxi-lang/taxi-lang/commit/3dfdbdb45ca6dd8cb64b4e31c4b9861eaf14bf23))
* **compiler:** resolve error where maps cannot be instatiated ([f0f2f2e](https://gitlab.com/taxi-lang/taxi-lang/commit/f0f2f2eed1503a6789e69647f47715761157d903))
* **compiler:** support excluding imports by package, to allow modification of packages while importing base schema ([3aaa60b](https://gitlab.com/taxi-lang/taxi-lang/commit/3aaa60ba49bd49bdce36b066844687736a53f53a))
* **core:** memoize referencedTypes as previous implementation lead to excessive memory allocation ([36a5f4b](https://gitlab.com/taxi-lang/taxi-lang/commit/36a5f4b759f4e8937a55c6043f1db767e0e9eb24))
* **core:** move unescaping of reserved words to the grammar ([6f9bffb](https://gitlab.com/taxi-lang/taxi-lang/commit/6f9bffb4e923268ab19ad6a9b40ccb6ef9d5b6dd))
* **docs:** fix incorrect examples for noneOf() and allOf() ([255941d](https://gitlab.com/taxi-lang/taxi-lang/commit/255941d2f1ea7b78520d04eb678131244a9c2626))
* **docs:** fix incorrect examples for noneOf() and allOf() ([21988da](https://gitlab.com/taxi-lang/taxi-lang/commit/21988da317680a6c8d5c9cf726557a4a49a6c1e5))
* **docs:** fix incorrect examples for noneOf() and allOf() ([11af2e6](https://gitlab.com/taxi-lang/taxi-lang/commit/11af2e6f12a55cb92583b52e3b9ca78935dd5bd9))
* **http:** added missing verbs OPTIONS and HEAD ([2167efb](https://gitlab.com/taxi-lang/taxi-lang/commit/2167efb7cdb71a005b903dcc08686a292a6f1325))
* **http:** take first http annotation ([bf40e27](https://gitlab.com/taxi-lang/taxi-lang/commit/bf40e275252da325419009f945ea302de35496b9))
* **java2taxi:** support generation of map types ([5d23808](https://gitlab.com/taxi-lang/taxi-lang/commit/5d2380841fba174083b85431081ee4e4c14aea76))
* **package-manager:** clean up git workspace directory path resolution ([b22d98b](https://gitlab.com/taxi-lang/taxi-lang/commit/b22d98bf6ac565a3ace70fba84e3f2d803da00b7))
* **package-manager:** upgrade maven-resolver to 2.x to resolve plexus-utils CVE-2025-67030 ([7aa7f35](https://gitlab.com/taxi-lang/taxi-lang/commit/7aa7f35815ebe163ab84f4938ae5ec3cea330b81))


### Features

* **compiler:** restore duplicate type and service error detection ([b8015d9](https://gitlab.com/taxi-lang/taxi-lang/commit/b8015d92c273981fb9e5a98ca5f4edf8c1ea723f))
* **core:** support merging and serialization of compiler options ([7a50496](https://gitlab.com/taxi-lang/taxi-lang/commit/7a50496fc82b61fb62fb71c01a2bf07538c051cc))
* **jvm:** added taxiql-jvm and taxi2java modules ([ad1af78](https://gitlab.com/taxi-lang/taxi-lang/commit/ad1af78762c1c5e36955795294607a4e32a6e03c))
* **language-server:** add context help and diagnostics for taxi.conf files ([1de0eab](https://gitlab.com/taxi-lang/taxi-lang/commit/1de0eaba91ecebe29027caeed3369d55c601e643))
* **package-manager:** support subdirectory path in git dependencies [ORB-1114] ([187e4f8](https://gitlab.com/taxi-lang/taxi-lang/commit/187e4f8f265b7988fffcd32ef4ee73838ae332f1)), closes [orbitalapi/monorepo#0](https://gitlab.com/orbitalapi/monorepo/issues/0)
* **stdlib:** add parseJson function ([687f456](https://gitlab.com/taxi-lang/taxi-lang/commit/687f456aba68549f42176aa3dd28bcc4f481c1e4))
* support filtering of imports in the compiler ([5027557](https://gitlab.com/taxi-lang/taxi-lang/commit/5027557f8a9ffda5f67d9c8467ea4f7442529abc))
* **taxiql-jvm:** add parameterized query support and QueryMessage transport protocol ([f4a9b34](https://gitlab.com/taxi-lang/taxi-lang/commit/f4a9b347f3812ef4f14a413e7c06ad5a787f6c79))
* **taxiql-jvm:** detect SSE error events and surface as QueryFailureException [ORB-1107] ([8f15bea](https://gitlab.com/taxi-lang/taxi-lang/commit/8f15bea1708e0682de4135ae1594f6b1f53dac65))



