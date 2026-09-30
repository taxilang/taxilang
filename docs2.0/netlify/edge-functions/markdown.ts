/**
 * Content negotiation for agents: a request for a docs page or release notes
 * page that asks for `text/markdown` is served the page's markdown copy, at
 * the page's own URL.
 *
 * The `.md` files are written at build time by `scripts/build-markdown.mjs`,
 * at the path this function computes: `/docs/taxiql/mutations` →
 * `/docs/taxiql/mutations.md`, `/docs` → `/docs.md`.
 *
 * The `header` condition below means this only runs when the `Accept` header
 * mentions `text/markdown`, so browsers are served the HTML without touching
 * a function.
 *
 * No imports, so it type-checks under the site's tsconfig as well as in
 * Netlify's Deno runtime.
 */
export default async (request: Request) => {
  const url = new URL(request.url)
  const path = url.pathname.replace(/\/+$/, '')
  return new URL(`${path}.md`, request.url)
}

export const config = {
  path: ['/docs', '/docs/*', '/changelog/releases/*'],
  // Already markdown.
  excludedPath: ['/*.md'],
  header: { accept: 'text/markdown' },
}
