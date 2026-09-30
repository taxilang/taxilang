// Reading the MDX sources behind the docs pages, as markdown text.
//
// Used by the build scripts that write the `.md` copy of every page and
// `llms-full.txt`. It strips the authoring preamble (frontmatter, imports,
// `export const meta`) and turns the JSX components the pages use into
// plain markdown - a `<Callout>` becomes a quoted note, a `<PlaygroundSnippet>`
// becomes its schema and query as code blocks - so an agent reading the page
// gets the whole page, not a component tree with holes in it.
//
// This works on the text rather than compiling the MDX, so code blocks come
// through exactly as written.
//
// Ported from orbital-neue's `tools/lib/mdxSource.mjs`.

import { existsSync, readFileSync, statSync } from 'node:fs'
import { join } from 'node:path'

export const SITE_URL = (process.env.SITE_URL ?? 'https://taxilang.org').replace(/\/+$/, '')

const META_FIELDS = ['title', 'description', 'version', 'hidden']

/** `/docs/a/b` → `src/pages/docs/a/b.mdx` or `.../a/b/index.mdx`. */
export function resolveDocFile(root, segments) {
  if (segments.some((s) => !s || s.includes('..') || s.includes('\0'))) return null
  const base = join(root, ...segments)
  const candidates = segments.length ? [`${base}.mdx`, join(base, 'index.mdx')] : [join(base, 'index.mdx')]
  for (const candidate of candidates) {
    if (existsSync(candidate) && statSync(candidate).isFile()) return candidate
  }
  return null
}

/* ------------------------------------------------------------ preamble */

/** The `export const meta = {…}` declaration and the span it covers. */
function findMetaBlock(source) {
  const declaration = /^export\s+const\s+meta\s*=\s*\{/m.exec(source)
  if (!declaration) return null
  const open = source.indexOf('{', declaration.index)
  const close = matchingBrace(source, open)
  if (close < 0) return null
  return { start: declaration.index, end: close + 1, text: source.slice(open, close + 1) }
}

/** One string-literal (or bare) field out of a meta object's text. */
function readMetaField(objectText, field) {
  const key = new RegExp(`(?:^|[{,])\\s*${field}\\s*:\\s*`, 'm').exec(objectText)
  if (!key) return undefined
  let i = key.index + key[0].length
  const quote = objectText[i]
  if (quote === "'" || quote === '"' || quote === '`') {
    let value = ''
    for (i++; i < objectText.length; i++) {
      const char = objectText[i]
      if (char === '\\') value += objectText[++i]
      else if (char === quote) return value
      else value += char
    }
    return value
  }
  const literal = /^[^,\n}]*/.exec(objectText.slice(i))[0].trim()
  if (literal === 'true') return true
  if (literal === 'false') return false
  return literal || undefined
}

/**
 * The index of the brace that closes the one at `open`, skipping strings and
 * comments. Returns -1 if it is never closed.
 */
function matchingBrace(text, open) {
  let depth = 0
  for (let i = open; i < text.length; i++) {
    const c = text[i]
    if (c === '"' || c === "'" || c === '`') {
      for (i++; i < text.length && text[i] !== c; i++) {
        if (text[i] === '\\') i++
      }
      continue
    }
    if (c === '/' && text[i + 1] === '/') {
      while (i < text.length && text[i] !== '\n') i++
      continue
    }
    if (c === '/' && text[i + 1] === '*') {
      i = text.indexOf('*/', i + 2)
      if (i < 0) return -1
      i++
      continue
    }
    if (c === '{') depth++
    else if (c === '}' && --depth === 0) return i
  }
  return -1
}

/**
 * Split text into fenced and unfenced segments, so a transform can be
 * applied to prose only.
 */
function segments(text) {
  const out = []
  let fence = null
  let buffer = []
  const flush = (code) => {
    if (buffer.length) out.push({ code, text: buffer.join('\n') })
    buffer = []
  }
  for (const line of text.split('\n')) {
    const marker = /^\s*(`{3,}|~{3,})/.exec(line)
    if (marker && !fence) {
      flush(false)
      fence = marker[1]
      buffer.push(line)
    } else if (marker && fence && marker[1].startsWith(fence)) {
      buffer.push(line)
      flush(true)
      fence = null
    } else {
      buffer.push(line)
    }
  }
  flush(fence !== null)
  return out
}

export function outsideFences(text, fn) {
  return segments(text)
    .map((s) => (s.code ? s.text : fn(s.text)))
    .join('\n')
}

/** A page's metadata and its prose, with the preamble gone. */
export function parseMdx(source) {
  const meta = {}
  let body = source

  const frontmatter = /^---\r?\n([\s\S]*?)\r?\n---\r?\n?/.exec(body)
  if (frontmatter) {
    for (const line of frontmatter[1].split('\n')) {
      const kv = /^([A-Za-z_]\w*):\s*(.*)$/.exec(line)
      if (kv) meta[kv[1]] = kv[2].trim().replace(/^(['"])(.*)\1$/, '$2')
    }
    body = body.slice(frontmatter[0].length)
  }

  const block = findMetaBlock(body)
  if (block) {
    for (const field of META_FIELDS) {
      const value = readMetaField(block.text, field)
      if (value !== undefined && meta[field] === undefined) meta[field] = value
    }
    body = body.slice(0, block.start) + body.slice(block.end)
  }

  // Top-level JS imports. `from '…'` is what a JS import has and a Kotlin or
  // Java one does not, and code blocks are skipped regardless.
  body = outsideFences(body, (t) =>
    t.replace(/^import\s[^\n]*?\sfrom\s+['"][^'"]+['"];?[ \t]*$/gm, '')
  )

  return { meta, body: body.trim() }
}

/* ---------------------------------------------------------- to markdown */

const attr = (tag, name) => {
  const m = new RegExp(
    `\\s${name}\\s*=\\s*(?:"([^"]*)"|'([^']*)'|\\{\\s*(?:"([^"]*)"|'([^']*)'|\`([^\`]*)\`)\\s*\\})`
  ).exec(tag)
  return m ? m[1] ?? m[2] ?? m[3] ?? m[4] ?? m[5] : undefined
}

/**
 * The `scenario={{…}}` object of a PlaygroundSnippet. Written as JSON in
 * generated pages and as a JS object with template strings in hand-written
 * ones, so it is evaluated rather than JSON-parsed - the same approach as
 * `scripts/validate-playground-snippets.mjs`. The source is this repo's own.
 */
function readScenario(tag) {
  const m = /\sscenario\s*=\s*\{/.exec(tag)
  if (!m) return null
  const open = m.index + m[0].length - 1
  const close = matchingBrace(tag, open)
  if (close < 0) return null
  const objectText = tag.slice(open + 1, close).trim()
  try {
    return JSON.parse(objectText)
  } catch {
    try {
      // eslint-disable-next-line no-new-func
      return new Function(`return (${objectText})`)()
    } catch {
      return null
    }
  }
}

/**
 * The end of the opening tag that starts at `from`: the `>` that is not
 * inside a string or a `{…}` expression. A `scenario={{ … }}` runs to many
 * lines with nested braces, which a regex cannot follow.
 */
function endOfTag(text, from) {
  let depth = 0
  let quote = null
  for (let i = from; i < text.length; i++) {
    const c = text[i]
    if (quote) {
      if (c === '\\') i++
      else if (c === quote) quote = null
      continue
    }
    if (c === '"' || c === "'" || c === '`') quote = c
    else if (c === '{') depth++
    else if (c === '}') depth--
    else if (c === '>' && depth === 0) return i
  }
  return -1
}

/** Every `<Tag …>…</Tag>` or `<Tag …/>`, replaced by `fn(openTag, inner)`. */
function replaceElement(text, name, fn) {
  let out = ''
  let i = 0
  const open = new RegExp(`<${name.replace('.', '\\.')}(?=[\\s/>])`, 'g')
  for (;;) {
    open.lastIndex = i
    const m = open.exec(text)
    if (!m) break
    const start = m.index
    const end = endOfTag(text, start + m[0].length)
    if (end < 0) break
    const selfClosing = text[end - 1] === '/'
    const openTag = text.slice(start, end + 1)
    let inner = ''
    let after = end + 1
    if (!selfClosing) {
      const close = text.indexOf(`</${name}>`, after)
      if (close < 0) break
      inner = text.slice(after, close)
      after = close + name.length + 3
    }
    out += text.slice(i, start) + fn(openTag, inner)
    i = after
  }
  return out + text.slice(i)
}

const quoted = (text) =>
  text
    .split('\n')
    .map((line) => (line.trim() ? `> ${line}` : '>'))
    .join('\n')

/**
 * Strip the indentation shared by every non-blank line. A template string
 * starts straight after its opening backtick, so when the first line has no
 * indentation it is left out of the measurement.
 */
function dedent(text) {
  const lines = text.replace(/^\n+|\s+$/g, '').split('\n')
  const indentOf = (l) => /^[ \t]*/.exec(l)[0].length
  const measured = lines.filter((l, i) => l.trim() && (i > 0 || indentOf(l) > 0))
  const indent = measured.length ? Math.min(...measured.map(indentOf)) : 0
  return lines.map((l) => (indentOf(l) >= indent ? l.slice(indent) : l.trimStart())).join('\n')
}

function note(label, title, content) {
  const heading = `**${title ? `${label}: ${title}` : label}**`
  const body = dedent(content ?? '')
  return `\n${quoted(body ? `${heading}\n\n${body}` : heading)}\n`
}

function playgroundSnippet(tag, inner) {
  const title = attr(tag, 'title')
  const scenario = readScenario(tag) ?? {}
  let description = ''
  replaceElement(inner, 'PlaygroundSnippet.Description', (t, text) => {
    description = dedent(text)
    return ''
  })
  const parts = []
  if (title) parts.push(`**Example: ${title}**`)
  if (description) parts.push(description)
  if (scenario.schema?.trim()) parts.push('Schema:\n\n```taxi\n' + dedent(scenario.schema) + '\n```')
  if (scenario.query?.trim()) parts.push('Query:\n\n```taxi\n' + dedent(scenario.query) + '\n```')
  if (scenario.expectedJson?.trim()) {
    let result = scenario.expectedJson.trim()
    try {
      result = JSON.stringify(JSON.parse(result), null, 2)
    } catch {
      // Left as written.
    }
    parts.push('Result:\n\n```json\n' + result + '\n```')
  }
  return parts.length ? `\n${parts.join('\n\n')}\n` : ''
}

/** A link target made absolute, resolved against the page it appears on. */
function absoluteUrl(target, pageUrl) {
  if (/^(?:[a-z][a-z0-9+.-]*:|#)/i.test(target)) return target
  try {
    return new URL(target, `${SITE_URL}${pageUrl}`).href
  } catch {
    return target
  }
}

/**
 * The prose as markdown: the JSX the pages use rendered to the text it
 * carries, everything else left exactly as written. `pageUrl` is the page's
 * path on the site, used to make relative links absolute.
 */
export function toMarkdown(body, pageUrl = '/') {
  const markdown = outsideFences(body, (t) => {
    let s = t

    s = s.replace(/\{\/\*[\s\S]*?\*\/\}/g, '')
    s = s.replace(/<!--[\s\S]*?-->/g, '')

    s = replaceElement(s, 'PlaygroundSnippet', playgroundSnippet)

    s = replaceElement(s, 'Callout', (tag, inner) => {
      const warning = attr(tag, 'type') === 'warning'
      return note(warning ? 'Warning' : 'Note', attr(tag, 'title'), attr(tag, 'content') ?? inner)
    })
    s = replaceElement(s, 'Hint', (tag, inner) => note('Tip', undefined, inner))
    s = replaceElement(s, 'Discourage', (tag, inner) => note('Warning', undefined, inner))
    s = s.replace(/<Since\s+version=["']([^"']+)["']\s*\/>/g, '_Available since $1_')

    for (const name of ['Link', 'NextLink', 'a']) {
      s = replaceElement(s, name, (tag, inner) => {
        const href = attr(tag, 'href')
        return href ? `[${inner.trim()}](${href})` : inner
      })
    }
    for (const name of ['div', 'p', 'span', 'ul']) {
      s = replaceElement(s, name, (tag, inner) => inner)
    }
    s = replaceElement(s, 'li', (tag, inner) => `- ${inner.trim()}`)
    s = replaceElement(s, 'b', (tag, inner) => `**${inner}**`)
    s = replaceElement(s, 'strong', (tag, inner) => `**${inner}**`)
    s = replaceElement(s, 'em', (tag, inner) => `_${inner}_`)
    s = replaceElement(s, 'code', (tag, inner) => `\`${inner}\``)
    s = s.replace(/<br\s*\/?>/g, ' ')
    s = s.replace(/<svg[\s\S]*?<\/svg>/g, '')

    // Links and images: make relative targets absolute, so they still work
    // when the page is read away from the site.
    // Inline code is left alone: `Film[](id)` is Taxi, not a link.
    s = s
      .split(/(`[^`\n]*`)/)
      .map((part, i) =>
        i % 2
          ? part
          : part.replace(/(\]\()([^)\s]+)((?:\s+"[^"]*")?\))/g, (m, open, target, close) =>
              open + absoluteUrl(target, pageUrl) + close
            )
      )
      .join('')

    return s.replace(/\{' '\}/g, ' ')
  })
  return collapseBlankLines(markdown).trim()
}

/** At most one blank line in a row, outside code blocks. */
function collapseBlankLines(text) {
  const out = []
  let fence = null
  for (const line of text.split('\n')) {
    const marker = /^\s*(`{3,}|~{3,})/.exec(line)
    if (marker && !fence) fence = marker[1]
    else if (marker && fence && marker[1].startsWith(fence)) fence = null
    if (!fence && !line.trim() && !out[out.length - 1]?.trim()) continue
    out.push(line)
  }
  return out.join('\n')
}

/** Read, parse and render one page. */
export function loadPage(file, pageUrl) {
  const { meta, body } = parseMdx(readFileSync(file, 'utf8'))
  return { meta, body, markdown: toMarkdown(body, pageUrl) }
}

/**
 * Any JSX component tag left in rendered markdown, outside code blocks and
 * inline code. Used by the check script: a leftover tag means a component
 * the conversion does not know about yet.
 */
export function leftoverComponents(markdown) {
  const found = []
  outsideFences(markdown, (t) => {
    const prose = t.replace(/`[^`\n]*`/g, '')
    for (const m of prose.matchAll(/<\/?([A-Z][\w.]*)[\s/>]/g)) found.push(m[1])
    return t
  })
  return [...new Set(found)]
}
