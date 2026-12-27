# Tasks — SPEC-0127: Render stacked dialogs through a portal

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

Commands run in `oms-ui/frontend`; `npx vitest run <file>` runs one test file.

- [x] **T-1** Render a nested `DetailModal` next to its parent's overlay: write the failing tests "an execution's detail opened from an order renders outside the order's dialog, in the same view" and "a single detail renders in place", then add `DialogLayerContext` and the portal, make them green (AC-1, AC-5)
  - files: oms-ui/frontend/src/components/DetailModal.tsx, oms-ui/frontend/src/components/DetailModal.test.tsx
  - verify: `npx vitest run src/components/DetailModal.test.tsx` passes
- [x] **T-2** Prove the behaviour is unchanged through the portal: extend "Escape closes the execution detail first, then the order detail" with the focus check, and add "a click on the execution's backdrop closes only it; a click inside closes nothing" and "stacked dialogs in a hidden view stay hidden and ignore Escape" (AC-2, AC-3, AC-4)
  - files: oms-ui/frontend/src/components/DetailModal.test.tsx
  - verify: `npx vitest run src/components/DetailModal.test.tsx` passes
- [x] **T-3** Run the whole oms-ui suite, lint and type check (AC-5, AC-6)
  - verify: `npm test`, `npm run lint` (0 errors) and `npx tsc --noEmit -p tsconfig.json` exit 0
- [x] **T-4** Update `ui/admin-ui.md` (the Executions tab, §7 stacked dialogs) (AC-1)
  - files: oms-knowledge-base/ui/admin-ui.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` (from the repository root) reports 0 errors
- [x] **T-5** Run spec verify
  - verify: `node specs/tools/spec.mjs verify SPEC-0127` exits 0

## Notes

- T-2 pins behaviour that should already hold after T-1, so its tests may pass on the first run.
