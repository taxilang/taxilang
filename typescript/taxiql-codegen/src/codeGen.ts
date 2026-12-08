#!/usr/bin/env node
import minimist from 'minimist';
import loadConfig, {DEFAULT_CONFIG_PATH, initConfig} from './loadConfig.js';
import processFiles from './processFiles.js';
import {watch} from './watch.js';

const HELP = `Usage: taxiql-codegen [init] [options]

Generates typed TypeScript for the TaxiQL queries in your code (queries.ts and types.ts).

Commands:
  init               Create a starter ${DEFAULT_CONFIG_PATH}

Options:
  --config <file>    The codegen config (default: ${DEFAULT_CONFIG_PATH})
  --watch            Keep running, and regenerate whenever a query or the schema changes
  --no-watch         Generate once and exit (overrides "watch" in the config)
  -h, --help         Show this help
`;

export async function main(argv: string[]): Promise<number> {
   const args = minimist(argv, {string: ['config'], boolean: ['help'], alias: {h: 'help'}});
   const [command] = args._;

   if (args.help) {
      console.log(HELP);
      return 0;
   }

   try {
      if (command === 'init') {
         const path = await initConfig(args.config);
         console.log(`Created ${path}`);
         return 0;
      }
      if (command !== undefined) {
         console.error(`Unknown command: ${command}\n\n${HELP}`);
         return 2;
      }

      const config = await loadConfig(args.config);
      // --watch / --no-watch override the config. minimist leaves args.watch undefined when neither is given.
      const shouldWatch = args.watch ?? config.watch ?? false;
      if (!shouldWatch) {
         await processFiles(config);
         return 0;
      }

      await processFiles(config).catch(reportError);
      watch(config, () => processFiles(config));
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

// Run when executed as the CLI (not when imported, eg. by tests)
if (!process.env.VITEST) {
   main(process.argv.slice(2)).then(code => process.exit(code));
}
