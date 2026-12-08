# TaxiQL React Examples

React examples for the TaxiQL TypeScript SDK (`@orbitalhq/taxiql-client` and `@orbitalhq/taxiql-codegen`).
They query a films project (`../taxi`) whose data comes from a Nebula stack:

- a Postgres database of films
- HTTP APIs for reviews, streaming providers and film id lookups
- a Kafka topic (`releases`) that announces a new film every few seconds

The examples cover one-off queries, streaming queries, and each of the React hooks.

## Prerequisites

- Node.js 20+ and npm
- Docker
- An Orbital to query, with Nebula. Either of the options in step 1.

The example uses the SDK packages from this repo (`file:` dependencies), not the published ones,
so build them first:

```bash
cd typescript/taxiql-client && npm install && npm run build
cd ../taxiql-codegen && npm install && npm run build
```

## 1. Start Orbital with the films project

The client sends no credentials, so Orbital must run without authentication.

**Option A: docker compose (released Orbital and Nebula images)**

```bash
cd typescript/client-examples/taxi
docker compose up -d
```

This runs Orbital on http://localhost:9022 in single-workspace mode, so the films project is in
the `default/default` workspace. On Linux, remove the `TESTCONTAINERS_HOST_OVERRIDE` line from
`docker-compose.yml` first.

**Option B: Orbital from a vyne checkout (`tools/dev-stack/orbital-dev`)**

Start Orbital without `--auth`, and with `NEBULA_HOST=localhost` in the environment: the films
project's `services.conf` uses it to reach Nebula, which runs on the host here rather than in Docker.

```bash
NEBULA_HOST=localhost tools/dev-stack/orbital-dev up --data <orbital_data dir> --detach
```

Then add `typescript/client-examples/taxi/taxi.conf` as a project in a workspace (through the UI, or
in that workspace's `workspace.conf`).

Either way, wait for Nebula to start the stack (the films database, APIs and Kafka) before running
queries. Orbital's UI shows its status.

## 2. Point the example at that workspace

`.env` holds the defaults: Orbital on `http://localhost:9022`, workspace `default/default`. Override
any of them in `.env.local`:

```bash
VITE_ORBITAL_URL=http://localhost:9022   # Orbital that the dev server proxies /api to
VITE_ORBITAL_ORG=default                 # organisation and workspace with the films project
VITE_ORBITAL_WORKSPACE=default
```

## 3. Run it

```bash
cd typescript/client-examples/react
npm install
npm run dev
```

The app is on http://localhost:5173. API calls (HTTP, SSE and WebSocket) go through the Vite dev
server's proxy, so there's no CORS setup.

## Generating typed queries

Every query is wrapped in `taxiQl(...)`, which comes from the generated `src/generated/queries.ts`:

```typescript
import { taxiQl } from './generated/queries.ts';

const QUERY = taxiQl(`
query FindFilms {
  find { Film[] }
}`);
```

The codegen reads the queries in `src/`, compiles them against the films project, and writes
`queries.ts` and `types.ts`. Its settings are in `codegen.config.ts`.

```bash
npm run codegen          # once
npm run codegen:watch    # and again whenever a query or the films project changes
```

`taxiQl()` matches a query by its exact text, so regenerate after editing one.

## License

Apache 2.0
