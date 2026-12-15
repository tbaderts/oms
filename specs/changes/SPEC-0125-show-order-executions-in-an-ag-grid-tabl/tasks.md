# Tasks — SPEC-0125: Show order executions in an ag-grid table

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

- [x] **T-1** Add `OMSApiService.getOrderExecutions` and `ORDER_EXECUTIONS_LIMIT`: write the failing test "getOrderExecutions filters a child order by orderId and a root order by rootOrderId", implement, make it green (AC-2)
  - files: src/services/OMSApiService.ts, src/services/OMSApiService.test.ts
  - verify: `npx vitest run src/services/OMSApiService.test.ts` passes
- [x] **T-2** Make `useDialog` close only the topmost shown dialog on Escape (module-level stack): write the failing test "only the topmost shown dialog closes on Escape" (a hidden dialog is skipped), implement, make it green (AC-5, AC-9)
  - files: src/hooks/useKeyboard.ts, src/hooks/useKeyboard.test.tsx
  - verify: `npx vitest run src/hooks/useKeyboard.test.tsx` passes
- [x] **T-3** Create `OrderExecutions` with `ORDER_EXECUTION_COLUMNS`, the grid and its formatting: write the failing test "shows the executions in an ag-grid, oldest first, formatted like the blotters", implement, make it green (AC-3)
  - files: src/components/OrderExecutions.tsx, src/components/OrderExecutions.scss, src/components/OrderExecutions.test.tsx
  - verify: `npx vitest run src/components/OrderExecutions.test.tsx` passes
- [x] **T-4** Open the execution detail on a row click or Enter: write the failing test "a click or Enter on a row opens the execution detail over the order", implement, make it green (AC-4)
  - files: src/components/OrderExecutions.tsx, src/components/OrderExecutions.test.tsx
  - verify: `npx vitest run src/components/OrderExecutions.test.tsx` passes
- [x] **T-5** Show the empty, error/Retry and "first 500 of N" states: write the failing tests "an order without executions says so", "a failed load shows the error and Retry reloads" and "says when only the first 500 are shown", implement, make them green (AC-6, AC-7, AC-8)
  - files: src/components/OrderExecutions.tsx, src/components/OrderExecutions.test.tsx
  - verify: `npx vitest run src/components/OrderExecutions.test.tsx` passes
- [x] **T-6** Add the Executions tab to `DetailModal` (lazy mount, `isOrder`): write the failing tests "order details offer Details, History and Executions; executions fetched only when selected", "an execution's details have no tabs", "Escape closes the execution detail first, then the order detail" and "Details still works when executions fail", implement, make them green (AC-1, AC-5, AC-7)
  - files: src/components/DetailModal.tsx, src/components/DetailModal.test.tsx
  - verify: `npx vitest run src/components/DetailModal.test.tsx` passes
- [x] **T-7** Add the order-executions scenario to the grid-modules check, running a real grid with `ORDER_EXECUTION_COLUMNS`, row click and keyboard navigation (AC-3)
  - files: src/theme/gridModules.test.tsx
  - verify: `npx vitest run src/theme/gridModules.test.tsx` passes with no AG Grid error #200
- [x] **T-8** Run the whole oms-ui suite, lint and type check (AC-9)
  - files: none
  - verify: `npm test`, `npm run lint` and `npx tsc --noEmit -p tsconfig.json` all exit 0
- [x] **T-9** Update the knowledge base: `ui/admin-ui.md` §7 and §8, `capabilities/admin-ui.md` (AC-1, AC-4, AC-5)
  - files: oms-knowledge-base/ui/admin-ui.md, oms-knowledge-base/capabilities/admin-ui.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` (from the repository root) reports no errors
- [x] **T-10** Run spec verify
  - verify: `node specs/tools/spec.mjs verify SPEC-0125` exits 0

- [x] **T-11** Reviewer findings: a Refresh button on the loaded Executions tab (proposal: "Retry/Refresh reloads it"), with the test "Refresh reloads the executions"; tighten the AC-3 test (header names, transactTime equals `dateTimeService.formatForDisplay`); KB notes Refresh and that headers sort and filter (AC-3, AC-7)
  - files: oms-ui/frontend/src/components/OrderExecutions.tsx, oms-ui/frontend/src/components/OrderExecutions.test.tsx, oms-knowledge-base/ui/admin-ui.md
  - verify: `npx vitest run src/components/OrderExecutions.test.tsx` passes

## Notes

- The design names `useKeyboard.test.ts`; the existing file is `src/hooks/useKeyboard.test.tsx`, so
  T-2 adds the test there.
- T-6 depends on T-3..T-5 (DetailModal renders `OrderExecutions`); T-7 depends on T-3.
- T-3..T-5: the OrderExecutions tests were written first; their first run failed because the
  component did not exist yet, and they passed once it was written.
- T-8: three existing test files (`App.keepMounted`, `Blotter`, `StreamingBlotter`) mock
  `ColumnConfigService` whole, so importing `ID_COLUMN_WIDTH` from it broke them. The constant moved
  to `services/fieldFormat.ts`, and `ColumnConfigService` re-exports it, so those tests stay
  unchanged (AC-9).
- T-7: the real-grid check clicks a row by its row id. A row the filter removed can still be in the
  DOM while its animation ends.
- T-9: oms-knowledge-base was added to the ticket's modules, so verify covers the KB checks.
- The policy check's R10 warning on `docker-compose.yml` comes from SPEC-0124's uncommitted
  change, not from this ticket.
