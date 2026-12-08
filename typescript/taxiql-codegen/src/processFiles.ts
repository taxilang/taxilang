import {CodegenConfig} from '../../taxiql-client/src/types'; // I tried REALLY HARD to get inter-module links working. Nx and everything. But couldn't, and screw you, TS. See giving-up-on-modules.md
import fs from 'fs';
import path from 'path';
import runBinary from './binaryUtil.js';
import resolveFiles from './resolveFiles.js';
import taxiExtractor from './taxiExtractor.js';

/**
 * Generates the code for the queries in the config's documents once. Rejects if it fails.
 */
export default async function processFiles(config: CodegenConfig): Promise<void> {
   const taxiConfPath = path.resolve(process.cwd(), config.taxiConf);
   if (!fs.existsSync(taxiConfPath)) {
      throw new Error(`No taxi.conf found at ${taxiConfPath} (taxiConf in your codegen config)`);
   }

   const files = await resolveFiles(config);
   const queries = await taxiExtractor(files);
   if (queries.length === 0) {
      console.log(`No queries found in ${config.documents.join(', ')}`);
   } else {
      const fileCount = new Set(queries.map(query => query.location.replace(/:\d+:\d+$/, ''))).size;
      console.log(`Found ${plural(queries.length, 'query', 'queries')} in ${plural(fileCount, 'file', 'files')}`);
   }

   const args = [
      '--config', config.taxiConf,
      '--output', config.outputDir,
      ...queries.flatMap(query => ['--source', query.content, '--source-name', query.location]),
   ];
   await run(args);
}

function run(args: string[]): Promise<void> {
   return new Promise((resolve, reject) => {
      const child = runBinary(args);
      child.stdout?.pipe(process.stdout);
      child.stderr?.pipe(process.stderr);
      child.on('error', (err) => reject(new Error(`Could not run the TaxiQL codegen binary: ${err.message}`)));
      child.on('close', (code) => {
         if (code === 0) {
            resolve();
         } else {
            // The binary has printed what went wrong
            reject(new Error(`TaxiQL codegen failed (exit code ${code})`));
         }
      });
   });
}

function plural(count: number, singular: string, pluralForm: string): string {
   return `${count} ${count === 1 ? singular : pluralForm}`;
}
