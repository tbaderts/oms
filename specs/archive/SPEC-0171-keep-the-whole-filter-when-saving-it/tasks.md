# Tasks — SPEC-0171: Keep the whole filter when saving it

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

- [x] **T-1** Translate the blotter state to and from its stored form in pure functions, and read the old form (AC-1, AC-2, AC-4, AC-5)
  - files: oms-ui/frontend/src/services/savedBlotterState.ts, savedBlotterState.test.ts, oms-ui/frontend/src/types/types.ts
  - verify: `npx vitest run src/services/savedBlotterState.test.ts` in oms-ui/frontend passes, seen failing first
- [x] **T-2** Compare two filters rule by rule, upper bounds included, with `sameFilters` (AC-3)
  - files: oms-ui/frontend/src/services/filterUtils.ts, filterUtils.test.ts
  - verify: `npx vitest run src/services/filterUtils.test.ts` passes, seen failing first
- [x] **T-3** Store the new form in `BlotterStateService` and rewrite an old one with the next save (AC-4)
  - files: oms-ui/frontend/src/services/BlotterStateService.ts, BlotterStateService.test.ts
  - verify: `npx vitest run src/services/BlotterStateService.test.ts` passes, seen failing first
- [x] **T-4** Save, restore and compare the list in both blotters, and go to page 1 when History takes over a changed filter (AC-1, AC-2, AC-3, AC-5)
  - files: oms-ui/frontend/src/components/Blotter.tsx, StreamingBlotter.tsx, savedFilters.test.tsx, Blotter.test.tsx, StreamingBlotter.test.tsx, services/filterUtils.ts
  - verify: `npx vitest run src/components/savedFilters.test.tsx src/components/Blotter.test.tsx src/components/StreamingBlotter.test.tsx src/services` passes, the new file seen failing first; `convertFiltersToState`, `convertFiltersFromState` and `sameSavedFilters` are gone
- [x] **T-5** Give each rule of the Filter Builder an id of its own (AC-6)
  - files: oms-ui/frontend/src/components/FilterBuilder.tsx, FilterBuilder.test.tsx
  - verify: `npx vitest run src/components/FilterBuilder.test.tsx` passes, the new test seen failing first
- [x] **T-6** Open date rules in local time and keep the instant of an unchanged one (AC-7)
  - files: oms-ui/frontend/src/components/FilterBuilder.tsx, filterBuilderDates.test.tsx, types/types.ts, oms-ui/frontend/src/services/DateTimeService.ts
  - verify: `npx vitest run src/components/filterBuilderDates.test.tsx src/components/FilterBuilder.test.tsx` passes, the new tests seen failing first
- [x] **T-7** Update the knowledge base
  - files: oms-knowledge-base/ui/admin-ui.md, capabilities/functional-requirements/FR-031-live-blotter.md, log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base`, `npm --prefix tools/okf-check test`, `node tools/okf-check/check-kb-refs.mjs` and `node tools/docs-check/docs-check.mjs --root .` exit 0
- [x] **T-8** Check the whole frontend: all tests, types and lint
  - files: none
  - verify: `npm --prefix oms-ui/frontend test`, `npm --prefix oms-ui/frontend run lint` and `npx tsc --noEmit` in oms-ui/frontend exit 0
- [x] **T-9** Run the policy check
  - files: none
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

- The date tests of AC-7 are in a file of their own, `filterBuilderDates.test.tsx`, not in `FilterBuilder.test.tsx` as the design's table says: the time zone is set for a
  whole file.
- T-4 also covers one case that the design does not name: Live changes the filter while History was left on a later page, and the page is reloaded. Live now saves the
  first page with a changed filter, for the reason given in the design's D7.
- Verify stage, from the code reviews: a saved rule without a usable value and a saved sort entry without a column or direction count as damaged, which is stricter
  than the design's table. The blotters restore the filter, the sort order and the paging also when the saved columns cannot be read; the design says each part is
  read on its own, but the blotters still dropped them all.
- `DateTimeService.instantToLocalInput` pads the year to four digits, or the browser shows an empty input for it.
