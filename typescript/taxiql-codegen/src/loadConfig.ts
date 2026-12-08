import {CodegenConfig} from '../../taxiql-client/src/types'; // I tried REALLY HARD to get inter-module links working. Nx and everything. But couldn't, and screw you, TS. See giving-up-on-modules.md
import {transform} from 'esbuild';
import {existsSync} from 'fs';
import {readFile, writeFile} from 'fs/promises';
import {resolve} from 'path';

export const DEFAULT_CONFIG_PATH = './codegen.config.ts';

export interface InitOptions {
   orbitalServerUrl?: string
   orgId?: string
   workspaceId?: string
}

function configTemplate(options: InitOptions): string {
   return `import type {CodegenConfig} from '@orbitalhq/taxiql-client';

const config: CodegenConfig = {
   // Files to read queries from: taxiQl(\`...\`) calls in JS/TS files, and whole .taxi / .taxiql files
   documents: ['./src/**/*.{js,jsx,ts,tsx,taxi,taxiql}'],
   // The Orbital workspace whose schema the queries are compiled against
   // (or set taxiConf to a local Taxi project's taxi.conf instead)
   orbital: {
      orbitalServerUrl: ${JSON.stringify(options.orbitalServerUrl ?? 'http://localhost:9022')},
      orgId: ${JSON.stringify(options.orgId ?? 'default')},
      workspaceId: ${JSON.stringify(options.workspaceId ?? 'default')},
   },
   // Where queries.ts and types.ts are written
   outputDir: './src/generated',
};

export default config;
`;
}

/** Writes a starter config file. Fails if there's one already. */
export async function initConfig(configPath: string = DEFAULT_CONFIG_PATH, options: InitOptions = {}): Promise<string> {
   const path = resolve(process.cwd(), configPath);
   if (existsSync(path)) {
      throw new Error(`${path} already exists`);
   }
   await writeFile(path, configTemplate(options));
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
   if (config.orbital && config.taxiConf) {
      problems.push('set "orbital" or "taxiConf", not both');
   } else if (config.orbital) {
      for (const key of ['orbitalServerUrl', 'orgId', 'workspaceId'] as const) {
         if (typeof config.orbital[key] !== 'string' || !config.orbital[key]) {
            problems.push(`"orbital.${key}" must be set`);
         }
      }
      if (config.orbital.orbitalServerUrl && !/^https?:\/\//.test(config.orbital.orbitalServerUrl)) {
         problems.push(`"orbital.orbitalServerUrl" must start with http:// or https:// (it's ${config.orbital.orbitalServerUrl})`);
      }
   } else if (typeof config.taxiConf !== 'string' || !config.taxiConf) {
      problems.push('set "orbital" to the Orbital workspace to compile against, or "taxiConf" to a local Taxi project');
   }
   if (problems.length > 0) {
      throw new Error(`Invalid codegen config ${configPath}:\n  ${problems.join('\n  ')}`);
   }
}

/** The URL of the Orbital workspace's schema sources */
export function orbitalSchemaUrl(orbital: NonNullable<CodegenConfig['orbital']>): string {
   const workspacePath = `${encodeURIComponent(orbital.orgId)}/${encodeURIComponent(orbital.workspaceId)}`;
   return `${orbital.orbitalServerUrl.replace(/\/+$/, '')}/api/${workspacePath}/schemas`;
}
