import fs from 'fs';
import os from 'os';
import path from 'path';
import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest';
import type {CodegenConfig} from '../../taxiql-client/src/types';
import {main} from '../src/codeGen';
import {orbitalSchemaUrl} from '../src/loadConfig';
import resolveFiles from '../src/resolveFiles';
import taxiExtractor from '../src/taxiExtractor';
import {changesToWatch, watch} from '../src/watch';

let dir: string;
const originalCwd = process.cwd();

function write(file: string, content = '') {
  const filePath = path.join(dir, file);
  fs.mkdirSync(path.dirname(filePath), {recursive: true});
  fs.writeFileSync(filePath, content);
}

const config: CodegenConfig = {
  documents: ['./src/**/*.{js,jsx,ts,tsx,taxi,taxiql}'],
  taxiConf: './taxi/taxi.conf',
  outputDir: './src/generated',
};

beforeEach(() => {
  dir = fs.realpathSync(fs.mkdtempSync(path.join(os.tmpdir(), 'taxiql-codegen-')));
  process.chdir(dir);
});

afterEach(() => {
  process.chdir(originalCwd);
  fs.rmSync(dir, {recursive: true, force: true});
  vi.restoreAllMocks();
});

describe('taxiExtractor', () => {
  it('extracts each taxiQl() query verbatim, with where it starts', async () => {
    write('src/App.tsx', [
      `import {taxiQl} from './generated/queries';`,
      ``,
      `const FILMS = taxiQl(\``,
      `query FindFilms {`,
      `   find { Film[] }`,
      `}\`);`,
      `const ONE = taxiQl(  \`find { Film }\`  );`,
    ].join('\n'));

    expect(await taxiExtractor(['src/App.tsx'])).toEqual([
      {content: '\nquery FindFilms {\n   find { Film[] }\n}', location: 'src/App.tsx:3:23'},
      {content: 'find { Film }', location: 'src/App.tsx:7:23'},
    ]);
  });

  it('extracts the string the template literal evaluates to', async () => {
    write('src/App.tsx', 'taxiQl(`find { Film( Title == "a\\\\b" ) } \\`quoted\\``)');

    const [query] = await taxiExtractor(['src/App.tsx']);
    expect(query.content).toBe('find { Film( Title == "a\\b" ) } `quoted`');
  });

  it('skips a query with ${...} interpolation, with a warning', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    write('src/App.tsx', 'taxiQl(`find { ${type} }`)');

    expect(await taxiExtractor(['src/App.tsx'])).toEqual([]);
    expect(warn.mock.calls[0][0]).toContain('src/App.tsx:1:9: skipped a taxiQl() query containing ${...}');
  });

  it('reads a whole .taxi or .taxiql file as queries', async () => {
    write('src/queries.taxiql', 'query A { find { Film } }');

    expect(await taxiExtractor(['src/queries.taxiql'])).toEqual([
      {content: 'query A { find { Film } }', location: 'src/queries.taxiql:1:1'},
    ]);
  });
});

describe('resolveFiles', () => {
  it('skips generated code, type declarations, node_modules and the Taxi project', async () => {
    write('src/App.tsx');
    write('src/queries.taxi');
    write('src/generated/queries.ts');
    write('src/types.d.ts');
    write('src/node_modules/lib/index.ts');
    write('taxi/taxi.conf');

    const projectInsideSrc = {...config, taxiConf: './src/schema/taxi.conf'};
    write('src/schema/films.taxi');

    expect(await resolveFiles(config)).toEqual(['src/App.tsx', 'src/queries.taxi', 'src/schema/films.taxi']);
    expect(await resolveFiles(projectInsideSrc)).toEqual(['src/App.tsx', 'src/queries.taxi']);
  });

  it('accepts absolute globs', async () => {
    write('src/App.tsx');

    expect(await resolveFiles({...config, documents: [path.join(dir, 'src/**/*.tsx')]})).toEqual(['src/App.tsx']);
  });

  it("doesn't exclude everything when the Taxi project is at the app's root", async () => {
    write('src/App.tsx');

    expect(await resolveFiles({...config, taxiConf: './taxi.conf'})).toEqual(['src/App.tsx']);
  });
});

describe('the CLI', () => {
  it('prints help without creating a config', async () => {
    const log = vi.spyOn(console, 'log').mockImplementation(() => {});

    expect(await main(['--help'])).toBe(0);
    expect(log.mock.calls[0][0]).toContain('Usage: taxiql-codegen');
    expect(fs.existsSync(path.join(dir, 'codegen.config.ts'))).toBe(false);
  });

  it('fails, pointing at init, when there is no config', async () => {
    const error = vi.spyOn(console, 'error').mockImplementation(() => {});

    expect(await main([])).toBe(1);
    expect(error.mock.calls[0][0]).toContain('Run `npx taxiql-codegen init` to create one');
  });

  it('creates a config with init, and refuses to overwrite it', async () => {
    vi.spyOn(console, 'log').mockImplementation(() => {});
    const error = vi.spyOn(console, 'error').mockImplementation(() => {});

    expect(await main(['init', '--url', 'http://localhost:9023', '--workspace', 'films'])).toBe(0);
    const created = fs.readFileSync(path.join(dir, 'codegen.config.ts'), 'utf-8');
    expect(created).toContain(`orbitalServerUrl: "http://localhost:9023"`);
    expect(created).toContain(`orgId: "default"`);
    expect(created).toContain(`workspaceId: "films"`);
    expect(await main(['init'])).toBe(1);
    expect(error.mock.calls[0][0]).toContain('already exists');
  });

  it('fails when the Taxi project is missing', async () => {
    vi.spyOn(console, 'log').mockImplementation(() => {});
    const error = vi.spyOn(console, 'error').mockImplementation(() => {});
    write('codegen.config.ts', `export default {documents: ['./src/**/*.ts'], taxiConf: './taxi/taxi.conf', outputDir: './src/generated'}`);

    expect(await main([])).toBe(1);
    expect(error.mock.calls[0][0]).toContain(`No taxi.conf found at ${path.join(dir, 'taxi/taxi.conf')}`);
  });

  it('treats --watch as a flag', async () => {
    vi.spyOn(console, 'log').mockImplementation(() => {});
    vi.spyOn(console, 'error').mockImplementation(() => {});

    // "init" is the command, not the value of --watch
    expect(await main(['--no-watch', 'init'])).toBe(0);
    expect(fs.existsSync(path.join(dir, 'codegen.config.ts'))).toBe(true);
  });

  it('rejects a config with no schema, or two', async () => {
    const error = vi.spyOn(console, 'error').mockImplementation(() => {});
    write('codegen.config.ts', `export default {documents: ['./src/**/*.ts'], outputDir: './src/generated'}`);
    expect(await main([])).toBe(1);
    expect(error.mock.calls[0][0]).toContain('set "orbital" to the Orbital workspace to compile against, or "taxiConf"');

    write('codegen.config.ts', `export default {documents: ['./src/**/*.ts'], outputDir: './src/generated', taxiConf: './taxi.conf',
      orbital: {orbitalServerUrl: 'http://localhost:9022', orgId: 'default', workspaceId: 'default'}}`);
    expect(await main([])).toBe(1);
    expect(error.mock.calls[1][0]).toContain('set "orbital" or "taxiConf", not both');

    write('codegen.config.ts', `export default {documents: ['./src/**/*.ts'], outputDir: './src/generated',
      orbital: {orbitalServerUrl: 'localhost:9022', orgId: 'default', workspaceId: 'default'}}`);
    expect(await main([])).toBe(1);
    expect(error.mock.calls[2][0]).toContain('"orbital.orbitalServerUrl" must start with http:// or https://');
  });

  it('rejects an unknown command', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {});

    expect(await main(['generate'])).toBe(2);
  });
});

describe('orbitalSchemaUrl', () => {
  it("is the workspace's schemas endpoint", () => {
    expect(orbitalSchemaUrl({orbitalServerUrl: 'http://localhost:9022/', orgId: 'acme corp', workspaceId: 'films'}))
      .toBe('http://localhost:9022/api/acme%20corp/films/schemas');
  });
});

describe('watch', () => {
  /**
   * Writes the file until a run starts. On macOS, chokidar can report ready before FSEvents has
   * started, and a write in that gap isn't seen.
   */
  async function writeUntilRun(file: string, content: string, runs: () => number) {
    const before = runs();
    const start = Date.now();
    while (runs() === before) {
      if (Date.now() - start > 15000) throw new Error(`Timed out waiting for a run after writing ${file}`);
      write(file, content);
      const writtenAt = Date.now();
      while (runs() === before && Date.now() - writtenAt < 1000) {
        await new Promise(resolve => setTimeout(resolve, 50));
      }
    }
  }

  it('regenerates for new and changed files, and keeps going after a failed run', async () => {
    write('src/App.tsx');
    write('taxi/taxi.conf');
    vi.spyOn(console, 'error').mockImplementation(() => {});
    let runs = 0;
    let failed = false;
    const watcher = watch(config, async () => {
      runs++;
      if (!failed) {
        failed = true;
        throw new Error('compilation errors');
      }
    });
    try {
      await watcher.ready;
      // The first run starts once watching is ready, and fails; the later ones show watching carried on
      const start = Date.now();
      while (runs === 0 && Date.now() - start < 15000) await new Promise(resolve => setTimeout(resolve, 50));
      expect(runs).toBe(1);
      await writeUntilRun('src/NewComponent.tsx', 'taxiQl(`find { Film }`)', () => runs);
      await writeUntilRun('src/App.tsx', 'changed', () => runs);
      await writeUntilRun('taxi/films.taxi', 'model Film {}', () => runs);
    } finally {
      await watcher.close();
    }
  }, 60000);

  it('never regenerates for generated code, even when the Taxi project is at the root', () => {
    const {isRelevant} = changesToWatch({...config, taxiConf: './taxi.conf'});

    expect(isRelevant('taxi.conf')).toBe(true);
    expect(isRelevant('src/App.tsx')).toBe(true);
    expect(isRelevant('src/generated/queries.ts')).toBe(false);
    expect(isRelevant('node_modules/lib/index.ts')).toBe(false);
  });

  it('matches absolute document globs', () => {
    const {isRelevant} = changesToWatch({...config, documents: [path.join(dir, 'src/**/*.tsx')]});

    expect(isRelevant(path.join(dir, 'src/App.tsx'))).toBe(true);
  });

  it('watches documents and the Taxi project, but not generated code', () => {
    const {watchedPaths, isRelevant} = changesToWatch(config);

    expect(watchedPaths).toEqual(['src', path.join(dir, 'taxi')]);
    expect(isRelevant('src/App.tsx')).toBe(true);
    expect(isRelevant('src/queries.taxiql')).toBe(true);
    expect(isRelevant('taxi/films.taxi')).toBe(true);
    expect(isRelevant('src/generated/queries.ts')).toBe(false);
    expect(isRelevant('src/styles.css')).toBe(false);
  });
});
