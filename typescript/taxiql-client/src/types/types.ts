export interface TypedQuery<TResultType> {
  taxiQl: string
}

export interface TypedStream<TResultType> extends TypedQuery<TResultType> {
}

/** The config for @orbitalhq/taxiql-codegen (codegen.config.ts) */
export type CodegenConfig = {
  /** Globs for the files to read queries from: taxiQl(`...`) calls in JS/TS files, and whole .taxi / .taxiql files */
  documents: string[],
  /**
   * The Orbital workspace whose schema the queries are compiled against. The same values as the
   * TaxiClient's config. Set this or taxiConf.
   */
  orbital?: {
    orbitalServerUrl: string,
    orgId: string,
    workspaceId: string,
  },
  /** A local Taxi project (its taxi.conf) to compile the queries against, instead of an Orbital workspace */
  taxiConf?: string,
  /** Where queries.ts and types.ts are written */
  outputDir: string,
  /** Keep running and regenerate on changes. --watch / --no-watch override this */
  watch?: boolean
}

export interface QueryResult<TResultType = any> {
  data: TResultType | null;
  error: Error | null;
  loading: boolean;
  called: boolean;
}
