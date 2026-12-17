# Proposal — SPEC-0152: Publish OpenWiki content to the GitHub wiki

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The generated code wiki in `openwiki/` (32 Markdown pages in 9 sections, kept current by the
scheduled `.github/workflows/openwiki-update.yml`, which opens a pull request) is only readable as
loose files in the repository tree or through the local knowledge server (`kb-explorer`). People
browsing `github.com/tbaderts/oms` have no navigable wiki: the repository's GitHub wiki is enabled
but empty (`/wiki` redirects to the repository). The requester wants "the openwiki stuff into a
github wiki" via a GitHub Action (ticket Goal).

The pages cannot be copied as they are. A GitHub wiki is a flat namespace: a page's name is its file
name, and links between pages are page names, not relative `.md` paths. The OpenWiki pages live in
sub-folders with repeated names (nine `index.md` files), link to each other with relative paths
(`../oms-core/command-processing.md`), link out of `openwiki/` into the repository
(`../../oms-knowledge-base/...`), start with YAML front matter (title, sources) that a wiki would
render as raw text, and sit next to machine files (`.claims/`, `.page-manifest.json`,
`INSTRUCTIONS.md`) that are not documentation. Copied unchanged, most links would be broken.

If nothing is done, the generated wiki stays invisible to anyone not running the local stack.

## What Changes

- A new GitHub Actions workflow publishes `openwiki/` to the repository's GitHub wiki
  (`tbaderts/oms.wiki.git`) whenever `openwiki/**` changes on `main` (which includes merging the
  OpenWiki update pull request), and on manual dispatch.
- A converter, run by that workflow and runnable locally, turns `openwiki/` into a flat set of wiki
  pages:
  - every page gets a unique wiki page name derived from its path; `openwiki/index.md` becomes
    `Home`;
  - links between OpenWiki pages are rewritten to wiki page links, anchors kept;
  - links to repository files outside `openwiki/` become absolute `https://github.com/tbaderts/oms/blob/main/…`
    links; external links are unchanged;
  - YAML front matter is removed and its `title` becomes the page heading where the page has none;
  - a `_Sidebar.md` lists the sections and pages; a `_Footer.md` says the wiki is generated and
    names the source commit;
  - `.claims/`, dot-files and `INSTRUCTIONS.md` are not published.
- The wiki is replaced as a whole each run: pages whose source was removed disappear from the wiki.
- No **BREAKING** changes: nothing in the services, contracts or `openwiki/` itself changes.

## Scope

### In scope

- The converter, with automated tests, and the publish workflow.
- A short documentation note (where the wiki is published, how it is regenerated, the one-time
  wiki initialisation).

### Out of scope

- Generating or editing OpenWiki content (that stays with `openwiki-update.yml` and the `openwiki`
  skill); pages are published as generated.
- Publishing `oms-knowledge-base/` to the wiki.
- Editing in the wiki: manual wiki edits are overwritten by the next publish.
- Two-way sync, wiki-to-repo pull requests, GitHub Pages or any other site generator.
- Changing the OpenWiki update workflow's trigger or review process.

## Acceptance Criteria

- **AC-1** — Given the current `openwiki/` tree, when the converter runs, then it writes exactly one
  wiki page per published Markdown page (every `*.md` except `INSTRUCTIONS.md` and files under
  dot-folders), all page names are unique, `openwiki/index.md` is written as `Home.md`, and no file
  from `.claims/`, `.page-manifest.json` or `.last-update.json` appears in the output.
- **AC-2** — Given a page that links to another OpenWiki page with a relative path (with or without
  `#anchor`, from any folder depth), when it is converted, then the link targets that page's wiki
  page name with the anchor kept, and no link in the output ends in `.md`.
- **AC-3** — Given a page that links to a repository file or folder outside `openwiki/` (e.g.
  `../../oms-knowledge-base/architecture/context/…`), when it is converted, then the link becomes an
  absolute `https://github.com/tbaderts/oms/blob/main/<repo path>` (or `/tree/main/` for a folder)
  URL; and given an absolute `http(s)` or `mailto:` link, then it is left unchanged.
- **AC-4** — Given a page with YAML front matter, when it is converted, then the output has no front
  matter and starts with a level-1 heading equal to the front-matter `title` if the body had no
  level-1 heading, and the rest of the body (including ` ```mermaid ` blocks) is byte-for-byte
  unchanged apart from rewritten links.
- **AC-5** — Given the converted output for the current `openwiki/` tree, when every internal wiki
  link in every page and in `_Sidebar.md` is resolved, then each resolves to a page in the output
  (zero broken internal links), and `_Sidebar.md` lists every published page under its section.
- **AC-6** — Given a page linking to an OpenWiki page that does not exist, when the converter runs,
  then it exits non-zero and names the source page and the broken link, so a broken wiki is never
  published.
- **AC-7** — Given the publish workflow, when it is linted by an automated test, then it runs on
  `push` to `main` filtered to `openwiki/**` and on `workflow_dispatch`, uses only the
  `GITHUB_TOKEN` with `contents: write` (no personal tokens), runs the converter before pushing,
  pushes to `<repo>.wiki.git` replacing its contents, and does nothing (no commit, success) when the
  converted output equals the current wiki.
- **AC-8** — Given the converter output was published, when the wiki is opened at
  `https://github.com/tbaderts/oms/wiki`, then `Home` and the sidebar render and a link from one
  section's page to another section's page opens that page. (Checked once manually after the first
  workflow run on `main`; recorded in verification.md.)

## Impact

| Area | Impact |
|---|---|
| Modules | oms-knowledge-base (documentation tooling and the documentation note); plus a new workflow in `.github/workflows/` |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | none; readers of the GitHub wiki gain the generated pages |
| Knowledge base | a note in `oms-knowledge-base/tools/` (or the existing OpenWiki/doc tooling page) on the wiki publish; `CLAUDE.md` OpenWiki section gets the wiki URL |

## Open Questions

- [resolved] When should the wiki be published? → assumption: on every push to `main` that changes
  `openwiki/**` (so merging the OpenWiki update PR publishes it) plus manual dispatch; not on the
  OpenWiki schedule itself, since unreviewed PR content should not reach the wiki.
- [resolved] How are wiki page names formed from nested paths? → assumption: section and file name
  joined (e.g. `oms-core/command-processing.md` → `oms-core-command-processing`, section
  `index.md` → the section name), `index.md` at the root → `Home`. Cheap to change; it only affects
  wiki URLs.
- [resolved] Authentication → assumption: the workflow's `GITHUB_TOKEN` with `contents: write` can
  push to the same repository's wiki; no extra secret. If it proves insufficient on the first run,
  a fine-grained token secret is the fallback, decided then.
- [deferred] The wiki has no first page yet, and GitHub creates `oms.wiki.git` only when the first
  page is saved through the web UI. → safe to defer: it is a one-time manual step for the
  maintainer before the first run, documented in the note, and AC-8 is checked after it.
- [resolved] Where does the converter live and which module verifies it? → assumption: a small Node
  tool under `tools/` with `node --test` tests, attributed to `oms-knowledge-base` (documentation
  tooling, like `tools/docs-check`). The exact place and how its tests run in verify is decided in
  the design.
