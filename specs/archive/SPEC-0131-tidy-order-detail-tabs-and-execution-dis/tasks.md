# Tasks — SPEC-0131: Tidy order detail tabs and execution display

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

- [x] **T-1** Order detail tabs Details, Executions, History, test first (AC-1)
  - files: oms-ui/frontend/src/components/DetailModal.tsx, DetailModal.test.tsx
  - verify: `cd oms-ui/frontend && npx vitest run src/components/DetailModal` passes
- [x] **T-2** Executions tab newest first: query DESC, client sort and live upsert, caption, test first (AC-2, AC-3)
  - files: oms-ui/frontend/src/components/OrderExecutions.tsx (+test), services/OMSApiService.ts (+test)
  - verify: `cd oms-ui/frontend && npx vitest run src/components/OrderExecutions.test.tsx src/services/OMSApiService.test.ts` passes
- [x] **T-3** Symbol column after Order ID in the Executions tab, test first (AC-4)
  - files: oms-ui/frontend/src/components/OrderExecutions.tsx (+test)
  - verify: `cd oms-ui/frontend && npx vitest run src/components/OrderExecutions.test.tsx src/theme/gridModules.test.tsx` passes
- [x] **T-4** Pin the executions blotter's Symbol column in REST and live mode (AC-5)
  - files: oms-ui/frontend/src/components/ExecutionBlotterSymbol.test.tsx (new)
  - verify: `cd oms-ui/frontend && npx vitest run src/components/ExecutionBlotterSymbol.test.tsx` passes
- [x] **T-5** Update the knowledge base
  - files: oms-knowledge-base/ui/admin-ui.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports 0 errors
- [x] **T-6** Run spec verify (AC-6)
  - files: (none)
  - verify: `node specs/tools/spec.mjs verify SPEC-0131` exits 0

## Notes

None.
