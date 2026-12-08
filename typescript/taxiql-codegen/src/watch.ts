import chokidar from 'chokidar';
import path from 'path';
import picomatch from 'picomatch';
import {CodegenConfig} from '../../taxiql-client/src/types'; // I tried REALLY HARD to get inter-module links working. Nx and everything. But couldn't, and screw you, TS. See giving-up-on-modules.md
import {ignoredPaths, relativePattern, toPosix} from './resolveFiles.js';

/**
 * Calls `generate` once the watcher is ready, and then whenever a file matching the documents
 * (including a new one) changes, or a file in the Taxi project does. Runs one generation at a time:
 * changes made during a run start another once it finishes. A failed run is reported and watching
 * carries on.
 */
export function watch(config: CodegenConfig, generate: () => Promise<void>): { ready: Promise<void>, close: () => Promise<void> } {
   const {watchedPaths, isRelevant} = changesToWatch(config);

   let running = false;
   let pending = false;
   let timer: ReturnType<typeof setTimeout> | undefined;

   const runOnce = async () => {
      running = true;
      try {
         await generate();
      } catch (e: any) {
         // Errors that the binary printed have already been shown
         if (e?.message) console.error(e.message);
      } finally {
         running = false;
      }
      if (pending) {
         pending = false;
         await runOnce();
      }
   };

   const schedule = () => {
      clearTimeout(timer);
      // Editors often write a file in several steps
      timer = setTimeout(() => {
         if (running) {
            pending = true;
         } else {
            void runOnce();
         }
      }, 100);
   };

   const watcher = chokidar.watch(watchedPaths, {
      ignoreInitial: true,
      ignored: (file) => /(^|[\\/])(node_modules|\.git)([\\/]|$)/.test(file),
   });
   watcher.on('all', (event, file) => {
      if (['add', 'change', 'unlink'].includes(event) && isRelevant(file)) {
         schedule();
      }
   });

   // The first run starts once the watcher is ready, so a change made during it isn't missed
   const ready = new Promise<void>(resolve => watcher.once('ready', () => {
      void runOnce();
      resolve();
   }));

   return {
      /** Resolves once the initial scan is done, so later changes are seen */
      ready,
      close: async () => {
         clearTimeout(timer);
         await watcher.close();
      }
   };
}

/**
 * The paths to watch, and which changed files mean the code should be regenerated: documents
 * (other than generated code), and anything in the Taxi project.
 */
export function changesToWatch(config: CodegenConfig): { watchedPaths: string[], isRelevant: (file: string) => boolean } {
   const documents = config.documents.map(relativePattern);
   const isDocument = picomatch(documents);
   const isIgnored = picomatch(ignoredPaths(config));
   const outputDir = path.resolve(config.outputDir);
   const projectDir = config.taxiConf ? path.resolve(path.dirname(config.taxiConf)) : undefined;

   const watchedPaths = new Set(documents.map(pattern => picomatch.scan(pattern).base || '.'));
   if (projectDir) watchedPaths.add(projectDir);

   const isRelevant = (file: string) => {
      const absolute = path.resolve(file);
      const relative = toPosix(path.relative(process.cwd(), absolute));
      // Every run rewrites the generated code, so it must never start one (even when it's inside the
      // Taxi project's directory), and nor do dependencies
      if (isWithin(absolute, outputDir) || /(^|\/)node_modules\//.test(relative)) return false;
      if (projectDir && isWithin(absolute, projectDir)) return true;
      return isDocument(relative) && !isIgnored(relative);
   };
   return {watchedPaths: [...watchedPaths], isRelevant};
}

function isWithin(file: string, dir: string): boolean {
   return file === dir || file.startsWith(dir + path.sep);
}
