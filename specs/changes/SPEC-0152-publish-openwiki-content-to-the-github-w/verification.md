# Verification — SPEC-0152: Publish OpenWiki content to the GitHub wiki

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All tests are in `tools/docs-check/test/wiki-publish.test.mjs`; they ran and passed (34/34 in the
suite, 0 skipped) in `evidence/oms-knowledge-base-5.log`.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | one wiki page per published page, unique names, `Home`, no machine files | "publishes one page per openwiki page with unique names (AC-1)", "two sources with the same wiki page name are an error (AC-1)" (log -5, ok 24–25). The real tree converts to 31 pages + `_Sidebar` + `_Footer` | PASS |
| AC-2 | page links → wiki pages, anchors kept, no `.md` link left | "rewrites links between pages to wiki page names (AC-2)": sibling, `./`, `../section/page.md#anchor`, folder links and a page two folders deep; on the real tree no relative link is left and no wiki link ends in `.md` | PASS |
| AC-3 | repository links → GitHub `blob`/`tree` URLs; external links unchanged | "links repository files outside openwiki on GitHub (AC-3)" (incl. root-relative `/README.md`, links in code untouched, real `build.gradle` and `c4-model.md` links), "a link that leaves the repository is an error (AC-3)" | PASS |
| AC-4 | front matter removed, title H1 only when missing, body unchanged | "strips front matter and keeps the body (AC-4)": byte comparison of a body with a mermaid block, CRLF source | PASS |
| AC-5 | zero broken internal links; sidebar lists every page | "the converted openwiki has no broken internal links (AC-5)" (every wiki link of the real output resolves; > 50 links), "the sidebar groups pages under their section (AC-5)" (exact text) | PASS |
| AC-6 | broken internal link → non-zero exit, names page and link, nothing written | "a broken internal link fails the conversion (AC-6)" (CLI exit 1, `ERROR alpha/one.md: broken link …`, `--out` not created), "the CLI writes every page and reports the count (AC-6)" | PASS |
| AC-7 | workflow triggers, `GITHUB_TOKEN` only, converter before push, replace, no-op when unchanged | "the publish workflow is wired as specified (AC-7)" on `.github/workflows/openwiki-wiki-publish.yml`; `specs/tools/ci-workflow.test.mjs` still 9/9 | PASS |
| AC-8 | the live wiki renders `Home`, sidebar, cross-section links | Commit `dd5bbc0` on `main` triggered run https://github.com/tbaderts/oms/actions/runs/50057074501 (2026-12-17 12:51 UTC, conclusion `success`). `oms.wiki.git` now holds commit `3679a31 Publish OpenWiki @ dd5bbc0` with 33 files. `https://github.com/tbaderts/oms/wiki` (the root view) returns 200 with title `Home`, the sidebar (`wiki-rightbar`) and the footer; its links to `oms-core-*` pages are absolute `/wiki/` URLs. `wiki/oms-core-components` and `wiki/architecture-system-overview` (a cross-section link target and source) return 200. Checked with `curl` and a clone of the wiki repository on 2026-12-17 | PASS |

## Goal Assessment

Goal: "setup a Github Wiki Publish Action for the oms openwiki content. I would like to get the
openwiki stuff into a github wiki". The action and the converter exist and are tested: every
generated page, with working links, a sidebar and a "generated, do not edit" footer, is pushed to
the repository's wiki when `openwiki/` changes on `main`. What is not yet shown is the end result
the requester actually wants, the pages *in* the GitHub wiki: that needs the push to `main`, the
one-time wiki initialisation and a first run (AC-8). Until then the goal is met by construction
but not by observation.

Left out on purpose (proposal → Out of scope): publishing `oms-knowledge-base/`, edits in the
wiki (overwritten), two-way sync. Cosmetic: `Home` starts with OpenWiki's own `# Files` /
`# Directories` index headings, published as generated.

## Policy Review

Diff reviewed: `tools/docs-check/wiki-publish.mjs`, `tools/docs-check/test/wiki-publish.test.mjs`,
`.github/workflows/openwiki-wiki-publish.yml`, `tools/docs-check/README.md`,
`oms-knowledge-base/tools/knowledge-server.md`, `CLAUDE.md`. Other uncommitted files in the tree
belong to other sessions' tickets.

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | no contracts |
| P-02 | Specification before code, generated models only | N/A | no API or message models |
| P-03 | Never edit generated code | PASS | `openwiki/` only read; output goes to `--out` and the wiki |
| P-04 | Contracts evolve compatibly | N/A | no contract change |
| P-05 | Every state change is recorded in the event log | N/A | no order state |
| P-06 | Kafka only through the transactional outbox | N/A | no Kafka |
| P-07 | Schema changes through new Liquibase changesets | N/A | no database |
| P-08 | Concurrency and idempotency are explicit | PASS | `concurrency` group; no commit when the wiki is unchanged |
| P-09 | Commands and queries stay separate | N/A | no service API |
| P-10 | State transitions go through the state machine and task pipeline | N/A | no order state |
| P-11 | Layering and conventions | PASS | docs-check conventions: ESM, exported pure functions + CLI, exit codes 0/1/2 |
| P-12 | Jackson 3 only | N/A | no Java |
| P-13 | Errors and validation follow the framework specs | N/A | no service errors; explicit `ERROR` lines and exit codes |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | AC-1…AC-7 by tests written before the code; AC-8 is a declared live check, done after the first run (PASS) |
| P-15 | Observability | N/A | no service; the workflow logs the page count and "Wiki is up to date" |
| P-16 | Security | PASS | only `secrets.GITHUB_TOKEN`, `contents: write`; passed as a per-command `http.extraheader`, not in the URL or `.git/config`; only first-party actions |
| P-17 | Simplicity and dependencies | PASS | no new dependency; `package.json` unchanged. The R10 warnings concern other tickets' `docker-compose.yml` and `oms-core/build.gradle` |
| P-18 | Modules build standalone | N/A | no Gradle module touched |
| P-19 | Documentation follows behaviour | PASS | `knowledge-server.md` ("openwiki on GitHub"), docs-check README section, `CLAUDE.md` line; OpenWiki pages not edited |

## Independent Review

spec-reviewer: AC-1…AC-7 proven, AC-8 not yet provable at review time (checked afterwards, see the AC table); no blocking or major findings.
Minor findings and their resolution (implement was reopened once, T-10):

1. Bare relative wiki links could resolve outside the wiki on the `/wiki` root view → **fixed**:
   links are absolute `<repo>/wiki/<Page>` URLs (design → Alternatives & Decisions).
2. Link forms the regex does not handle (angle brackets, parentheses, `'title'`, reference
   definitions, HTML) → **documented** in the README "Not rewritten" row; none occur in OpenWiki
   today. The self-check now also fails on any relative link left in the output.
3. Root-relative `/path` links failed the run → **fixed**, resolved against the repository root
   (tested).
4. Token in the clone URL → **fixed**, passed as `http.extraheader` (tested in AC-7).
5. A fence line with an info string closed a fence → **fixed**, closing fences have no info
   string (tested). Indented code blocks remain unhandled: OpenWiki does not emit them.
6. No fixture deeper than one folder → **fixed**, `alpha/sub/deep.md` added.
7. `Home` shows OpenWiki's `# Files` headings → accepted, published as generated (Goal
   Assessment).

## Automated Evidence

`evidence/last-run.json`: ran 2026-12-17T11:05:15Z, result `pass`, module `oms-knowledge-base`;
policy check 0 errors, 4 warnings (all on other tickets' uncommitted files).

| Command | Exit | Time |
|---|---|---|
| `node ../tools/okf-check/okf-check.mjs .` | 0 | 2 s |
| `npm --prefix ../tools/okf-check test` | 0 | 19 s |
| `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 | 1 s |
| `node ../tools/docs-check/docs-check.mjs --root ..` | 0 | 1 s |
| `npm --prefix ../tools/docs-check test` (incl. 11 wiki-publish tests) | 0 | 8 s |

## Follow-ups

- Optionally have OpenWiki's root index read better as a wiki home (its `# Files` / `# Directories`
  headings); that is a generator change, not this ticket.

## Verdict

Verdict: GOAL MET
