# Tasks — SPEC-0207: Give Mission Control a logo and better docs

> **Stage 3 of 3 — the executable plan.** The implement stage works top to bottom and ticks each
> box only when its `verify:` check passes.

## Tasks

- [x] **T-1** Add the logo, the favicon and the banner, with the tests that compare their drawings (AC-2, AC-6)
  - files: tools/docs-check/test/repo.test.mjs, mission-control/docs/images/{banner,logo-dark,logo-light}.svg, mission-control/public/favicon.svg, mission-control/src/ui/components/MissionControlLogo.tsx
  - verify: `node --test --test-name-pattern "Mission Control (logo|brand)" tools/docs-check/test/repo.test.mjs` passes
- [x] **T-2** Define oms-ui's tokens as the theme and use only them in every view and chart (AC-7, AC-8)
  - files: mission-control/test/repo/theme.test.ts, mission-control/src/ui/index.css, mission-control/src/ui/components/*.tsx, mission-control/src/ui/views/*.tsx
  - verify: `cd mission-control && npx vitest run test/repo/theme.test.ts -t "token|colour|rule|readable"` passes
- [x] **T-3** Show the logo in oms-ui's header and tab bar, and the favicon in the browser tab (AC-5)
  - files: mission-control/test/ui/App.test.tsx, mission-control/src/ui/App.tsx, mission-control/index.html
  - verify: `cd mission-control && npx vitest run test/ui/App.test.tsx test/repo/theme.test.ts` passes
- [x] **T-4** Check that the views behave as before (AC-9)
  - files: mission-control/test/ui/*.test.tsx (additions only)
  - verify: `cd mission-control && npm run typecheck && npx vitest run test/ui test/repo` passes
- [x] **T-5** Draw the three illustrations (AC-2)
  - files: mission-control/docs/images/{mission-control-architecture,load-run-timeline,scenario-suite}.svg
  - verify: `node --test --test-name-pattern "Mission Control images" tools/docs-check/test/repo.test.mjs` passes, and a rendering of each, looked at, has no text that is cut off or overlaps
- [x] **T-6** Write the README with a section for each feature, and the line in the root README (AC-1, AC-3)
  - files: mission-control/test/repo/docs.test.ts, tools/docs-check/test/repo.test.mjs, mission-control/README.md, README.md
  - verify: `cd mission-control && npx vitest run test/repo/docs.test.ts -t README` and `node --test --test-name-pattern "Mission Control README" tools/docs-check/test/repo.test.mjs` pass
- [x] **T-7** Update the knowledge base: Mission Control, design system, testing, log (AC-4)
  - files: oms-knowledge-base/tools/mission-control.md, oms-knowledge-base/ui/design-system.md, oms-knowledge-base/delivery/testing.md, oms-knowledge-base/log.md
  - verify: `cd mission-control && npx vitest run test/repo/docs.test.ts`, okf-check, check-kb-refs, docs-check and its tests pass
- [x] **T-8** Run the policy check
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

- The prototype in the scratchpad is the starting point for T-1 to T-3; each test is written and seen failing first.
- `log.md` is also changed by SPEC-0203 in the same checkout. Only this ticket's paragraph is committed.
