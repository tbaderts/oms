# Tasks — SPEC-0132: Replace ag-grid column filters with stream filters

> **Stage 3 of 3 — the executable plan.** The implement stage works top to bottom and ticks each
> box only when its `verify:` check passes. Keep tasks small (one focused change, about one
> red→green cycle) and in dependency order.

All paths are under `oms-ui/frontend/src/` unless stated otherwise. Tests run from
`oms-ui/frontend` with `npx vitest run <file>`.

## Tasks

- [x] **T-1** Write the failing `dateFilter.test.ts` (todayBounds, resolveRelativeFilters, the DST day under Europe/Zurich). Replace dateFilter.ts's AG Grid parts with `TODAY_OPERATION`, `TODAY_VALUE`, `todayBounds` and `resolveRelativeFilters`. Delete `dateFilter.test.tsx` (AC-5)
  - files: services/dateFilter.ts, services/dateFilter.test.ts, services/dateFilter.test.tsx
  - verify: `npx vitest run src/services/dateFilter.test.ts` passes
- [x] **T-2** Write the failing OMSApiService tests ("getOrders sends a Today filter as the local day's bounds", "a restored Today filter means the day it is sent"), then resolve relative filters in `buildQueryParams` (AC-5, AC-6)
  - files: services/OMSApiService.ts, services/OMSApiService.test.ts
  - verify: `npx vitest run src/services/OMSApiService.test.ts` passes
- [x] **T-3** Write the failing RSocketStreamingService test "convertToStreamFilter sends Today as GTE and LT", then resolve relative filters in `convertToStreamFilter` (AC-5, AC-3)
  - files: services/RSocketStreamingService.ts, services/RSocketStreamingService.test.ts
  - verify: `npx vitest run src/services/RSocketStreamingService.test.ts` passes
- [x] **T-4** Add the filterUtils test "a Today filter is saved as the operator, not instants" (AC-6)
  - files: services/filterUtils.test.ts
  - verify: `npx vitest run src/services/filterUtils.test.ts` passes
- [x] **T-5** Write the failing FilterBuilder tests ("offers Today only for date fields", "a Today rule has no value input and counts as active", "reopens a Today filter as the Today operator"), then add the Today operator to FilterBuilder (AC-4, AC-7)
  - files: components/FilterBuilder.tsx, components/FilterBuilder.test.tsx
  - verify: `npx vitest run src/components/FilterBuilder.test.tsx` passes
- [x] **T-6** Write the failing ColumnConfigService test "no blotter column has a filter (SPEC-0132)" and remove the SPEC-0060 filter tests. Then set `filter: false` in createColumnDef and drop `getFilterType`, the date `filterParams` and the boolean `filterValueGetter` (AC-1)
  - files: services/ColumnConfigService.ts, services/ColumnConfigService.test.ts
  - verify: `npx vitest run src/services/ColumnConfigService.test.ts` passes
- [x] **T-7** Write the failing `gridOptions.test.ts`, "blotter defaults enable no filter". Then set `filter: false` in HISTORY_DEFAULT_COL_DEF, add FILLS_DEFAULT_COL_DEF (`filter: true`) and use it in OrderExecutions (AC-1)
  - files: theme/gridOptions.ts, theme/gridOptions.test.ts, components/OrderExecutions.tsx
  - verify: `npx vitest run src/theme/gridOptions.test.ts src/components/OrderExecutions.test.tsx` passes
- [x] **T-8** Update gridModules.test.tsx and gridModules.ts (AC-1, AC-2):
  - The blotter scenarios assert that no header filter button is rendered, that `isAnyFilterPresent()` is false after `setFilterModel`, and that every streamed row is shown (live). Sort is still applied.
  - The Fills scenario uses FILLS_DEFAULT_COL_DEF, and "every listed module is needed" also runs it.
  - Keep DateFilterModule (the Fills grid needs it; see the design change).
  - files: theme/gridModules.ts, theme/gridModules.test.tsx
  - verify: `npx vitest run src/theme/gridModules.test.tsx` passes
- [x] **T-9** Write the failing Blotter tests ("passes no onFilterChanged to the grid", "sends Filter Builder filters to the order search (SPEC-0132)", "counts a saved Today filter as one filter") and remove "Blotter header filters". Then remove `onFilterChanged` from Blotter (AC-1, AC-3, AC-7)
  - files: components/Blotter.tsx, components/Blotter.test.tsx
  - verify: `npx vitest run src/components/Blotter.test.tsx` passes
- [x] **T-10** Add the StreamingBlotter test "subscribes with the Filter Builder's filters (SPEC-0132)" (AC-3)
  - files: components/StreamingBlotter.test.tsx
  - verify: `npx vitest run src/components/StreamingBlotter.test.tsx` passes
- [x] **T-11** Run the whole oms-ui frontend suite, lint and type check, and fix any other test that relied on the column filters (AC-1, AC-2, AC-3)
  - files: oms-ui/frontend/src/**
  - verify: `npm test -- --run`, `npm run lint` and `npx tsc --noEmit` in oms-ui/frontend pass
- [x] **T-12** Update `oms-knowledge-base/ui/admin-ui.md`: Dynamic Filtering, Filter Builder (Today), the Blotter component (no `onFilterChanged`) and the Fills grid filters. Run the KB checker
  - files: oms-knowledge-base/ui/admin-ui.md, oms-knowledge-base/ui/design-system.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0 and admin-ui.md no longer describes blotter column filters
- [x] **T-13** Run spec verify
  - files: specs/changes/SPEC-0132-replace-ag-grid-column-filters-with-stre/verification.md
  - verify: `node specs/tools/spec.mjs verify SPEC-0132` exits 0

## Notes

- T-1 to T-4 are pure service changes. Each can be tested on its own before the UI changes.
- T-6 to T-8 must finish before T-11, because the full suite shows any other test that relied on
  column filters.
