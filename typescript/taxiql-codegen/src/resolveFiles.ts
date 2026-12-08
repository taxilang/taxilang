import {CodegenConfig} from '../../taxiql-client/src/types'; // I tried REALLY HARD to get inter-module links working. Nx and everything. But couldn't, and screw you, TS. See giving-up-on-modules.md
import fg from 'fast-glob';
import path from 'path';

/** The files matching the config's documents, other than generated code and the Taxi project's own sources */
export default async function resolveFiles(config: CodegenConfig): Promise<string[]> {
   const files = await fg(config.documents.map(relativePattern), {ignore: ignoredPaths(config)});
   return [...new Set(files)].sort();
}

/** Globs (relative to the working directory) for files that never contain queries to generate code for */
export function ignoredPaths(config: CodegenConfig): string[] {
   const ignored = [
      '**/node_modules/**',
      '**/*.d.ts',
      `${relativeDir(config.outputDir)}/**`,
   ];
   if (config.taxiConf) {
      // The schema's own .taxi files are compiled from the project, not as queries. A project at the
      // root of the app can't be told apart from the app's sources, so nothing is excluded for it.
      const projectDir = relativeDir(path.dirname(config.taxiConf));
      if (projectDir !== '' && !projectDir.startsWith('..')) {
         ignored.push(`${projectDir}/**`);
      }
   }
   return ignored;
}

/** A directory relative to the working directory, in posix form, without a leading ./ or trailing / */
function relativeDir(dir: string): string {
   return toPosix(path.relative(process.cwd(), path.resolve(dir)));
}

/** A glob relative to the working directory, in posix form, without a leading ./ */
export function relativePattern(pattern: string): string {
   const relative = path.isAbsolute(pattern) ? path.relative(process.cwd(), pattern) : pattern;
   return toPosix(relative).replace(/^\.\//, '');
}

export function toPosix(pattern: string): string {
   return pattern.replace(/\\/g, '/');
}
