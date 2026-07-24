#!/usr/bin/env node
/*
 * validate-playground-snippets.mjs
 *
 * Build-time validation harness for <PlaygroundSnippet> examples embedded in the
 * docs2.0 MDX/MD documentation. It extracts every `scenario={{ ... }}` object,
 * then exercises it against a running Taxi Playground:
 *   - scenarios WITH a non-empty `expectedJson`  -> POST /api/validate  (server does the structural compare)
 *   - scenarios WITHOUT `expectedJson`           -> POST /api/query     (smoke-check: does it compile/run?)
 *
 * All failures are collated (the run never stops at the first failure) and the
 * process exits 1 if anything failed, 0 otherwise.
 *
 * USAGE
 *   # Validate every doc page (default scan: docs2.0/src/pages/docs/**.mdx|.md)
 *   node scripts/validate-playground-snippets.mjs
 *   npm run validate-snippets
 *
 *   # Validate a single page (path relative to docs2.0, or absolute)
 *   node scripts/validate-playground-snippets.mjs src/pages/docs/taxiql/querying.mdx
 *
 *   # Validate a directory of pages
 *   node scripts/validate-playground-snippets.mjs src/pages/docs/taxiql
 *
 *   # Point at a local playground (default is https://playground.taxilang.org)
 *   node scripts/validate-playground-snippets.mjs --playground-url=http://localhost:9500
 *   PLAYGROUND_URL=http://localhost:9500 node scripts/validate-playground-snippets.mjs
 *
 *   # Only run the strict expectedJson validations, skip the /api/query smoke-checks
 *   node scripts/validate-playground-snippets.mjs --expected-only
 *
 * SKIP RULES
 *   - Files whose first ~15 lines contain "This file is generated" are skipped
 *     (they are generated AND validated by the Kotlin compiler-module tests).
 *   - Files whose frontmatter contains `validatePlaygroundSnippets: false` are
 *     skipped (declarative per-page opt-out).
 *
 * Requires Node >= 18 (built-in fetch/AbortController). No build step, no extra deps.
 */

import { readFile, readdir, stat } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import path from 'node:path';
import zlib from 'node:zlib';

// ---------------------------------------------------------------------------
// Config / args
// ---------------------------------------------------------------------------
const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const DOCS_ROOT = path.resolve(__dirname, '..'); // docs2.0/
const DEFAULT_SCAN_DIR = path.join(DOCS_ROOT, 'src', 'pages', 'docs');
const DEFAULT_PLAYGROUND = 'https://playground.taxilang.org';

const REQUEST_TIMEOUT_MS = 30_000;
const CONCURRENCY = 4;
const GENERATED_HEADER_SCAN_LINES = 15;

function parseArgs(argv) {
  const opts = { playgroundUrl: null, expectedOnly: false, paths: [] };
  for (const arg of argv) {
    if (arg.startsWith('--playground-url=')) {
      opts.playgroundUrl = arg.slice('--playground-url='.length);
    } else if (arg === '--expected-only') {
      opts.expectedOnly = true;
    } else if (arg === '--help' || arg === '-h') {
      opts.help = true;
    } else if (arg.startsWith('--')) {
      console.error(`Unknown flag: ${arg}`);
      process.exit(2);
    } else {
      opts.paths.push(arg);
    }
  }
  return opts;
}

const HELP = `validate-playground-snippets.mjs

Validate <PlaygroundSnippet> examples in the docs against a Taxi Playground.

  node scripts/validate-playground-snippets.mjs [options] [paths...]

Options:
  --playground-url=<url>   Playground base URL (default: env PLAYGROUND_URL or ${DEFAULT_PLAYGROUND})
  --expected-only          Only run expectedJson validations; skip /api/query smoke-checks
  -h, --help               Show this help

Paths may be files or directories, relative to docs2.0 or absolute.
No paths -> scan all .mdx/.md under src/pages/docs.`;

// ---------------------------------------------------------------------------
// Scenario extraction
// ---------------------------------------------------------------------------

/**
 * Find the index of the '}' that balances the '{' at text[startIdx].
 * String-aware (JSON double-quote and JS single-quote/backtick) and
 * comment-aware (// and slash-star) so that braces inside Taxi code strings
 * (e.g. "find { Person[] }") and any trailing comments do not confuse counting.
 * Returns the index of the matching close brace, or -1 if unbalanced.
 */
function findMatchingBrace(text, startIdx) {
  let depth = 0;
  let i = startIdx;
  const n = text.length;
  while (i < n) {
    const ch = text[i];
    // Skip strings
    if (ch === '"' || ch === "'" || ch === '`') {
      const quote = ch;
      i++;
      while (i < n) {
        if (text[i] === '\\') { i += 2; continue; }
        if (text[i] === quote) { i++; break; }
        i++;
      }
      continue;
    }
    // Skip comments (only meaningful outside strings)
    if (ch === '/' && text[i + 1] === '/') {
      i += 2;
      while (i < n && text[i] !== '\n') i++;
      continue;
    }
    if (ch === '/' && text[i + 1] === '*') {
      i += 2;
      while (i < n && !(text[i] === '*' && text[i + 1] === '/')) i++;
      i += 2;
      continue;
    }
    if (ch === '{') depth++;
    else if (ch === '}') {
      depth--;
      if (depth === 0) return i;
    }
    i++;
  }
  return -1;
}

function lineOf(text, index) {
  let line = 1;
  for (let i = 0; i < index && i < text.length; i++) {
    if (text[i] === '\n') line++;
  }
  return line;
}

const TAG_RE = /<PlaygroundSnippet(?![.\w])/g;
const TITLE_RE = /title\s*=\s*(?:'([^']*)'|"([^"]*)"|\{\s*['"]([^'"]*)['"]\s*\})/;

/**
 * Extract every PlaygroundSnippet scenario object from a file's text.
 * Returns array of { line, title, objectText, scenario|null, parseError|null }.
 */
function extractScenarios(text) {
  const results = [];
  TAG_RE.lastIndex = 0;
  const tags = [];
  let m;
  while ((m = TAG_RE.exec(text)) !== null) {
    tags.push(m.index);
  }
  for (let t = 0; t < tags.length; t++) {
    const tagStart = tags[t];
    const regionEnd = t + 1 < tags.length ? tags[t + 1] : text.length;
    const region = text.slice(tagStart, regionEnd);

    // Locate `scenario = {` within this tag's region.
    const scenMatch = /scenario\s*=\s*\{/.exec(region);
    if (!scenMatch) continue; // tag without a scenario={{...}} prop

    // Index (in full text) of the JSX '{' that opens the expression container.
    const jsxBraceIdx = tagStart + scenMatch.index + scenMatch[0].length - 1;
    const jsxCloseIdx = findMatchingBrace(text, jsxBraceIdx);

    const line = lineOf(text, tagStart);
    const titleMatch = TITLE_RE.exec(region.slice(0, scenMatch.index));
    const title = titleMatch ? (titleMatch[1] ?? titleMatch[2] ?? titleMatch[3]) : null;

    if (jsxCloseIdx === -1) {
      results.push({ line, title, objectText: null, scenario: null, parseError: 'Unbalanced scenario={{ ... }} braces' });
      continue;
    }

    // The JSX container is text[jsxBraceIdx..jsxCloseIdx] == "{ {object} }".
    // Strip the outer JSX braces to get the object literal.
    const jsxExpr = text.slice(jsxBraceIdx, jsxCloseIdx + 1);
    const objectText = jsxExpr.slice(1, -1).trim();

    const parsed = parseScenario(objectText);
    results.push({ line, title, objectText, scenario: parsed.value, parseError: parsed.error });
  }
  return results;
}

function parseScenario(objectText) {
  try {
    return { value: JSON.parse(objectText), error: null };
  } catch (jsonErr) {
    // Permissive fallback: our own repo content, may use JS-object niceties.
    try {
      // eslint-disable-next-line no-new-func
      const value = new Function('return (' + objectText + ')')();
      return { value, error: null };
    } catch (evalErr) {
      return { value: null, error: `Unparseable scenario: ${jsonErr.message}` };
    }
  }
}

// ---------------------------------------------------------------------------
// File discovery + skip rules
// ---------------------------------------------------------------------------

async function walk(dir) {
  const out = [];
  let entries;
  try {
    entries = await readdir(dir, { withFileTypes: true });
  } catch {
    return out;
  }
  for (const entry of entries) {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) {
      out.push(...(await walk(full)));
    } else if (entry.isFile() && /\.(mdx|md)$/i.test(entry.name)) {
      out.push(full);
    }
  }
  return out;
}

async function resolveInputs(paths) {
  if (paths.length === 0) {
    return walk(DEFAULT_SCAN_DIR);
  }
  const files = [];
  for (const p of paths) {
    const abs = path.isAbsolute(p) ? p : path.resolve(DOCS_ROOT, p);
    let st;
    try {
      st = await stat(abs);
    } catch {
      console.error(`Path not found, skipping: ${p}`);
      continue;
    }
    if (st.isDirectory()) {
      files.push(...(await walk(abs)));
    } else if (st.isFile()) {
      files.push(abs);
    }
  }
  return files;
}

/** Returns a skip reason string, or null if the file should be validated. */
function fileSkipReason(text) {
  const head = text.split('\n', GENERATED_HEADER_SCAN_LINES).join('\n');
  if (head.includes('This file is generated')) {
    return 'generated file (validated by Kotlin compiler tests)';
  }
  const fm = extractFrontmatter(text);
  if (fm && /(^|\n)\s*validatePlaygroundSnippets\s*:\s*false\b/.test(fm)) {
    return 'validatePlaygroundSnippets: false (declarative opt-out)';
  }
  return null;
}

function extractFrontmatter(text) {
  if (!text.startsWith('---')) return null;
  const end = text.indexOf('\n---', 3);
  if (end === -1) return null;
  return text.slice(3, end);
}

// ---------------------------------------------------------------------------
// Playground calls
// ---------------------------------------------------------------------------

function hasExpectedJson(scenario) {
  const e = scenario?.expectedJson;
  return typeof e === 'string' && e.trim().length > 0;
}

function deepLink(base, scenario) {
  try {
    const gz = zlib.gzipSync(Buffer.from(JSON.stringify(scenario), 'utf8'));
    return `${base}/#pako:${gz.toString('base64')}`;
  } catch {
    return `${base}/`;
  }
}

async function fetchWithTimeout(url, body) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), REQUEST_TIMEOUT_MS);
  try {
    return await fetch(url, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
      signal: controller.signal,
    });
  } finally {
    clearTimeout(timer);
  }
}

/** POST with one retry on network-level failure (not on validation failures). */
async function postWithRetry(url, body) {
  try {
    return { response: await fetchWithTimeout(url, body), netError: null };
  } catch (err) {
    try {
      return { response: await fetchWithTimeout(url, body), netError: null };
    } catch (err2) {
      return { response: null, netError: err2.message || String(err2) };
    }
  }
}

async function readBody(response) {
  try {
    return await response.text();
  } catch {
    return '';
  }
}

/**
 * Validate a single snippet against the playground.
 * Returns { status: 'PASS'|'FAIL'|'SKIP', errors: string[], playgroundUrl, mode }.
 */
async function checkSnippet(base, snippet, opts) {
  // Unparseable scenario -> failure surfaced without hitting the network.
  if (snippet.parseError) {
    return { status: 'FAIL', errors: [snippet.parseError], playgroundUrl: null, mode: 'parse' };
  }
  const scenario = snippet.scenario;

  if (hasExpectedJson(scenario)) {
    const { response, netError } = await postWithRetry(`${base}/api/validate`, scenario);
    if (netError) {
      return { status: 'FAIL', errors: [`Network error calling /api/validate: ${netError}`], playgroundUrl: deepLink(base, scenario), mode: 'validate' };
    }
    const text = await readBody(response);
    if (!response.ok) {
      return { status: 'FAIL', errors: [`HTTP ${response.status} from /api/validate`, truncate(text)], playgroundUrl: deepLink(base, scenario), mode: 'validate' };
    }
    let result;
    try {
      result = JSON.parse(text);
    } catch {
      return { status: 'FAIL', errors: [`Unparseable /api/validate response: ${truncate(text)}`], playgroundUrl: deepLink(base, scenario), mode: 'validate' };
    }
    if (result.isValid === true) {
      return { status: 'PASS', errors: [], playgroundUrl: result.playgroundUrl || null, mode: 'validate' };
    }
    const errors = Array.isArray(result.errors) && result.errors.length ? result.errors : ['Validation failed (isValid=false)'];
    // Surface expected/actual to help debugging when the server returns them.
    if (result.expected !== undefined || result.actual !== undefined) {
      errors.push(`expected: ${short(result.expected)}`);
      errors.push(`actual:   ${short(result.actual)}`);
    }
    return { status: 'FAIL', errors, playgroundUrl: result.playgroundUrl || deepLink(base, scenario), mode: 'validate' };
  }

  // No expectedJson -> smoke-check via /api/query, unless --expected-only.
  if (opts.expectedOnly) {
    return { status: 'SKIP', errors: [], playgroundUrl: null, mode: 'smoke', skipReason: 'no expectedJson (--expected-only)' };
  }
  const { response, netError } = await postWithRetry(`${base}/api/query`, scenario);
  if (netError) {
    return { status: 'FAIL', errors: [`Network error calling /api/query: ${netError}`], playgroundUrl: deepLink(base, scenario), mode: 'smoke' };
  }
  if (!response.ok) {
    const text = await readBody(response);
    let message = truncate(text);
    try {
      const parsed = JSON.parse(text);
      if (parsed && parsed.message) message = parsed.message;
    } catch { /* keep raw text */ }
    return { status: 'FAIL', errors: [`HTTP ${response.status} from /api/query`, message], playgroundUrl: deepLink(base, scenario), mode: 'smoke' };
  }
  return { status: 'PASS', errors: [], playgroundUrl: deepLink(base, scenario), mode: 'smoke' };
}

function truncate(s, max = 500) {
  if (typeof s !== 'string') s = String(s);
  return s.length > max ? s.slice(0, max) + '…' : s;
}
function short(v) {
  const s = typeof v === 'string' ? v : JSON.stringify(v);
  return truncate(s, 200);
}

// ---------------------------------------------------------------------------
// Concurrency pool
// ---------------------------------------------------------------------------
async function runPool(items, limit, worker) {
  const results = new Array(items.length);
  let next = 0;
  async function run() {
    while (true) {
      const idx = next++;
      if (idx >= items.length) return;
      results[idx] = await worker(items[idx], idx);
    }
  }
  const runners = [];
  for (let i = 0; i < Math.min(limit, items.length); i++) runners.push(run());
  await Promise.all(runners);
  return results;
}

// ---------------------------------------------------------------------------
// Main
// ---------------------------------------------------------------------------
async function main() {
  const opts = parseArgs(process.argv.slice(2));
  if (opts.help) {
    console.log(HELP);
    process.exit(0);
  }

  const base = (opts.playgroundUrl || process.env.PLAYGROUND_URL || DEFAULT_PLAYGROUND).replace(/\/+$/, '');
  console.log(`Playground: ${base}`);
  if (opts.expectedOnly) console.log('Mode: --expected-only (smoke-checks skipped)');

  const files = await resolveInputs(opts.paths);
  files.sort();

  // Build per-file records.
  const fileRecords = [];
  for (const file of files) {
    let text;
    try {
      text = await readFile(file, 'utf8');
    } catch (err) {
      console.error(`Could not read ${file}: ${err.message}`);
      continue;
    }
    if (!text.includes('<PlaygroundSnippet')) continue; // nothing to validate

    const skipReason = fileSkipReason(text);
    const snippets = extractScenarios(text);
    fileRecords.push({ file, skipReason, snippets });
  }

  // Build the flat task list (only for non-skipped files).
  const tasks = [];
  for (const rec of fileRecords) {
    if (rec.skipReason) continue;
    for (const snippet of rec.snippets) {
      tasks.push({ rec, snippet });
    }
  }

  const taskResults = await runPool(tasks, CONCURRENCY, async ({ snippet }) =>
    checkSnippet(base, snippet, opts)
  );

  // Map results back onto snippets.
  const resultByRef = new Map();
  tasks.forEach((task, i) => resultByRef.set(task.snippet, taskResults[i]));

  // ---- Report ----
  let passed = 0, failed = 0, skipped = 0;
  const relative = (f) => path.relative(DOCS_ROOT, f) || f;

  for (const rec of fileRecords) {
    console.log(`\n${relative(rec.file)}`);
    if (rec.skipReason) {
      console.log(`  SKIP (file): ${rec.skipReason} [${rec.snippets.length} snippet(s)]`);
      skipped += rec.snippets.length;
      continue;
    }
    for (const snippet of rec.snippets) {
      const res = resultByRef.get(snippet);
      const label = snippet.title ? `"${snippet.title}"` : '(untitled)';
      const loc = `line ${snippet.line} ${label}`;
      if (res.status === 'PASS') {
        passed++;
        console.log(`  PASS  ${loc} [${res.mode}]`);
      } else if (res.status === 'SKIP') {
        skipped++;
        console.log(`  SKIP  ${loc}: ${res.skipReason || ''}`);
      } else {
        failed++;
        console.log(`  FAIL  ${loc} [${res.mode}]`);
        for (const e of res.errors) {
          console.log(`          ${String(e).replace(/\n/g, '\n          ')}`);
        }
        if (res.playgroundUrl) {
          console.log(`          open: ${res.playgroundUrl}`);
        }
      }
    }
  }

  const fileCount = fileRecords.length;
  console.log(`\n${'─'.repeat(60)}`);
  console.log(`Summary: ${passed} passed / ${failed} failed / ${skipped} skipped across ${fileCount} file(s) with snippets`);
  process.exit(failed > 0 ? 1 : 0);
}

main().catch((err) => {
  console.error('Fatal error:', err);
  process.exit(1);
});
