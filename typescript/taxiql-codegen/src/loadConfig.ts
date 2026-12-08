import {CodegenConfig} from '../../taxiql-client/src/types'; // I tried REALLY HARD to get inter-module links working. Nx and everything. But couldn't, and screw you, TS. See giving-up-on-modules.md
import {transform} from 'esbuild';
import {existsSync} from 'fs';
import {readFile, writeFile} from 'fs/promises';
import {resolve} from 'path';

export const DEFAULT_CONFIG_PATH = './codegen.config.ts';

const CONFIG_TEMPLATE = `import type {CodegenConfig} from '@orbitalhq/taxiql-client';

const config: CodegenConfig = {
   // Files to read queries from: taxiQl(\`...\`) calls in JS/TS files, and whole .taxi / .taxiql files
   documents: ['./src/**/*.{js,jsx,ts,tsx,taxi,taxiql}'],
   // The Taxi project (taxi.conf) the queries are compiled against
   taxiConf: './taxi/taxi.conf',
   // Where queries.ts and types.ts are written
   outputDir: './src/generated',
};

export default config;
`;

/** Writes a starter config file. Fails if there's one already. */
export async function initConfig(configPath: string = DEFAULT_CONFIG_PATH): Promise<string> {
   const path = resolve(process.cwd(), configPath);
   if (existsSync(path)) {
      throw new Error(`${path} already exists`);
   }
   await writeFile(path, CONFIG_TEMPLATE);
   return path;
}

export default async function loadConfig(configPath: string = DEFAULT_CONFIG_PATH): Promise<CodegenConfig> {
   const path = resolve(process.cwd(), configPath);
   if (!existsSync(path)) {
      throw new Error(`No codegen config found at ${path}. Run \`npx taxiql-codegen init\` to create one.`);
   }
   const config = await compileConfig(await readFile(path, 'utf-8'), path);
   validate(config, path);
   return config;
}

async function compileConfig(tsCode: string, configPath: string): Promise<CodegenConfig> {
   // Transpile to JavaScript using esbuild
   const {code} = await transform(tsCode, {loader: 'ts', format: 'cjs'});

   // Execute the transpiled JS
   const module: { exports: any } = {exports: {}};
   const func = new Function('module', 'exports', code);
   func(module, module.exports);

   const config = (module.exports.default ?? module.exports) as CodegenConfig;

   if (!config || typeof config !== 'object') {
      throw new Error(`Config file does not export a valid object: ${configPath}`);
   }

   return config;
}

function validate(config: CodegenConfig, configPath: string) {
   const problems: string[] = [];
   if (!Array.isArray(config.documents) || config.documents.length === 0) {
      problems.push('"documents" must be a list of globs');
   }
   if (typeof config.outputDir !== 'string' || !config.outputDir) {
      problems.push('"outputDir" must be set');
   }
   if (typeof config.taxiConf !== 'string' || !config.taxiConf) {
      problems.push('"taxiConf" must be the path to your Taxi project\'s taxi.conf');
   }
   if (problems.length > 0) {
      throw new Error(`Invalid codegen config ${configPath}:\n  ${problems.join('\n  ')}`);
   }
}
