#!/usr/bin/env node
import {realpathSync} from 'fs';
import minimist from 'minimist';
import {fileURLToPath} from 'url';
import loadConfig, {DEFAULT_CONFIG_PATH, initConfig} from './loadConfig.js';
import processFiles from './processFiles.js';
import {watch} from './watch.js';

const HELP = `Usage: taxiql-codegen [init] [options]

Generates typed TypeScript for the TaxiQL queries in your code (queries.ts and types.ts).

Commands:
  init               Create a starter ${DEFAULT_CONFIG_PATH}. Takes these options for the Orbital
                     workspace to compile queries against:
      --url <url>        Orbital's URL (default: http://localhost:9022)
      --org <orgId>      The organisation (default: default)
      --workspace <id>   The workspace (default: default)

Options:
  --config <file>    The codegen config (default: ${DEFAULT_CONFIG_PATH})
  --watch            Keep running, and regenerate whenever a query (or, with taxiConf, the Taxi
                     project) changes
  --no-watch         Generate once and exit (overrides "watch" in the config)
  -h, --help         Show this help
`;

export async function main(argv: string[]): Promise<number> {
   const args = minimist(argv, {string: ['config', 'url', 'org', 'workspace'], boolean: ['help', 'watch'], alias: {h: 'help'}});
   // minimist sets an absent boolean to false, so check whether --watch / --no-watch was given
   const watchFlagGiven = argv.some(arg => /^--(no-)?watch(=|$)/.test(arg));
   const [command] = args._;

   if (args.help) {
      console.log(HELP);
      return 0;
   }

   try {
      if (command === 'init') {
         const path = await initConfig(args.config, {orbitalServerUrl: args.url, orgId: args.org, workspaceId: args.workspace});
         console.log(`Created ${path}`);
         return 0;
      }
      if (command !== undefined) {
         console.error(`Unknown command: ${command}\n\n${HELP}`);
         return 2;
      }

      const config = await loadConfig(args.config);
      // --watch / --no-watch override the config
      const shouldWatch = watchFlagGiven ? args.watch : (config.watch ?? false);
      if (!shouldWatch) {
         await processFiles(config);
         return 0;
      }

      await watch(config, () => processFiles(config)).ready;
      console.log('Watching for changes...');
      // Keep running until stopped
      return await new Promise<number>(() => {
      });
   } catch (e) {
      reportError(e);
      return 1;
   }
}

function reportError(e: unknown) {
   // For a failed codegen run, the binary has already printed the errors, and this is a summary line
   console.error(e instanceof Error ? e.message : String(e));
}

function isEntryPoint(): boolean {
   try {
      return realpathSync(process.argv[1]) === realpathSync(fileURLToPath(import.meta.url));
   } catch {
      return false;
   }
}

// Run when executed as the CLI (not when imported, eg. by tests). Setting exitCode rather than
// calling process.exit() lets output still being written to a pipe finish.
if (isEntryPoint()) {
   main(process.argv.slice(2)).then(code => {
      process.exitCode = code;
   });
}
