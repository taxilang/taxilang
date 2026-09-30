// Checks the generated markdown after `build-markdown.mjs` has run. Fails if:
//
// - a page still contains a JSX component tag outside a code block, which
//   means `lib/mdxSource.mjs` does not know how to convert that component yet
// - a sidebar link has no markdown file
// - a PlaygroundSnippet produced no code (its scenario could not be read)
//
// Run with `npm run check:llms`.

import { existsSync, readFileSync } from 'node:fs'
import { join } from 'node:path'
import { leftoverComponents } from './lib/mdxSource.mjs'
import { markdownPath, pages } from './build-markdown.mjs'
import { readSidebar } from './build-llms-full.mjs'

const PUBLIC = 'public'
const problems = []

for (const { file, url } of pages()) {
  const out = join(PUBLIC, markdownPath(url))
  if (!existsSync(out)) {
    problems.push(`${url}: no markdown file at ${out}`)
    continue
  }
  const markdown = readFileSync(out, 'utf8')
  const leftovers = leftoverComponents(markdown)
  if (leftovers.length) problems.push(`${url}: unconverted components ${leftovers.join(', ')} (${file})`)

  const snippets = (readFileSync(file, 'utf8').match(/<PlaygroundSnippet[\s>]/g) ?? []).length
  const examples = (markdown.match(/^(?:Schema|Query):$/gm) ?? []).length
  if (snippets && !examples) problems.push(`${url}: ${snippets} PlaygroundSnippet(s) produced no code`)
}

for (const link of readSidebar()) {
  if (!existsSync(join(PUBLIC, markdownPath(link.href)))) {
    problems.push(`sidebar link ${link.href}: no markdown file`)
  }
}

for (const file of ['llms.txt', 'llms-full.txt']) {
  if (!existsSync(join(PUBLIC, file))) problems.push(`${file}: missing from ${PUBLIC}/`)
}

if (problems.length) {
  console.error(`Markdown check failed:\n${problems.map((p) => `  - ${p}`).join('\n')}`)
  process.exit(1)
}
console.log('Markdown check passed')
