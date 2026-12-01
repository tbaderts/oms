# Verification — SPEC-0083: Show each knowledge base as separate tree

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Tests are vitest in `../developer-cockpit` and ran in `npm test` (evidence/developer-cockpit-2.log:
all files pass). Per-test results were confirmed by name with
`npx vitest run test/main/KbService.test.ts test/main/kb.ipc.test.ts test/renderer/KbTree.test.tsx --reporter=verbose`:
25 passed, 1 skipped. The skipped test is the pre-existing, host-dependent SPEC-0061 test. All 10
SPEC-0083 tests passed, including the review's edge-case test.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Two sections, main then openwiki, expanded; no openwiki folder in main; each lists its own folders | `KbService.test.ts` › "groups the folder tree by knowledge base, main root first (SPEC-0083)" (order, availability, main ids `capabilities, domain, root` without `openwiki`, wiki = `openwiki/oms-core` + `root`). `KbTree.test.tsx` › "shows one expanded section per knowledge base (SPEC-0083)" (two `data-kb-base` headers in order, both `aria-expanded=true`, folders scoped per section, `openwiki` appears once). `kb.ipc.test.ts` › "kb:getBases returns the grouped tree (SPEC-0083)" | PASS |
| AC-2 | A document in the openwiki section opens under its unchanged path | `KbTree.test.tsx` › "opens a document of an additional knowledge base (SPEC-0083)" (`getDocuments('openwiki/oms-core')`, `onSelect` with the document path). `KbService.test.ts` › "groups the folder tree…" (`getDocuments('openwiki/oms-core')` relative paths `openwiki/oms-core/*.md`; `getDocument('openwiki/oms-core/outbox.md').path` is in the wiki folder) | PASS |
| AC-3 | Sections collapse/expand independently | `KbTree.test.tsx` › "collapses and expands a knowledge base section on its own (SPEC-0083)" | PASS |
| AC-4 | Missing root listed disabled, "unavailable", no folders | `KbService.test.ts` › "lists a missing additional root as unavailable (SPEC-0083)". `kb.ipc.test.ts` › "kb:getBases returns the grouped tree (SPEC-0083)" (`later` root unavailable). `KbTree.test.tsx` › "shows an unavailable knowledge base disabled (SPEC-0083)" (`aria-disabled=true`, not a button, "unavailable") | PASS |
| AC-5 | No additional roots: no header, today's top-level folders | `KbTree.test.tsx` › "keeps the plain folder tree with a single knowledge base (SPEC-0083)". `KbService.test.ts` › "a single knowledge base is one base with today's categories (SPEC-0083)". The pre-existing "shows folders by default, and types when switched" test is unchanged and passes | PASS |
| AC-6 | Per-section counts, summing to all scanned documents | `KbService.test.ts` › "groups the folder tree…" (3 + 3, navigation files excluded, sum = total of `getTypeGroups()` counts = every scanned non-navigation document). `KbTree.test.tsx` › "shows one expanded section…" (headers show 3 and 2) | PASS |

## Goal Assessment

Goal: "for knowledge base, show each knowledge base/bundle as a separate tree/structure, similar to
how it's done in kb-explorer".

- The cockpit's Folders tree now shows each configured knowledge base (`oms-knowledge-base`,
  `openwiki`) as its own collapsible tree, headed by its name with a Database icon. A missing one
  is shown greyed out as "unavailable", and a single base shows the plain tree. This is the same
  behaviour as kb-explorer's `RepositoryView`.
- **Deliberate differences from kb-explorer, agreed in the proposal:**
  - The Types view stays combined across bases, as it does in kb-explorer.
  - An additional root's own root-level files go in a `root` folder. kb-explorer lists them loose
    under the section.
  - The cockpit doesn't have kb-explorer's status/trust filters.
- No gap remains against what the requester asked for.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No OpenAPI/Avro involved. The diff is in the cockpit (TS) and docs. |
| P-02 | Specification before code, generated models only | N/A | No contract models. `KbBase` is a cockpit-internal IPC type next to its siblings in `src/shared/types/kb.ts`. |
| P-03 | Never edit generated code | PASS | No generated files in either diff. |
| P-04 | Contracts evolve compatibly | PASS | Additive IPC channel `kb:getBases`. `kb:getCategories`/`kb:getDocuments` are unchanged, and their existing tests pass. |
| P-05 | Every state change is recorded in the event log | N/A | No order state. |
| P-06 | Kafka only through the transactional outbox | N/A | No Kafka. |
| P-07 | Schema changes through new Liquibase changesets | N/A | No database. |
| P-08 | Concurrency and idempotency are explicit | N/A | Read-only, in-memory data. |
| P-09 | Commands and queries stay separate | N/A | No OMS APIs. |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No order state. |
| P-11 | Layering and conventions | PASS | Service → IPC → preload → store → view, as for `getTypeGroups`. `BaseSection` mirrors `TypeSection` and kb-explorer's `RepositorySection`. |
| P-12 | Jackson 3 only | N/A | No Java. |
| P-13 | Errors and validation follow the framework specs | PASS | No API errors. The store catches a failed `getBases` and falls back to the plain tree; categories are kept. A missing folder is surfaced as "unavailable", not swallowed. |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | The tests were written and seen failing before each implementation step (T-1, T-2, T-4). Every AC is mapped above. |
| P-15 | Observability | N/A | Desktop UI read path. No logging added, and no `console` calls in the diff. |
| P-16 | Security | PASS | No secrets. `kb:getBases` takes no input and reads only configured roots. |
| P-17 | Simplicity and dependencies | PASS | No new dependencies (`Database` icon from the installed lucide-react). The `mainName` parameter from the design was dropped as unnecessary. |
| P-18 | Modules build standalone | PASS | developer-cockpit `npm run typecheck` and `npm test` exit 0 (evidence). oms-knowledge-base has no verify commands, and okf-check shows no new errors. |
| P-19 | Documentation follows behaviour | PASS | Updated UC-016, `oms-knowledge-base/tools/developer-cockpit.md`, the cockpit README and the `cockpit.yaml` comment. |

## Independent Review

spec-reviewer verdict: **MET**. It proved all six ACs, found every policy PASS or N/A, and saw no
goal gap that matters. Its findings and how each was handled:

1. **[minor] The README said "`root` first".** The first section is named after the main root's
   folder. Fixed: the README now says "the main knowledge base first".
2. **[minor] The `KbBase.name` comment example uses `knowledge-base`, not `oms-knowledge-base`.**
   Rejected. The cockpit must carry no project-specific names
   (`test/main/noProjectSpecifics.test.ts`, SPEC-0076 AC-6), and that test failed the first verify
   round on exactly that example. `knowledge-base` is the cockpit's default root name.
3. **[minor] T-1/T-2 text still mentioned the dropped `mainName`/`kbRootName`.** Fixed: the task
   lines are reworded, and the Notes keep the history.
4. **[minor] verification.md was unfilled.** It was in progress during the review; this document
   resolves it.
5. **[minor] No test for an additional root folder that exists but has no documents.** Fixed: added
   `KbService.test.ts` › "an additional root without documents is available but empty (SPEC-0083
   review)". It shows the section as available with no folders, and it passes.
6. **[note] `specs/config.json` gains the `developer-cockpit` module, which SPEC-0084 to SPEC-0086
   share.** Agreed. Commit it with this ticket, since every cockpit ticket needs it. See
   Follow-ups.

## Automated Evidence

`evidence/last-run.json`, ran 2026-12-01T07:28:05Z after the review fixes, result **pass**:
- Modules: developer-cockpit, oms-knowledge-base.
- Policy check (changes since main, merge-base e8f56ea2): no errors, no warnings.
- `npm run typecheck`: exit 0 (evidence/developer-cockpit-1.log).
- `npm test`: exit 0. 120 files passed (1 skipped); 745 tests passed, 16 skipped
  (evidence/developer-cockpit-2.log).

The first verify round failed on `noProjectSpecifics.test.ts`: a doc comment in
`src/shared/types/kb.ts` named the OMS bundle. The comment was made project-neutral and the re-run
passed.

## Follow-ups

- ADR-006 (`architecture/decisions/ADR-006-local-kubernetes-platform.md`) cites
  `repo:specs/changes/SPEC-0078-…/spike/{timings.md,k3d-stats.txt}`. Those files moved to
  `specs/archive/` in `e8f56ea`, so okf-check reports 2 `OMS-SRC` errors. These predate this
  ticket. Fixing them means pointing the sources at the archive path.
- Commit `specs/config.json` (the `developer-cockpit` module entry) together with this ticket.
  SPEC-0084 to SPEC-0086 rely on it.
- The policy check (`spec check`) only sees the oms repository's diff. The cockpit code lives in
  `../developer-cockpit`, so its review here was manual. SPEC-0086 (tickets for several
  repositories) should cover this.

## Verdict

Verdict: GOAL MET
