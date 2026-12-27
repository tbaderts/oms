# Tasks — SPEC-0152: Publish OpenWiki content to the GitHub wiki

> **Stage 3 of 3 — the executable plan.** The implement stage works top to bottom and ticks each
> box only when its `verify:` check passes. Keep tasks small (one focused change, about one
> red→green cycle) and in dependency order:
>
> 1. Contracts (oms-contracts) and regeneration
> 2. Migration (new Liquibase changelog)
> 3. Behaviour, one task per AC or slice: write the failing test, implement, make it green
> 4. Wiring: API, messaging, configuration
> 5. Observability (logs, metrics)
> 6. Knowledge base and docs
> 7. Full verification (`spec verify`)
>
> Format, which the gate parses:
>
> ```
> - [ ] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.example.oms…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Add the fixture tree and a failing test for the page set and names; implement `listPages` and `pageName` with clash detection (AC-1)
  - files: tools/docs-check/test/fixtures/wiki/**, tools/docs-check/test/wiki-publish.test.mjs, tools/docs-check/wiki-publish.mjs
  - verify: `node --test --test-name-pattern="publishes one page" tools/docs-check/test/wiki-publish.test.mjs` passes
- [x] **T-2** Write the failing front-matter test, then implement front-matter stripping and the title heading in `convertPage` (AC-4)
  - files: tools/docs-check/test/wiki-publish.test.mjs, tools/docs-check/wiki-publish.mjs
  - verify: `node --test --test-name-pattern="strips front matter" tools/docs-check/test/wiki-publish.test.mjs` passes
- [x] **T-3** Write the failing link tests, then implement link rewriting for page, folder, repository and external links, with code fences and inline code left alone (AC-2, AC-3)
  - files: tools/docs-check/test/wiki-publish.test.mjs, tools/docs-check/wiki-publish.mjs
  - verify: `node --test --test-name-pattern="rewrites links|links repository files" tools/docs-check/test/wiki-publish.test.mjs` passes
- [x] **T-4** Write the failing broken-link CLI test, then implement `convertWiki` errors and the CLI (`--src --out --repo-url --branch --commit`, exit codes 0/1/2, nothing written on error) (AC-6)
  - files: tools/docs-check/test/wiki-publish.test.mjs, tools/docs-check/wiki-publish.mjs
  - verify: `node --test --test-name-pattern="broken internal link" tools/docs-check/test/wiki-publish.test.mjs` passes
- [x] **T-5** Write the failing repository test, then implement `_Sidebar`, `_Footer` and the output self-check on the real `openwiki/` (AC-5, AC-1)
  - files: tools/docs-check/test/wiki-publish.test.mjs, tools/docs-check/wiki-publish.mjs
  - verify: `node --test --test-name-pattern="no broken internal links|publishes one page" tools/docs-check/test/wiki-publish.test.mjs` passes, and `node tools/docs-check/wiki-publish.mjs --src openwiki --out <scratch dir>` exits 0 and prints `wrote 33 pages` (31 pages + sidebar + footer)
- [x] **T-6** Write the failing workflow lint test, then add `.github/workflows/openwiki-wiki-publish.yml` as in the design (AC-7)
  - files: tools/docs-check/test/wiki-publish.test.mjs, .github/workflows/openwiki-wiki-publish.yml
  - verify: `node --test --test-name-pattern="publish workflow" tools/docs-check/test/wiki-publish.test.mjs` passes, and `cd specs/tools && node --test ci-workflow.test.mjs` still passes
- [x] **T-7** Document the publish: docs-check README section, the knowledge-server page's openwiki passage (wiki URL, one-time wiki init, token fallback) and the CLAUDE.md OpenWiki line (AC-8)
  - files: tools/docs-check/README.md, oms-knowledge-base/tools/knowledge-server.md, CLAUDE.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` and `node tools/docs-check/docs-check.mjs` report no errors
- [x] **T-8** Run the whole docs-check test suite (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7)
  - files: none
  - verify: `npm --prefix tools/docs-check test` passes
- [x] **T-10** Apply the independent-review fixes test-first: absolute `<repo>/wiki/<Page>` links, root-relative links, strict closing fences, a two-level fixture page, the token as an extraheader, README link-form limits (AC-2, AC-3, AC-5, AC-7)
  - files: tools/docs-check/wiki-publish.mjs, tools/docs-check/test/wiki-publish.test.mjs, .github/workflows/openwiki-wiki-publish.yml, tools/docs-check/README.md
  - verify: `npm --prefix tools/docs-check test` passes
- [x] **T-9** Run spec verify (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8)
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0152` exits 0

## Notes

- AC-8 (the live wiki renders) can only be observed after this change is pushed to `main`, the
  wiki has its first page, and the workflow has run. verification.md records it as a manual,
  post-push check; T-7 documents the steps that make it possible.
- `CLAUDE.md` is a project file, not module code; the `early` hook rule does not cover it.
- T-1: the fixture trees are built inside `wiki-publish.test.mjs` (as `docs-check.test.mjs` does)
  instead of a committed `test/fixtures/wiki/` folder, so CRLF checkouts and docs-check's own
  scans cannot touch them.
- T-5: the plan first said 34 pages; the real tree has 31 published pages (32 `.md` files
  including `INSTRUCTIONS.md`), so the CLI writes 33.
- T-7: the `CLAUDE.md` line went into "Questions?" rather than the `## OpenWiki` section, because
  that section sits between `<!-- OPENWIKI:START/END -->` markers that the OpenWiki generator
  rewrites.
- T-10 (after the independent review, verify reopened to implement): absolute wiki links,
  root-relative links, strict closing fences, a two-level fixture page, the token as an
  extraheader, and the README listing link forms that are not rewritten. Recorded in design.md →
  Alternatives & Decisions.
