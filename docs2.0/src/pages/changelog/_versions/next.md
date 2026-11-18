---
version: next
aggregateVersion: 'next'
releaseDate: 2026-11-18
title: next release notes
---
## next
2026-11-18

### Bug Fixes

* **ci:** fix IntelliJ plugin publishing and make npm publishing re-runnable ([057f618](https://gitlab.com/taxi-lang/taxi-lang/commit/057f618351dddbc36f90190705b7610a270ffd12))
* **ci:** install GraalVM directly in the macOS codegen build ([7455d64](https://gitlab.com/taxi-lang/taxi-lang/commit/7455d64388498d1cfc57d03db6b4abc2c3782f18))
* **ci:** move macOS codegen build to the macos-26-xcode-26 image ([2eebac6](https://gitlab.com/taxi-lang/taxi-lang/commit/2eebac672fc441fa61d90fb9c059c3c047db73bd))
* **ci:** pause Maven Central publishing and move all npm publishing to trusted publishing ([51d6f1f](https://gitlab.com/taxi-lang/taxi-lang/commit/51d6f1fa41cf5abae519f2ce9dd546ab27b45a8a))
* **ci:** publish codegen npm packages with npm trusted publishing ([4d9b3bf](https://gitlab.com/taxi-lang/taxi-lang/commit/4d9b3bf7d890a577a2617282291e1f78158fa651))
* **ci:** resolve Maven dependencies via Google's Maven Central mirror ([caebb71](https://gitlab.com/taxi-lang/taxi-lang/commit/caebb718534d23ca777fa835611d0cadfb2af6b0))
* **cli:** init/orbital/kotlin-plugin fixes (ORB-1248, ORB-1249, ORB-1250, ORB-1252) ([d8589a4](https://gitlab.com/taxi-lang/taxi-lang/commit/d8589a4c69b0fd135b3437e805dc16e9bc0617c8))
* **compiler:** only consider symbols of the requested kind when resolving short names ([a4e5dc2](https://gitlab.com/taxi-lang/taxi-lang/commit/a4e5dc2f31fab3fddc27c89a252c56333a801667))
* **core-types:** compute definitionHash for types that refer to themselves ([a7d0237](https://gitlab.com/taxi-lang/taxi-lang/commit/a7d02370e757ab0396268cb9599cf3923f5a2eae))
* **lsp:** imports used only by annotations are no longer reported as unused (ORB-1268) ([a36e685](https://gitlab.com/taxi-lang/taxi-lang/commit/a36e6859e14cd33d0eba8771adf1031119d5bc4e))
* **openapi:** generate taxi from OpenAPI 3.1 specs ([72fc489](https://gitlab.com/taxi-lang/taxi-lang/commit/72fc4899762e77c8bde13471e7eb9dac2d918444))
* **ts-sdk:** get the TypeScript client, codegen and React example working ([53ed29b](https://gitlab.com/taxi-lang/taxi-lang/commit/53ed29b318246f287b2cb8e294db7cf039cf9920))


### Features

* **docs:** serve docs as markdown and add llms.txt / llms-full.txt ([55d4bcd](https://gitlab.com/taxi-lang/taxi-lang/commit/55d4bcdb6f6332705a60f3154a8825bb90168fcb))
* **generators:** source locations, source annotators and type recommendation, with OpenAPI first ([e413eb8](https://gitlab.com/taxi-lang/taxi-lang/commit/e413eb8ef9fb7b68fdeca62436fe07d7ebe2c051))
* **openapi:** declare taxi annotations in specs with x-taxi-annotations ([e2d169c](https://gitlab.com/taxi-lang/taxi-lang/commit/e2d169c5c3b06d99032eab68feaba12d7901399b))


### Performance Improvements

* **compiler:** 3-4x faster Taxi and TaxiQL compilation ([d21a403](https://gitlab.com/taxi-lang/taxi-lang/commit/d21a4030111b684c9738e2c5e9b04825721769e8))



