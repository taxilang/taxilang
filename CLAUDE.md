# Taxi-Lang Claude Instructions

This file contains instructions and conventions for the Taxi-Lang project when working with Claude.

## Keep it small, and reuse what exists

These apply to whoever writes the code, including subagents, and to whoever writes a subagent's brief.

### Before adding a type, helper, parser or rule
- Search for the concept, not just the name: in this repo, in the sister projects (Orbital `~/dev/vyne`,
  taxihub `~/dev/taxihub`, copilot `~/dev/copilot`), and in the libraries already on the classpath.
  In your report, list what you searched for and what you found.
- The same goes for libraries. Before writing protocol, parsing, serialisation or infrastructure
  code, check what the libraries this project already depends on provide, and use that. Do not
  rebuild what a library gives you: for example, language-server features come from the LSP library
  already in use (LSP4J, `org.eclipse.lsp4j`, in the `language-server` module), not from hand-written
  message types or handlers.
- If it exists somewhere this module cannot depend on, stop and say so. Propose moving or exposing
  it in the project that owns it. Never copy it. A project owns its own API: its clients depend on
  its types, they do not re-declare them.
- Existing code is not automatically the pattern to follow. If the nearest example looks over-built,
  say so before copying its shape.

### Do not build
- An interface, wrapper or constructor parameter that exists only so a test can replace it. Test with
  the real thing: a temp directory, a real git repository, a local HTTP server, a `Map`. An interface
  needs two real implementations.
- A class whose only job is to select a message. Use a sealed hierarchy only for cases the caller
  handles differently.
- Anything nobody asked for: options, configuration, fallbacks, edge-case handling, compatibility
  shims, new commands or annotations. If you think one is needed, ask first.
- Custom code where the framework or an existing library already does it.
- General-purpose helpers inside a feature's package. Put code where its subject lives.
- Loosely typed maps (`Map<String, Any>`) as the shape of something read or written: a file, a
  message, a request, a response. Declare a data class for the shape, and let the serialisation
  library already in use (Jackson, in most modules) read and write it.
- Hand-written parsing or type coercion: pulling fields out of a map by name, casting them, or
  checking that they're present. That is the library's job. Configure it to fail on what's missing
  or wrong.

### Briefs to subagents
- Say what result is needed and point at this file. Do not prescribe seams, type hierarchies,
  edge cases or compatibility the owner did not ask for.

### Before raising an MR
- Read the whole diff yourself. A subagent's report and passing tests are not the review.
- List every new class, interface and public function. For each, name the existing thing you
  checked and why it did not fit. Delete any that only forward to something else.
- Have a reviewer that has not seen the plan read the diff for over-engineering, duplication and
  misplaced code. Fix what it finds before the MR goes up.
- Do not add complexity to satisfy an automated reviewer. Reject the comment and say why.

## Documentation

Documentation for the project is located in the `docs2.0` directory. This is a Next.js-based website with the following key locations:

- `docs2.0/src/pages/docs/` - Core documentation pages
- `docs2.0/src/pages/changelog/` - Changelog files and release notes
- `docs2.0/src/pages/docs/other-api-specs/` - Documentation for integrations with other API specs like OpenAPI

When updating documentation, look for the corresponding Markdown/MDX file in these directories.

## Design notes

Design notes live in `design-notes/` as Markdown, never HTML or MDX. Before writing one, read the
conventions (status badges, spec IDs, `:::compare` for side-by-side code, `> [!NOTE]` callouts,
mermaid) with `npx @orbitalhq/design-notes-viewer guide`, and run
`npx @orbitalhq/design-notes-viewer lint` after. `npx @orbitalhq/design-notes-viewer dev` serves the
notes as a site.

## Commit Conventions

The project uses conventional commits for version control. When making commits:

1. Use the conventional commits format: `type(scope): description`
   - Common types: `feat`, `fix`, `docs`, `chore`, `refactor`, `test`
   - Scope should describe the component being modified (e.g., `openapi`, `core`, `compiler`)

2. Write meaningful commit messages:
   - The first line should be a concise summary (under 72 characters)
   - Add a detailed description in the commit body, explaining the changes and their purpose

3. Example commit format:
   ```
   feat(openapi): improve operation kind detection based on HTTP methods
   
   Default operation kinds are now determined by HTTP method:
   - GET, HEAD, OPTIONS default to read operations
   - POST, PUT, PATCH, DELETE default to write operations
   
   The x-taxi-operation-kind extension is still supported as an override.
   This provides a better developer experience with less boilerplate while
   maintaining backward compatibility.
   ```

## Changelog Generation

The commit messages are automatically used to generate the project's changelog:

1. The commit body is automatically included in the changelog
2. Make sure commit messages are clear and user-focused, as they will appear in release notes
3. The changelog is generated into `docs2.0/src/pages/changelog/` and is arranged by:
   - `_versions/` - Raw files output by the changelog generator for each release
   - `releases/` - Aggregated changelog files per minor version (bundles all patches)
   - `next.md` files contain unreleased changes

4. The changelog is generated by running `npm run changelog` from the root of the docs2.0 project

## Testing Code Changes

After making code changes:

1. Run the appropriate Maven tests to verify your changes:
   ```bash
   ./mvnw test -pl <module-name>
   ```
   Example: `./mvnw test -pl swagger2taxi`

2. Make sure all tests pass before committing changes

## Taxi CLI smoke tests

The `taxi` CLI ships as a Java version and as a GraalVM native binary. Smoke tests in
`taxi-cli/src/test/java/lang/taxi/cli/smoke` run the built CLI as a process against both
(see "Testing" in `taxi-cli/Readme.md`).

- Every new CLI command or option gets a smoke test that runs on both versions. Mark a test
  `@OnlyOn(Distribution.JAVA|NATIVE, reason = "...")` only when it can't apply to the other, and say why.
- A new command needs a class annotated `@SmokeTest("<command>")`, or the build fails.
- Run them with `./mvnw verify -pl taxi-cli` (Java), or `./mvnw verify -pl taxi-cli -Pnative` with a GraalVM
  JDK (both). Code using reflection (config classes, Jackson types) can work on Java and fail only in the
  native binary, so run the native tests when changing it.

## General Development Practices

1. Maintain backward compatibility when possible. This does not apply to package repositories,
   credentials or publishing (`repositories`, `credentials`, `publishToRepository`, `taxi publish`),
   which have almost no users, so no compatibility code is written for them
2. Look at existing code patterns and follow the established style, for formatting and naming, not as
   a reason to repeat a design
3. Add appropriate tests for new functionality
4. Update documentation to reflect code changes