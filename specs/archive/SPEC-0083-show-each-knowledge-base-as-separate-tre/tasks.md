# Tasks — SPEC-0083: Show each knowledge base as separate tree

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

- [x] **T-1** Add the `KbBase` type and `KbService.getBases()`, test first: write the three new KbService tests (grouped tree, missing root, single base), see them fail, then implement availability tracking in `scan()` and `getBases()` (main base named after its folder) (AC-1, AC-2, AC-4, AC-5, AC-6)
  - files: ../developer-cockpit/src/shared/types/kb.ts, ../developer-cockpit/src/main/services/KbService.ts, ../developer-cockpit/test/main/KbService.test.ts
  - verify: `cd ../developer-cockpit && npx vitest run test/main/KbService.test.ts` passes, including the three SPEC-0083 tests and every existing one
- [x] **T-2** Expose `kb:getBases` over IPC, test first: write "kb:getBases returns the grouped tree (SPEC-0083)" in kb.ipc.test.ts, then add the handler, the preload binding and the `getBases` type in ipc.ts (AC-1, AC-4)
  - files: ../developer-cockpit/src/main/ipc/kb.ipc.ts, ../developer-cockpit/src/main/preload.ts, ../developer-cockpit/src/shared/types/ipc.ts, ../developer-cockpit/test/main/kb.ipc.test.ts
  - verify: `cd ../developer-cockpit && npx vitest run test/main/kb.ipc.test.ts` passes
- [x] **T-3** Load `bases` in the knowledge base store and pass them from `KnowledgeBaseView` to `KbTree` (prop only, no rendering change yet) (AC-1)
  - files: ../developer-cockpit/src/renderer/stores/knowledgeBase.ts, ../developer-cockpit/src/renderer/views/knowledge-base/KnowledgeBaseView.tsx, ../developer-cockpit/src/renderer/views/knowledge-base/KbTree.tsx
  - verify: `cd ../developer-cockpit && npm run typecheck` exits 0
- [x] **T-4** Render one section per knowledge base in the Folders tree, test first: write the five SPEC-0083 KbTree tests (sections, open additional-base document, collapse independently, unavailable, single base), see them fail, then add `BaseSection` and `UnavailableBase` to KbTree (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6)
  - files: ../developer-cockpit/src/renderer/views/knowledge-base/KbTree.tsx, ../developer-cockpit/test/renderer/KbTree.test.tsx
  - verify: `cd ../developer-cockpit && npx vitest run test/renderer/KbTree.test.tsx` passes, including the existing folder/type tests
- [x] **T-5** Update the docs: UC-016 (cockpit folder tree has one section per knowledge repository), tools/developer-cockpit.md (Knowledge Base section), the cockpit README `additionalRoots` bullet, and the comment above `additionalRoots` in oms cockpit.yaml
  - files: oms-knowledge-base/capabilities/use-cases/UC-016-browse-knowledge.md, oms-knowledge-base/tools/developer-cockpit.md, ../developer-cockpit/README.md, cockpit.yaml
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports no errors other than the two pre-existing ADR-006 `OMS-SRC` errors (see Notes), and none for UC-016 or tools/developer-cockpit.md; `grep -n "top-level folder named after" ../developer-cockpit/README.md` finds nothing
- [x] **T-6** Run spec verify
  - verify: `node specs/tools/spec.mjs verify SPEC-0083` exits 0

## Notes

- All code lives in the sibling repository `../developer-cockpit`. Its changes are committed there,
  separately from the oms commit for the ticket documents, cockpit.yaml and UC-016.
- T-3 does not change behaviour on its own. It is split from T-4 so the store/IPC wiring
  typechecks before the rendering tests are written.
- During T-1/T-2 the `mainName` constructor parameter and the `kbRootName` naming in the IPC handler
  were dropped: the main base is named after the resolved root folder (see design.md →
  Alternatives & Decisions, "Changed during implementation"). T-1 therefore has three new tests,
  not four.
- T-5 widened: `oms-knowledge-base/tools/developer-cockpit.md` also describes the Knowledge Base
  folder tree, so it was updated too (P-19). The T-5 verify was reworded because okf-check reports
  2 errors that predate this ticket: ADR-006 cites `repo:specs/changes/SPEC-0078-…/spike/*`, which
  `e8f56ea` moved to `specs/archive/`. The errors were the same before and after this change. They
  are a follow-up, not part of this ticket.
