# Design — SPEC-0171: Keep the whole filter when saving it

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **One saved state per domain object.** `services/BlotterStateService.ts` keeps a `BlotterStateSnapshot` (`types/types.ts`) in
  memory and in local storage under `oms.blotter.state.<Object>`. `Blotter.tsx` (History) and `StreamingBlotter.tsx` (Live)
  share it (SPEC-0056).
- **The filter in it is a map.** `services/filterUtils.ts#convertFiltersToState` writes `{ "<field><operation>": value }`. So
  `value2` is not written, two conditions with the same key overwrite each other, and the order is that of the keys.
- **Both blotters compare in that form** (`sameSavedFilters`) when they are shown again, so they cannot see what it leaves out.
- **`FilterBuilder.tsx`** numbers a new rule by the length of the list (`rule-${rules.length}`). After removing the second of
  three rules, the next one gets the id of the third. It passes the stored instant of a date rule straight to a `datetime-local`
  input, which shows nothing for it. `DateTimeService.instantToLocalInput` exists for that and is not used.
- A Today rule is saved as the operator and resolved when the filter is sent (`services/dateFilter.ts`, SPEC-0132). That stays.

Read: `ui/admin-ui.md` (Filter Builder, State Persistence, Shared saved state), FR-031, SPEC-0170's design (what a condition
means, one-sided ranges).

## Approach

The blotters work with the list of conditions only; how it is stored becomes the concern of `BlotterStateService`.

1. **`types/types.ts`**: `BlotterStateSnapshot.filters` becomes `FilterCondition[]`.
2. **`services/savedBlotterState.ts`** (new, pure functions) translates between the snapshot and the stored JSON:
   - `toStored(state)` returns `{ ...state, filters: {}, filterRules: state.filters }`, each rule reduced to `field`, `operation`,
     `value` and, when given, `value2`.
   - `fromStored(raw: unknown): BlotterStateSnapshot | null` reads both forms and never throws:

     | Stored | Filter that is loaded |
     |---|---|
     | `filterRules` is a list and every entry has a text `field` and a text `operation` | the list, as it is |
     | `filterRules` is anything else, or one entry is damaged | none |
     | no `filterRules`, `filters` is a plain object (the old form) | one condition per key, split as today; one without a value is left out |
     | neither can be read | none |

     The other parts are read each on their own: `visibleColumns` when it is a list of texts, else empty; `sortModel` when it
     is a list, else empty; `pageSize` and `currentPage` when they are numbers, else 0. Something that is not an object gives `null`.
3. **`services/BlotterStateService.ts`** calls the two functions in `writeStoredState` and `readStoredState`. The copy in memory
   holds the list itself, so switching between Live and History loses nothing either.
4. **`services/filterUtils.ts`**: `convertFiltersToState`, `convertFiltersFromState` and `sameSavedFilters` go. In their place
   `sameFilters(a, b)` compares two lists rule by rule, in order, by field, operation, value and value2, where an upper bound
   that is not given equals an empty one. `hasValue` stays.
5. **`Blotter.tsx` and `StreamingBlotter.tsx`**: save `filters`, restore `savedState.filters`, compare with `sameFilters`. When
   History takes over a changed filter it goes to page 1, in the same update, so it loads once.
6. **`FilterBuilder.tsx`**:
   - Rule ids come from a counter in a ref that only goes up, also after Clear All.
   - A date rule is opened with `instantToLocalInput` for both bounds. The rule remembers the instant it was opened with
     (`FilterRule.opened?: { value?: string; value2?: string }`). On Apply, a bound whose input still shows the same local time
     keeps that instant; any other goes through `localInputToInstant` as today.

```mermaid
graph LR
  L[Live blotter] -- "FilterCondition[]" --> S[BlotterStateService]
  H[History blotter] -- "FilterCondition[]" --> S
  S -- toStored / fromStored --> B[(local storage)]
```

## Contract Changes

None — the saved state never leaves the browser, and the requests are the ones SPEC-0170 defined.

## Data & Persistence

No database change. The stored JSON, before and after:

```json
{ "filters": { "price__between": "30" }, "visibleColumns": ["orderId"], "sortModel": [], "pageSize": 100, "currentPage": 1 }
```

```json
{ "filters": {}, "filterRules": [ { "field": "price", "operation": "__between", "value": "30", "value2": "50" } ],
  "visibleColumns": ["orderId"], "sortModel": [], "pageSize": 100, "currentPage": 1 }
```

The old form is read, never written; the first save replaces it. An older oms-ui reads `filters: {}`, so it opens without a filter
and keeps the columns, and what it saves is the old form again.

## Events & Messaging

None — oms-ui only.

## Domain, State & Orchestration

None on the server. In the UI an unreadable saved filter is dropped without an error message: the toolbar then counts no filter, which
is what is applied.

## Alternatives & Decisions

- **D1 — The list goes under a new name, `filterRules`, next to an empty `filters`.** Putting the list under `filters` is shorter,
  but an older oms-ui would turn it into conditions on fields called `0` and `1`; leaving `filters` out makes its History blotter
  fail while loading. Rejected: a version number, which says no more than the presence of `filterRules`.
- **D2 — Reading and writing the form belongs to the state service.** Keeping the conversion in both blotters, as today, is what let
  the comparison use the form that loses details.
- **D3 — One damaged rule drops the whole filter.** Loading the rest would show rows that the user had filtered out, while the
  toolbar still counts a filter.
- **D4 — A rule moved to another place counts as a change.** The other blotter then loads once more than strictly needed. In
  return it shows the rules in the same order.
- **D5 — An old condition without a value is left out.** Such an entry is an upper-only range saved by SPEC-0170's version before
  this ticket. It would filter nothing and be counted. Only its bound could help, and that was not saved.
- **D6 — An unchanged date keeps its instant** instead of being converted back. In the hour that occurs twice in autumn, the local
  time alone does not say which of the two is meant.
- **D7 — History goes to page 1 when it takes over a changed filter**, as it does when the filter is applied there. Page 5 of the
  old result may not exist in the new one.
- No new dependency and no build change.

## Risks & Mitigations

- **A trader's saved filter is misread after the update.** The old form is covered by tests with stored text written out in the test,
  not produced by the code.
- **A local time that does not exist** (the hour skipped in spring) is moved forward by the browser on Apply, as today. Reopened,
  the rule shows the time that is applied, not the one typed.
- **Two tabs of the same browser** still overwrite each other's state, as today: the last one to save wins.

## Test Strategy

All Vitest, in `oms-ui/frontend/src`. The date tests set `process.env.TZ` to `Europe/Zurich` for their file. The two blotter tests use the
real `BlotterStateService` with jsdom's local storage instead of the mock the existing tests use.

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit | `services/savedBlotterState.test.ts` "every rule comes back as it was saved" | every operator, both one-sided ranges, both bounds, Today; order and values equal after a trip through text |
| AC-1 | component | `components/savedFilters.test.tsx` "a reload sends the same query from both blotters" | apply, new service instance, mount: the same request parameters in History and the same stream filter in Live |
| AC-2 | unit, component | `savedBlotterState.test.ts` "two rules on one field and operator are both kept"; `savedFilters.test.tsx` "both rules are sent after a reload" | both rules, in order |
| AC-3 | unit | `services/filterUtils.test.ts` "sees a changed upper bound", "an absent and an empty upper bound are the same" | the comparison |
| AC-3 | component | `savedFilters.test.tsx` "a changed upper bound reaches the other blotter once" | one more load or subscription after the change, on page 1; none when shown again without a change; both directions |
| AC-4 | unit | `savedBlotterState.test.ts` "reads the old form", "an old range keeps its lower bound"; `BlotterStateService.test.ts` "the next save writes the new form" | each old condition; the stored text afterwards |
| AC-5 | unit, component | `savedBlotterState.test.ts` "damaged state" (one case per row of the table and per part); `savedFilters.test.tsx` "opens without a filter and keeps the columns" | no exception, no error shown |
| AC-6 | component | `components/FilterBuilder.test.tsx` "a rule added after a removal is independent" | only the new rule changes |
| AC-7 | component | `FilterBuilder.test.tsx` "a reopened date rule shows its local time", "applied without a change it is the same filter" | both bounds; 2026-10-25T01:30:00Z, the second 02:30 of that night, stays that instant |

Existing tests that name the map (`filterUtils.test.ts`, `BlotterStateService.test.ts`, the mocks in `Blotter.test.tsx` and
`StreamingBlotter.test.tsx`) change to the list. The Today test of SPEC-0132 keeps its assertion: saved as the operator, not as instants.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract |
| P-02 | Specification before code, generated models only | n/a | No contract or model |
| P-03 | Never edit generated code | n/a | No generated file is touched |
| P-04 | Contracts evolve compatibly | n/a | No API; the stored form stays readable in both directions (D1) |
| P-05 | Every state change is recorded in the event log | n/a | No order state |
| P-06 | Kafka only through the transactional outbox | n/a | No messaging |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | n/a | Browser state; two tabs behave as before |
| P-09 | Commands and queries stay separate | n/a | No command or query changes |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No transition |
| P-11 | Layering and conventions | comply | Storage in the service, pure functions beside it, components without knowledge of the form |
| P-12 | Jackson 3 only | n/a | No Java |
| P-13 | Errors and validation follow the framework specs | n/a | No server error; damaged state is handled as AC-5 says |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | See Test Strategy; each test is written first |
| P-15 | Observability | n/a | Nothing on the server |
| P-16 | Security | comply | Stored values are checked for their type and shown as text, as before; nothing new is stored |
| P-17 | Simplicity and dependencies | comply | No library, no build change; two conversions fewer in the blotters |
| P-18 | Modules build standalone | comply | oms-ui only |
| P-19 | Documentation follows behaviour | comply | See Knowledge Base Updates |

## Knowledge Base Updates

- `ui/admin-ui.md`: Filter Builder (independent rules, reopened dates, two rules on one field), "Shared saved state", the saved form in
  "State Persistence Flow" and in the filter sequence diagram, and what Today looks like in it.
- `capabilities/functional-requirements/FR-031-live-blotter.md`: the whole filter is kept, in both blotters.
- `log.md`: one entry.
