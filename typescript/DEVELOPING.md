Brain dump of notes for building / developing the typescript code-gen toolchain

## Native image / Codegen CLI

Our npm tooling calls a native image for the compiler.
These are built on Gitlab by creating the `taxiql-code/taxiql-codegen-cli` project.

These are then copied to `typescript/taxiql-codegen/packages/{os}/` and npm published.

Each of these is then an optional dependency on the `@orbitalhq/taxiql-codegen` package, which is OS-specific.

Npm picks the correct one for the users OS when doing an `npm install`.

## Versioning

The client, the codegen and its native binaries are versioned and released with the rest of Taxi (see
[Release Process](README.md#release-process)), so all of them at one version work together. The code
the codegen generates imports from `@orbitalhq/taxiql-client`, so keep the two at the same version.

## Building / testing

The packages depend on each other through the file system, not npm:

```sh
cd typescript/taxiql-client && npm install && npm run build
cd ../taxiql-codegen && npm install && npm run build
```

The codegen CLI it calls is built from `taxiql-codegen/taxiql-codegen-cli`, and its tests are in
that Maven module:

```sh
./mvnw test -pl taxiql-codegen/taxiql-codegen-cli -am
```

To try a CLI change from the npm side, build the native binary as CI does (GraalVM 23 with
`native-image` on the path) and copy it to `typescript/taxiql-codegen/packages/<os>/bin/`, which
the codegen falls back to when no platform package is installed:

```sh
./mvnw package -pl taxiql-codegen/taxiql-codegen-cli -am -Pnative -DskipTests
cp taxiql-codegen/taxiql-codegen-cli/target/taxiql-codegen-cli typescript/taxiql-codegen/packages/darwin/bin/
```

`client-examples/react` uses both packages from this repo, so it's the end-to-end check. See its
README to run it against an Orbital. 
