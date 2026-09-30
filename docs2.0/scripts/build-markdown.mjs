// Writes a markdown copy of every docs page and changelog release, so agents
// can read a page by adding `.md` to its URL:
//
//   /docs/taxiql/mutations          → public/docs/taxiql/mutations.md
//   /docs                           → public/docs.md
//   /changelog/releases/1.71        → public/changelog/releases/1.71.md
//
// The markdown is rendered from the MDX source by `lib/mdxSource.mjs`.
// `netlify/edge-functions/markdown.ts` also serves these files at the page's
// own URL when a client sends `Accept: text/markdown`.
//
// The output is generated, and gitignored. Runs as part of `npm run prebuild`.

import { mkdirSync, readdirSync, rmSync, writeFileSync } from 'node:fs'
import { dirname, join, relative, sep } from 'node:path'
import { pathToFileURL } from 'node:url'
import { loadPage, SITE_URL } from './lib/mdxSource.mjs'

const PUBLIC = 'public'

// Where each set of pages comes from, and the URL path it is served at.
export const SOURCES = [
  { dir: 'src/pages/docs', url: '/docs' },
  { dir: 'src/pages/changelog/releases', url: '/changelog/releases' },
]

function* mdxFiles(dir) {
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const path = join(dir, entry.name)
    if (entry.isDirectory()) yield* mdxFiles(path)
    else if (entry.name.endsWith('.mdx')) yield path
  }
}

/** Every MDX page, as `{ file, url }`. */
export function* pages() {
  for (const source of SOURCES) {
    for (const file of mdxFiles(source.dir)) {
      const rel = relative(source.dir, file).split(sep).join('/').replace(/\.mdx$/, '')
      const path = rel === 'index' ? '' : `/${rel.replace(/\/index$/, '')}`
      yield { file, url: `${source.url}${path}` }
    }
  }
}

/** Where a page's markdown file is served: `/docs/a/b` → `/docs/a/b.md`. */
export const markdownPath = (url) => `${url.replace(/\/+$/, '')}.md`

export function renderPage(file, url) {
  const { meta, markdown } = loadPage(file, url)
  // Some pages open with their own `# Title`; don't repeat it.
  const lines = /^#\s/.test(markdown) ? [] : [`# ${meta.title ?? ''}`, '']
  if (meta.description) lines.push(`> ${meta.description}`, '')
  lines.push(`Source: ${SITE_URL}${url}`)
  if (meta.version) lines.push(`Version: ${meta.version}`)
  return `${lines.join('\n')}\n\n${markdown}\n`
}

export function buildMarkdown() {
  // Start clean, so a deleted page does not leave its markdown behind.
  rmSync(join(PUBLIC, 'docs'), { recursive: true, force: true })
  rmSync(join(PUBLIC, 'docs.md'), { force: true })
  rmSync(join(PUBLIC, 'changelog'), { recursive: true, force: true })

  let count = 0
  for (const { file, url } of pages()) {
    const out = join(PUBLIC, markdownPath(url))
    mkdirSync(dirname(out), { recursive: true })
    writeFileSync(out, renderPage(file, url))
    count++
  }
  console.log(`markdown: ${count} pages written to ${PUBLIC}/`)
}

if (import.meta.url === pathToFileURL(process.argv[1]).href) buildMarkdown()
