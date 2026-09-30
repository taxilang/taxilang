// Writes `public/llms-full.txt`: the overview in `public/llms.txt` (written by
// hand) followed by the full text of the documentation, in the order the
// sidebar shows it, for an LLM that wants the content without crawling the
// site.
//
// Pages that are not in the sidebar are added at the end, under the sidebar
// page they sit beneath (the stdlib function pages follow "Taxi Stdlib"),
// or in an "Other pages" section. Pages listed in UNLISTED_EXCLUDED are
// left out entirely. The changelog is left out to keep the file a size that
// fits in a context window; `llms.txt` links to it instead.
//
// Runs as part of `npm run prebuild`, after `build-markdown.mjs`.

import { existsSync, readFileSync, writeFileSync } from 'node:fs'
import { pathToFileURL } from 'node:url'
import { loadPage, SITE_URL } from './lib/mdxSource.mjs'
import { pages } from './build-markdown.mjs'

const OVERVIEW = 'public/llms.txt'
const OUT = 'public/llms-full.txt'
const SIDEBAR = 'src/components/docs/SidebarLinks.js'

// Pages that exist but should not be sent to an LLM: superseded drafts, and
// the single-page stdlib reference (the per-function pages cover the same
// ground).
const UNLISTED_EXCLUDED = [
  '/docs/taxiql/querying-old',
  '/docs/language/stdlib',
]

// Unlisted pages grouped under the sidebar page they belong with.
const UNLISTED_PARENTS = [{ prefix: '/docs/language/stdlib/', parent: '/docs/language/stdlib-summary' }]

const RULE = '='.repeat(80)
const PAGE_RULE = '-'.repeat(80)

/**
 * The sidebar, read as data. `SidebarLinks.js` is a plain array literal with
 * no imports, so it is evaluated directly rather than imported (it is an ES
 * module in a CommonJS package, which Node will not import as-is).
 */
export function readSidebar() {
  const source = readFileSync(SIDEBAR, 'utf8')
  const literal = source.replace(/^\s*export\s+const\s+SidebarLinks\s*=\s*/m, 'return ')
  // eslint-disable-next-line no-new-func
  const sections = new Function(literal)()
  return sections.flatMap((section) =>
    section.links.map((link) => ({ section: section.title, title: link.title, href: link.href }))
  )
}

function renderPage(page) {
  const header = [PAGE_RULE, `# ${page.title}`, `Source: ${SITE_URL}${page.url}`, `Section: ${page.section}`, PAGE_RULE]
  // The page's own `# Title` is already in the header above.
  const body = page.markdown.replace(/^#\s[^\n]*\n+/, '')
  return `${header.join('\n')}\n\n${body}\n`
}

const renderSection = (title, blurb, parts) =>
  [`${RULE}\n# ${title}\n${blurb}\n${RULE}`, ...parts].join('\n\n')

export function buildLlmsFull() {
  const byUrl = new Map()
  for (const { file, url } of pages()) {
    if (url.startsWith('/docs')) byUrl.set(url, file)
  }

  const load = (url, title, section) => {
    const { meta, markdown } = loadPage(byUrl.get(url), url)
    return { url, title: title || meta.title, section, markdown }
  }

  const sidebar = readSidebar()
  const listed = new Set(sidebar.map((l) => l.href))
  const missing = sidebar.filter((l) => !byUrl.has(l.href)).map((l) => l.href)
  const unlisted = [...byUrl.keys()].filter((url) => !listed.has(url) && !UNLISTED_EXCLUDED.includes(url)).sort()

  const docs = []
  const placed = new Set()
  for (const link of sidebar) {
    if (!byUrl.has(link.href)) continue
    docs.push(load(link.href, link.title, link.section))
    for (const { prefix, parent } of UNLISTED_PARENTS) {
      if (parent !== link.href) continue
      for (const url of unlisted.filter((u) => u.startsWith(prefix))) {
        docs.push(load(url, undefined, `${link.section} › ${link.title}`))
        placed.add(url)
      }
    }
  }
  const others = unlisted.filter((url) => !placed.has(url))
  for (const url of others) docs.push(load(url, undefined, 'Other pages'))

  if (!existsSync(OVERVIEW)) throw new Error(`Expected the hand-written overview at ${OVERVIEW}`)
  const overview = readFileSync(OVERVIEW, 'utf8').trim()
  const today = new Date().toISOString().slice(0, 10)

  const output =
    [
      [
        '# Taxi — full documentation',
        '',
        '> What Taxi is, followed by the complete text of its documentation,',
        '> concatenated into one file. For a short index of the same site -',
        '> including the changelog, which is not reproduced here - see',
        `> ${SITE_URL}/llms.txt. Every page is also available as markdown at its`,
        '> own URL with `.md` appended, or by requesting it with',
        '> `Accept: text/markdown`.',
        '>',
        `> Generated ${today} from ${SITE_URL}.`,
      ].join('\n'),
      renderSection('Overview', '> What Taxi is, and when to use it.', [overview]),
      renderSection(
        'Documentation',
        '> Reference documentation and guides, in the order the site presents them.',
        docs.map(renderPage)
      ),
    ].join('\n\n') + '\n'

  writeFileSync(OUT, output)
  console.log(`llms-full.txt: ${docs.length} pages, ${Math.round(output.length / 1024)}KB`)
  for (const href of missing) console.log(`  sidebar link with no page: ${href}`)
  for (const url of others) console.log(`  not in the sidebar, added under "Other pages": ${url}`)
  for (const url of UNLISTED_EXCLUDED) console.log(`  excluded: ${url}`)
  return { missing, others }
}

if (import.meta.url === pathToFileURL(process.argv[1]).href) buildLlmsFull()
