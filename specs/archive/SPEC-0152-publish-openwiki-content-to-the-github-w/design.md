# Design — SPEC-0152: Publish OpenWiki content to the GitHub wiki

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- `openwiki/` holds the generated code wiki: 31 published pages (`index.md`, `quickstart.md` and
  eight section folders `architecture/ integrations/ oms-core/ operations/ services/ testing/
  tools/ workflows/`, each with an `index.md`), plus machine files that are not pages:
  `.claims/*.json`, `.page-manifest.json`, `.last-update.json` and `INSTRUCTIONS.md` (generator
  instructions).
- Page shape (e.g. `openwiki/oms-core/command-processing.md`): YAML front matter (`type`, `title`,
  `description`, `tags`, `sources`), then a `# Title` body. The index pages have front matter with
  only `okf_version` and body headings `# Files` / `# Directories` listing `[Title](page.md)` and
  `[section](section/)` links.
- Links seen in the tree: sibling and cross-section relative links (`command-processing.md`,
  `../oms-core/components.md#anchor`), folder links (`architecture/`), links out of `openwiki/`
  (`../../build.gradle`, `../../settings.gradle`,
  `../../oms-knowledge-base/architecture/context/c4-model.md`) and absolute `https://github.com/…`
  links. Ten pages contain ` ```mermaid ` blocks, which GitHub wikis render natively. No images.
- `.github/workflows/openwiki-update.yml` regenerates `openwiki/` nightly and opens a pull request
  (`openwiki/update`); merging it is the moment content reaches `main`.
- Closest existing examples:
  - Tool: `tools/docs-check/` — a Node 22 ESM package (`docs-check.mjs` exporting pure functions,
    CLI at the bottom, `js-yaml` its only dependency), tests in `tools/docs-check/test/*.test.mjs`
    with `node --test`, including `repo.test.mjs` that runs the checks on the real repository and
    lints `.github/workflows/build.yml` with `js-yaml`.
  - Workflow lint: `specs/tools/ci-workflow.test.mjs` (action pins `actions/checkout@v7`,
    `actions/setup-node@v7`).
- Module `oms-knowledge-base` verifies with, among others, `npm --prefix ../tools/docs-check test`;
  CI runs the same in the `docs` entry of the `node` job in `build.yml`.
- Read: `specs/project.md`, `specs/policies/architecture-policies.md`,
  `oms-knowledge-base/tools/knowledge-server.md` (openwiki as a knowledge repository),
  `tools/docs-check/README.md`.

## Approach

Two pieces: a converter in the existing docs tooling, and a publish workflow.

```mermaid
flowchart LR
  A[push to main<br/>openwiki/** changed<br/>or workflow_dispatch] --> B[checkout oms]
  B --> C[npm ci tools/docs-check]
  C --> D["node tools/docs-check/wiki-publish.mjs<br/>--src openwiki --out _wiki --commit SHA"]
  D -- exit 1: broken link / name clash --> X[job fails, wiki untouched]
  D --> E[clone oms.wiki.git with GITHUB_TOKEN]
  E --> F[replace wiki files with _wiki/*<br/>keep .git]
  F --> G{git status empty?}
  G -- yes --> H[log 'wiki up to date', exit 0]
  G -- no --> I[commit 'Publish OpenWiki @SHA' and push]
```

### Converter — `tools/docs-check/wiki-publish.mjs` (new)

Pure functions, exported for tests, plus a CLI:

```js
/** Published pages under srcDir: every *.md except INSTRUCTIONS.md at the root and anything under
 *  a dot-folder or named with a leading dot. Returns [{ rel: 'oms-core/components.md', … }]. */
export function listPages(srcDir)

/** 'index.md' → 'Home'; '<section>/index.md' → '<section>'; '<dir>/<name>.md' → '<dir>-<name>'
 *  (path segments joined with '-'); 'quickstart.md' → 'quickstart'. */
export function pageName(rel)

/** { pages: Map<pageName, markdown>, errors: string[] } — the whole wiki, including '_Sidebar'
 *  and '_Footer'. errors: name clashes and broken internal links, as '<source rel>: <message>'. */
export function convertWiki(srcDir, { repoUrl, branch = 'main', commit, repoRoot })

/** One page: strip front matter, add '# <title>' if no H1, rewrite links. */
export function convertPage(rel, text, ctx)
```

CLI: `node tools/docs-check/wiki-publish.mjs --src openwiki --out <dir> [--repo-url
https://github.com/tbaderts/oms] [--branch main] [--commit <sha>]`. It writes `<page>.md` for every
page into `<dir>` (created, must be empty or absent), prints `wrote N pages`, and exits `0`; on any
error it prints `ERROR <source>: <message>` lines, writes nothing and exits `1`; usage errors exit
`2` (same exit-code convention as `docs-check.mjs`). `repoRoot` is the parent of `--src`.

Rules, mapped to the proposal's What Changes:

1. **Page set and names (AC-1).** `listPages` + `pageName`. Name clashes (two sources → one name)
   are errors. Output file `<name>.md`; `Home.md` for the root index.
2. **Front matter (AC-4).** A leading `---\n…\n---\n` block is parsed with `js-yaml` and removed,
   together with blank lines directly after it. If the remaining body has no line starting with
   `# ` outside code fences and the front matter has a `title`, `# <title>\n\n` is prepended.
   Nothing else in the body changes except link targets.
3. **Links (AC-2, AC-3, AC-6).** Inline links and images `](target)` outside fenced code blocks
   and inline code spans. For each target, split off `#anchor`, then:
   - `http:`, `https:`, `mailto:`, or a bare `#anchor` → unchanged;
   - resolve it against the source page's folder; if inside `srcDir`:
     - a `.md` file that is a published page → `<pageName>` + anchor;
     - a folder (target ends in `/` or is a directory) with a published `index.md` →
       that index's page name + anchor;
     - anything else → **error** `broken link <target>` (AC-6);
   - outside `srcDir` but inside `repoRoot` → `<repoUrl>/tree/<branch>/<path>` if it is a directory,
     otherwise `<repoUrl>/blob/<branch>/<path>` (a missing repository file is also linked as `blob`:
     the wiki can't check it and docs-check is the place for repository link rot);
   - outside `repoRoot` → error.
4. **Sidebar (AC-5).** `_Sidebar.md`: `[Home](Home)`, `[quickstart title](quickstart)`, then per
   section folder in alphabetical order a `**[<section>](<section>)**` line followed by
   `- [<page title>](<page name>)` for each other page of the section, alphabetical by title. The
   title is the front-matter `title`, else the first `# ` heading, else the page name.
5. **Footer.** `_Footer.md`: "Generated from [`openwiki/`](<repoUrl>/tree/<branch>/openwiki) at
   commit `<short sha>`. Do not edit here: changes are overwritten by the next publish." (no commit
   line when `--commit` is absent).
6. **Self-check (AC-5).** `convertWiki` resolves every internal link of the output (targets
   without `:` or `/` and not starting with `#`) against the output page names and reports
   unresolved ones as errors, so a converter bug can't publish broken links either.

### Workflow — `.github/workflows/openwiki-wiki-publish.yml` (new)

```yaml
name: OpenWiki Wiki Publish

# Publishes openwiki/ to the repository's GitHub wiki (SPEC-0152), converted by
# tools/docs-check/wiki-publish.mjs. The wiki is replaced as a whole: edits made in the wiki are lost.
on:
  push:
    branches: [main]
    paths: ["openwiki/**", "tools/docs-check/wiki-publish.mjs", ".github/workflows/openwiki-wiki-publish.yml"]
  workflow_dispatch:

permissions:
  contents: write

concurrency:
  group: openwiki-wiki-publish
  cancel-in-progress: false

jobs:
  publish:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v7
      - uses: actions/setup-node@v7
        with:
          node-version: 22
      - name: Install docs-check
        run: npm ci --prefix tools/docs-check
      - name: Convert openwiki to wiki pages
        run: node tools/docs-check/wiki-publish.mjs --src openwiki --out "$RUNNER_TEMP/wiki-out" --repo-url "https://github.com/${{ github.repository }}" --branch main --commit "${{ github.sha }}"
      - name: Publish to the wiki
        env:
          GH_TOKEN: ${{ secrets.GITHUB_TOKEN }}
        run: |
          git clone --depth 1 "https://x-access-token:${GH_TOKEN}@github.com/${{ github.repository }}.wiki.git" "$RUNNER_TEMP/wiki"
          cd "$RUNNER_TEMP/wiki"
          find . -mindepth 1 -maxdepth 1 ! -name .git -exec rm -rf {} +
          cp -R "$RUNNER_TEMP/wiki-out/." .
          git add -A
          if git diff --cached --quiet; then echo "Wiki is up to date"; exit 0; fi
          git -c user.name="github-actions[bot]" -c user.email="41898282+github-actions[bot]@users.noreply.github.com" \
            commit -m "Publish OpenWiki @ ${GITHUB_SHA::7}"
          git push origin HEAD
```

The token is passed through `env`, never echoed; the clone URL is not printed because `git clone`
masks credentials and Actions masks the secret in logs. The `bot` e-mail is GitHub's public
noreply address for `github-actions[bot]`.

## Contract Changes

None — no OpenAPI or Avro change; the wiki page format is internal to the converter.

## Data & Persistence

None — no database. The only persisted output is the wiki's git repository, which is replaced on
each publish.

## Events & Messaging

None — no Kafka or outbox involvement.

## Domain, State & Orchestration

None — no order state. Error handling of the converter: exit `1` with one `ERROR` line per
problem and no output written; exit `2` on usage errors.

## Alternatives & Decisions

- **Decision — converter lives in `tools/docs-check/`** (new file `wiki-publish.mjs`, new test
  `test/wiki-publish.test.mjs`). Alternatives: a new `tools/wiki-publish/` package, or a
  third-party wiki action. A new package needs its own `package.json`, `npm ci`, a new module or CI
  entry to get its tests run (`specs/config.json` cannot change while a ticket is on autopilot),
  and duplicates `js-yaml`. Putting it in docs-check reuses the dependency, and its tests run
  automatically in `oms-knowledge-base` verify and in the `docs` CI entry. It stays a separate
  script, not a docs-check rule, because it produces output rather than checking.
- **Decision — plain `git` push with `GITHUB_TOKEN`, no marketplace action.** Alternatives:
  `Andrew-Chen-Wang/github-wiki-action` or similar. They copy a folder as is (no link rewriting
  or flattening, so the converter is needed anyway) and add a third-party action with write access.
  The `git` step is eight lines. No new dependency or build change (P-17): no new npm package,
  `docs-check`'s `package.json` is unchanged.
- **Decision — flat names `<section>-<page>`.** Alternative: keep sub-folders in the wiki repo
  (GitHub accepts them) and keep the bare file names. Rejected: wiki page names must still be unique
  across folders (nine `index.md`), and links resolve by name, not path.
- **Decision — publish on `main` only, after the OpenWiki PR is merged**, not from the scheduled
  update job: unreviewed content never reaches the wiki (proposal, open question 1).
- **Decision — replace the whole wiki each run.** Alternative: copy over without deleting.
  Rejected: removed or renamed pages would linger.

- **Changed during implementation (independent review): wiki links are absolute
  `<repoUrl>/wiki/<Page>[#anchor]` URLs**, not bare page names. A bare relative link resolves
  against the browser URL, and the wiki home is served at `/<owner>/<repo>/wiki` with no page
  segment, so `](oms-core-components)` would open `/<owner>/<repo>/oms-core-components` there.
  GitHub's own wiki documentation links pages by full URL. Rejected: `[[Title|Page]]` wiki syntax
  (titles containing `|` or `]` need escaping, and it is not portable Markdown). The output
  self-check treats links under `<repoUrl>/wiki/` as internal and any other relative link as
  unresolved. Same review: a root-relative link (`/path`) resolves against the repository root;
  a closing code fence carries no info string; the workflow passes the token as an
  `http.extraheader` instead of in the clone URL, so it is not stored in `.git/config`.

## Risks & Mitigations

- **`GITHUB_TOKEN` may not be allowed to push to the wiki** → if the first run fails with 403, the
  fallback (proposal open question 3) is a fine-grained token in a repository secret, changing only
  the `env` line. Recorded in the documentation note.
- **The wiki repository does not exist until a first page is saved in the UI** → the clone fails
  with "repository not found"; the documentation note gives the one-time step. AC-8 is checked after it.
- **A generated page with a broken link** → the converter fails the job before touching the wiki
  (AC-6); the live wiki keeps the previous version.
- **Two publishes racing** → `concurrency` group serialises them.
- **Link syntax edge cases** (links in code, reference-style links) → links in fences and inline
  code are left alone and tested; reference-style links are not used by OpenWiki today, and any
  that appear are left unchanged.
- **Name collisions as OpenWiki grows** (e.g. a page `oms-core-components.md` at the root) →
  detected and reported as errors (AC-1).

## Test Strategy

All tests in the new `tools/docs-check/test/wiki-publish.test.mjs` (`node --test`), using a small
fixture tree `tools/docs-check/test/fixtures/wiki/` plus the real `openwiki/`.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit + repository | wiki-publish.test.mjs#"publishes one page per openwiki page with unique names" | on the real `openwiki/`: page count = published `.md` count, names unique, `Home` present, no `.claims`/manifest/`INSTRUCTIONS` output; fixture with a name clash → error |
| AC-2 | unit | wiki-publish.test.mjs#"rewrites links between pages to wiki page names" | sibling, `../section/page.md#anchor`, folder `section/` links on fixtures → page names with anchors; no output link ends in `.md` (real tree) |
| AC-3 | unit | wiki-publish.test.mjs#"links repository files outside openwiki on GitHub" | `../../build.gradle` → `/blob/main/build.gradle`, a folder → `/tree/main/…`; `https:` and `mailto:` unchanged; links in code fences and inline code unchanged |
| AC-4 | unit | wiki-publish.test.mjs#"strips front matter and keeps the body" | no `---` front matter; `# title` added only when no H1; body incl. a ` ```mermaid ` block equals the source body byte for byte (with links rewritten) |
| AC-5 | repository | wiki-publish.test.mjs#"the converted openwiki has no broken internal links" | every internal link in every output page and `_Sidebar` resolves to an output page; sidebar lists every page |
| AC-6 | unit (CLI) | wiki-publish.test.mjs#"a broken internal link fails the conversion" | CLI on a fixture with a missing target exits 1, prints `ERROR <source>: broken link …`, writes no files |
| AC-7 | repository (workflow lint) | wiki-publish.test.mjs#"the publish workflow is wired as specified" | parsed `openwiki-wiki-publish.yml`: `push` on `main` with `openwiki/**` path filter, `workflow_dispatch`; `permissions` = `{contents: write}`; only `secrets.GITHUB_TOKEN` referenced; pins checkout/setup-node `@v7`; converter step before push step; push step clones `.wiki.git`, deletes all but `.git`, and exits 0 on `git diff --cached --quiet` before `commit`/`push` |
| AC-8 | e2e (manual) | verification.md → "live wiki check" | after the first run on `main`: `Home` and sidebar render; a cross-section link opens the target page. Recorded with the run URL |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | no contracts added or changed |
| P-02 | Specification before code, generated models only | n/a | no API or message models |
| P-03 | Never edit generated code | comply | `openwiki/` pages are read only; the converter writes to a temporary folder and the wiki, never back into `openwiki/` |
| P-04 | Contracts evolve compatibly | n/a | no contract change |
| P-05 | Every state change is recorded in the event log | n/a | no order state |
| P-06 | Kafka only through the transactional outbox | n/a | no Kafka |
| P-07 | Schema changes through new Liquibase changesets | n/a | no database |
| P-08 | Concurrency and idempotency are explicit | comply | publish is idempotent (no commit when nothing changed); `concurrency` group serialises runs |
| P-09 | Commands and queries stay separate | n/a | no service API |
| P-10 | State transitions go through the state machine and task pipeline | n/a | no order state |
| P-11 | Layering and conventions | comply | follows docs-check conventions: Node 22 ESM, exported pure functions + CLI, exit codes 0/1/2, tests under `test/` |
| P-12 | Jackson 3 only | n/a | no Java |
| P-13 | Errors and validation follow the framework specs | n/a | no service errors; converter errors are explicit `ERROR` lines and exit codes |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | AC-1…AC-7 in `wiki-publish.test.mjs`, written before the converter; AC-8 is an inherently live check, recorded manually |
| P-15 | Observability | n/a | no service; the workflow logs the page count and whether it pushed |
| P-16 | Security | comply | only the workflow's `GITHUB_TOKEN` via `secrets`, scoped `contents: write`, no secret in code; no third-party action with write access |
| P-17 | Simplicity and dependencies | comply | no new dependency or package (reuses docs-check's `js-yaml`); decision recorded above |
| P-18 | Modules build standalone | n/a | no Gradle module touched; docs-check stays installable on its own |
| P-19 | Documentation follows behaviour | comply | knowledge-base note and docs-check README updated (below); generated OpenWiki pages not hand-edited |

## Knowledge Base Updates

- `oms-knowledge-base/tools/knowledge-server.md` → in the "Two repositories" passage on
  `openwiki`, add that the generated wiki is also published to `https://github.com/tbaderts/oms/wiki`
  by `openwiki-wiki-publish.yml` on every change on `main`, read-only, plus the one-time wiki
  initialisation and the token fallback.
- `tools/docs-check/README.md` → a "Publishing the OpenWiki to the GitHub wiki" section: the CLI,
  its rules (names, links, front matter, sidebar), exit codes.
- `CLAUDE.md` → "OpenWiki" section: one line with the wiki URL.
