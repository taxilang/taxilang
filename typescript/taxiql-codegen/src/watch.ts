import chokidar from 'chokidar';
import path from 'path';
import picomatch from 'picomatch';
import {CodegenConfig} from '../../taxiql-client/src/types'; // I tried REALLY HARD to get inter-module links working. Nx and everything. But couldn't, and screw you, TS. See giving-up-on-modules.md
import {ignoredPaths, toPosix} from './resolveFiles.js';

/**
 * Calls `generate` whenever a file matching the documents (including a new one) changes, or a file in
 * the Taxi project does. Runs one generation at a time: changes made during a run start another
 * once it finishes. A failed run is reported and watching carries on.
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

   const ready = new Promise<void>(resolve => watcher.once('ready', () => resolve()));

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
   const documents = config.documents.map(pattern => toPosix(pattern).replace(/^\.\//, ''));
   const isDocument = picomatch(documents, {ignore: ignoredPaths(config)});
   const projectDir = config.taxiConf ? path.resolve(path.dirname(config.taxiConf)) : undefined;

   const watchedPaths = new Set(documents.map(pattern => picomatch.scan(pattern).base || '.'));
   if (projectDir) watchedPaths.add(projectDir);

   const isRelevant = (file: string) => {
      const absolute = path.resolve(file);
      if (projectDir && (absolute === projectDir || absolute.startsWith(projectDir + path.sep))) return true;
      return isDocument(toPosix(path.relative(process.cwd(), absolute)));
   };
   return {watchedPaths: [...watchedPaths], isRelevant};
}
