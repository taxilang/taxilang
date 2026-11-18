# TypeScript Projects

This directory contains TypeScript projects for Taxi Lang:

- **taxiql-client**: A TypeScript client for executing TaxiQL queries
- **taxiql-codegen**: A tool for generating TypeScript types from TaxiQL tags

## Nx Setup

The TypeScript projects in this directory are managed with [Nx](https://nx.dev/), a build system for monorepos.

### Build

```bash
# Build all TypeScript projects
npx nx run-many --target=build --parallel=3

# Build a specific project
npx nx build taxiql-client
npx nx build taxiql-codegen
```

### Test

```bash
# Test all TypeScript projects
npx nx run-many --target=test --parallel=3

# Test a specific project
npx nx test taxiql-client
npx nx test taxiql-codegen
```

### Visualize the project graph

```bash
npx nx graph
```

## Release Process

`taxiql-client` and `taxiql-codegen` are released with the rest of Taxi, by the same version tag:

```bash
./tag-release.sh -p 1.2.3
```

The tag pipeline publishes `@orbitalhq/taxiql-client`, `@orbitalhq/taxiql-codegen` and the codegen's native
binaries (`@orbitalhq/taxiql-codegen-cli-darwin` / `-linux`) to npm, all as `1.2.3`. CI takes the
version from the pom (`sync-pom-version`), so the `version` in each `package.json` is a placeholder.
`taxiql-codegen` depends on exactly that version of the binaries, so a codegen release always runs the
compiler it was released with.
