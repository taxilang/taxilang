# @orbitalhq/taxiql-codegen

Generates TypeScript for the TaxiQL queries in your app, so each query's result is typed. The generated
code is used with [`@orbitalhq/taxiql-client`](https://www.npmjs.com/package/@orbitalhq/taxiql-client).

## Install

```sh
npm install @orbitalhq/taxiql-client
npm install --save-dev @orbitalhq/taxiql-codegen
```

Use the same version of both. The codegen runs on macOS (Apple silicon) and Linux (x64): its compiler
is a native binary, installed as an optional dependency (`@orbitalhq/taxiql-codegen-cli-darwin` or
`-linux`), so don't install with `--omit=optional`.

## Set up

```sh
npx taxiql-codegen init
```

This creates `codegen.config.ts`:

| Setting | Description |
|---|---|
| `documents` | Globs for the files to read queries from: `taxiQl(...)` calls in JS/TS files, and whole `.taxi` / `.taxiql` files |
| `taxiConf` | The Taxi project (its `taxi.conf`) the queries are compiled against |
| `outputDir` | Where `queries.ts` and `types.ts` are written |
| `watch` | Optional. Keep running and regenerate on changes (`--watch` / `--no-watch` override it) |

## Write a query

Wrap each query in `taxiQl(...)`, imported from the generated `queries.ts`:

```typescript
import { taxiQl } from './generated/queries';

const FILMS = taxiQl(`
query FindFilms {
   find { Film[] }
}`);
```

Then generate the code:

```sh
npx taxiql-codegen
```

`FILMS` is now a `TypedQuery<Film[]>`, so `client.query(FILMS)` and `useQuery(FILMS)` return typed results.
`taxiQl()` finds a query by its exact text, so run the codegen again after adding or changing one.
Until then, the call has no generated type (TypeScript reports it as an error once `queries.ts` has
any queries), and `taxiQl()` throws at runtime saying to rerun the codegen.

## Run it while you work

```json
{
  "scripts": {
    "codegen": "taxiql-codegen",
    "codegen:watch": "taxiql-codegen --watch",
    "build": "taxiql-codegen && tsc -b && vite build"
  }
}
```

Run `npm run codegen:watch` alongside your dev server. It regenerates whenever a file matching
`documents` (including a new one) or the Taxi project changes, and carries on after errors.

Errors in a query are reported where they are, as `file:line:column`, and the command exits with a
non-zero code.

## Options

```
npx taxiql-codegen [init] [--config <file>] [--watch | --no-watch]
```

Run `npx taxiql-codegen --help` for details.

## Developing this package

```sh
npm run build
npm test
```

See [DEVELOPING.md](../DEVELOPING.md) for building the native binary.

## License

Apache-2.0
