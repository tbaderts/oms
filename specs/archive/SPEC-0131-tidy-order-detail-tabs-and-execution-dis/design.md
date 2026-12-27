# Design — SPEC-0131: Tidy order detail tabs and execution display

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **Order detail modal** (`oms-ui/frontend/src/components/DetailModal.tsx`): for an order it
  renders a tablist (`role="tablist"`, "Order views") from three calls,
  `tab('details', 'Details')`, `tab('history', 'History')`, `tab('executions', 'Executions')`
  (lines ~79–83), and three tabpanels in the same order. `view` starts at `'details'`; the History
  and Executions panels mount on first selection (`historyShown`, `executionsShown`). Arrow-key
  navigation, if any, follows the DOM order of the tabs.
- **Executions tab** (`components/OrderExecutions.tsx`, SPEC-0125, live since SPEC-0128):
  - `ORDER_EXECUTION_COLUMNS`: Exec ID, Order ID, Exec Type, Last Qty, Last Px, Cum Qty,
    Leaves Qty, Avg Px, Last Mkt, Transact Time. No symbol.
  - `byTransactTime` compares `transactTime` strings ascending; `upsert` sorts with it when a
    streamed fill is new. The load merges streamed fills into `result.content` with `upsert`.
  - The caption reads "Executions, oldest first".
  - `OMSApiService.getOrderExecutions(order)` asks `getExecutions([filter], { field:
    'transactTime', direction: 'asc' }, 0, ORDER_EXECUTIONS_LIMIT)` (500), so the query API sends
    the oldest 500.
- **Executions blotter** (`Blotter.tsx` REST, `StreamingBlotter.tsx` live): columns come from
  `ColumnConfigService.getColumnConfig(domainObject, visibleColumns)`, which falls back to the
  metamodel's `defaultColumns`. oms-core serves them (`MetamodelService.EXECUTION_DEFAULT_COLUMNS` =
  execId, orderId, **symbol**, execType, lastQty, lastPx, lastMkt, cumQty, leavesQty, avgPx,
  transactTime; `MetamodelServiceTest` pins it). The REST rows (`ExecutionDto` of the query API)
  and the streamed rows (oms-streaming-service `ExecutionDto`, from `Execution.avsc`'s `symbol`)
  both carry `symbol`. Existing blotter tests stub `MetamodelService` and `ColumnConfigService`, so
  nothing in oms-ui proves the symbol column appears with oms-core's defaults.

## Approach

1. **Tab order.** Reorder the three `tab(...)` calls and the three tabpanels in `DetailModal.tsx`
   to Details, Executions, History. No state change: `view` still starts at `'details'`.
2. **Newest first.**
   - `byTransactTime` becomes descending: `String(b.transactTime ?? '').localeCompare(String(a.transactTime ?? ''))`,
     renamed `newestFirst`. `upsert` and the load's merge already use it, so a streamed fill lands
     at its place (first if latest) and the loaded page is re-sorted by it after the merge.
   - The load sorts `result.content` with `newestFirst` too, so the order does not depend on the
     server's order (and on equal-time tie handling).
   - `getOrderExecutions` asks for `{ field: 'transactTime', direction: 'desc' }`, so with more
     than 500 fills the newest 500 are loaded.
   - The caption becomes "Executions, newest first"; the component's doc comment says so.
3. **Symbol column in the tab.** Add `{ field: 'symbol', headerName: 'Symbol' }` to
   `ORDER_EXECUTION_COLUMNS` right after `idColumn('orderId', 'Order ID')`, plain text like
   Last Mkt.
4. **Executions blotter symbol.** No production change. A new test,
   `components/ExecutionBlotterSymbol.test.tsx`, renders `Blotter` and `StreamingBlotter` for
   `Execution` with the **real** `ColumnConfigService`, over a `MetamodelService` stub that returns
   oms-core's execution metamodel shape (fields incl. `symbol`, `defaultColumns` equal to
   `EXECUTION_DEFAULT_COLUMNS`), and asserts that the grid gets a `symbol` column and a row with
   `symbol: 'AAPL'` from the REST page and from the stream. The copy of the default columns is
   labelled as mirroring oms-core's list, as `ExecutionMessageMapperTest` already does in
   oms-streaming-service.

```mermaid
flowchart LR
  Q[query API /executions/search sort=transactTime,DESC] --> L[load]
  S[live stream fill] --> U[upsert newestFirst]
  L --> M[merge streamed + sort newestFirst] --> G[grid rows: newest on top]
  U --> G
```

## Contract Changes

None — the query API's executions search already accepts `sort=transactTime,DESC` and returns
`symbol`; the streamed execution already carries `symbol`.

## Data & Persistence

None — UI only.

## Events & Messaging

None — no events or messages change.

## Domain, State & Orchestration

None — presentation only; no state transitions, validation or errors change.

## Alternatives & Decisions

- **Sort direction comes from the query and the client** — chosen: ask the API for DESC and sort in
  the client. Alternative: keep ASC and reverse in the client; rejected, because with more than 500
  fills the newest would not be loaded at all.
- **AG Grid `initialSort` on Transact Time** — rejected for the tab: the rows are kept in order by
  `upsert` already, and a header sort state would also change how a header click toggles. The
  executions blotter keeps its own `initialSort` (SPEC-0059).
- **Symbol column position** — after Order ID, as in the blotter's default columns, so the two read
  alike.
- **Blotter symbol: test only** — oms-core already defines it in the default columns. Forcing Symbol
  into saved user layouts was rejected in the proposal (user choice).

## Risks & Mitigations

- Existing tests assert the oldest-first order, the ASC sort and the tab order
  (`OrderExecutions.test.tsx`, `OMSApiService.test.ts`, `DetailModal*.test.tsx`): they are updated
  together with the change, test first.
- `transactTime` strings are ISO-8601 UTC from both the API and the stream, so string comparison
  orders them; unchanged from today.

## Test Strategy

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit (component) | `DetailModal.test.tsx` › "an order's tabs are Details, Executions, History, with Details selected" | Tab names in DOM order; Details has `aria-selected="true"`. |
| AC-2 | unit (component + service) | `OrderExecutions.test.tsx` › "shows the executions newest first, formatted like the blotters"; `OMSApiService.test.ts` › getOrderExecutions | Rows loaded as t1,t2,t3 (out of order from the API too) reach the grid as t3,t2,t1; the request carries `sort: 'transactTime,DESC'`. |
| AC-3 | unit (component) | `OrderExecutions.test.tsx` › "a streamed fill takes its place, newest on top" | A later fill becomes row 0; a fill between t1 and t3 lands between them. |
| AC-4 | unit (component) | `OrderExecutions.test.tsx` › "has a Symbol column after Order ID showing the fill's symbol" | Column fields order has `symbol` right after `orderId`; the row's `symbol` is `AAPL` and the column has no formatter that changes it. |
| AC-5 | unit (component) | `ExecutionBlotterSymbol.test.tsx` › "the REST executions blotter shows the symbol" and › "the live executions blotter shows the symbol" | With oms-core's default columns and the real `ColumnConfigService`, `columnDefs` include `symbol`, and the row data has `symbol: 'AAPL'`. |
| AC-6 | suite | `spec verify` (oms-ui: `npm test`, `npm run lint`, Gradle `check`) | All pass. |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | no contract change |
| P-02 | Specification before code, generated models only | n/a | no API or model change |
| P-03 | Never edit generated code | comply | nothing generated is touched |
| P-04 | Contracts evolve compatibly | n/a | no contract change; the query API's existing sort is used |
| P-05 | Every state change is recorded in the event log | n/a | UI presentation only |
| P-06 | Kafka only through the transactional outbox | n/a | no messaging |
| P-07 | Schema changes through new Liquibase changesets | n/a | no schema |
| P-08 | Concurrency and idempotency are explicit | n/a | no writes |
| P-09 | Commands and queries stay separate | n/a | read-only UI change |
| P-10 | State transitions go through the state machine and task pipeline | n/a | no transitions |
| P-11 | Layering and conventions | comply | components keep using `OMSApiService` and the existing column helpers |
| P-12 | Jackson 3 only | n/a | no Java change |
| P-13 | Errors and validation follow the framework specs | n/a | no error handling change |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | each AC has a test written red first (Test Strategy) |
| P-15 | Observability | n/a | no new flow |
| P-16 | Security | n/a | no new data or access; symbol is already returned to the same reader |
| P-17 | Simplicity and dependencies | comply | no new dependency; a comparator flip, a column and a tab reorder |
| P-18 | Modules build standalone | comply | oms-ui only |
| P-19 | Documentation follows behaviour | comply | `ui/admin-ui.md` updated (below) |

## Knowledge Base Updates

- `oms-knowledge-base/ui/admin-ui.md`: the order detail modal's tabs (Details, Executions,
  History); the Executions tab lists fills newest first, the query sort is `transactTime,DESC`, and
  the columns include Symbol after Order ID.
