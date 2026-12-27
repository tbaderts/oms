# Design — SPEC-0125: Show order executions in an ag-grid table

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

Paths below are relative to `oms-ui/frontend/src/`.

**The order detail today.** It is `components/DetailModal.tsx`, opened by `Blotter.tsx` (History)
and `StreamingBlotter.tsx` (Live). A double click on a row, or Enter on a focused row
(`onRowDoubleClicked`, `onCellKeyDown`), opens it as `<DetailModal data title domainObject onClose>`.

**Tabs.** For an order (`domainObject === 'Order'` with an `orderId`), the modal renders a tab list,
**Details** and **History** (SPEC-0074):
- each tab's panel is a `role="tabpanel"`, hidden with `hidden` when not selected;
- History mounts `OrderHistory` only on first selection (`historyShown`), and keeps it mounted
  afterwards.

An execution's modal has no tabs.

**History as a pattern.** `components/OrderHistory.tsx` is the closest example of a lazily loaded
tab:
- a `Load` state: `loading`, `error` with a message, or `loaded`;
- a fetch through `OMSApiService.getInstance()`;
- an error shown with a **Retry** button.

**Keyboard.** `hooks/useKeyboard.ts#useDialog(onClose)` gives each dialog:
- focus on open, and focus restored on close;
- a `keydown` listener on `document` that calls `onClose` on Escape whenever the dialog is shown
  (`isShown`, which means not inside `[hidden]`).

Two stacked dialogs therefore both close on one Escape. This must change for AC-5.

**Grids.**
- The blotters use `AgGridReact` with `omsGridTheme` (`theme/agGridTheme.ts`) and the modules
  registered by `theme/agGridModules.ts`.
- Column formatting comes from `services/fieldFormat.ts`, through
  `services/ColumnConfigService.ts`, which is metamodel-driven:
  - `formatNumber` for quantities and `formatPrice` for `*Px`;
  - `execTypeLabel` with `EnumCellRenderer` for execType;
  - `IdCell` for ids, at least `ID_COLUMN_WIDTH` wide;
  - `dateTimeService.formatForDisplay` for dates.
- `theme/gridModules.test.tsx` runs real grids with each grid's column definitions, to prove every
  AG Grid module they need is registered (SPEC-0060).

**Data.** `services/OMSApiService.ts#getExecutions(filters, sort, page, size)` calls
`GET /api/query/executions/search`. Filters become query parameters through `buildQueryParams`,
where `OMSApiService.equals(field, value)` gives `field=value`, and sort becomes `field,DIR`. The
query API filters on `orderId` and `rootOrderId` (`oms-query-api.yml`, "Filterable" list for
`/executions/search`).

**Client orders.** A client order (leg CLI) never has executions of its own
(`oms-core/.../execution/tasks/ValidateExecutionTask.java`, SPEC-0022). Its fills are on its market
orders, whose `rootOrderId` is the client order.

**Tests.**
- Vitest with React Testing Library.
- AG Grid is stubbed with `vi.mock('ag-grid-react', …)`, which captures its props, in the blotter
  tests.
- `OMSApiService` is mocked per test file, as `DetailModal.test.tsx` does.

KB pages read: `ui/admin-ui.md` (§7 keyboard, §8 order history), `capabilities/admin-ui.md`,
`domain/model/execution.md`.

## Approach

**1. `OMSApiService.getOrderExecutions(order)`** is a thin wrapper over `getExecutions`:

```ts
/** The executions shown on an order's detail (SPEC-0125). */
public async getOrderExecutions(order: { orderId: string; rootOrderId?: string | null }):
    Promise<PageResponse<Execution>> {
  const isRoot = !order.rootOrderId || order.rootOrderId === order.orderId;
  const filter = OMSApiService.equals(isRoot ? 'rootOrderId' : 'orderId', order.orderId);
  return this.getExecutions([filter], { field: 'transactTime', direction: 'asc' }, 0, ORDER_EXECUTIONS_LIMIT);
}
```

- `ORDER_EXECUTIONS_LIMIT = 500` is exported.
- A root order (a client order, or a standalone market order) lists every fill in its tree. A
  child market order lists its own fills.

**2. `components/OrderExecutions.tsx`** (new, with `OrderExecutions.scss`) takes the props
`{ order: Order }`.
- **State.** `Load` (`loading | error | loaded`), the rows, `total`, and the `selected` execution.
- **Fetch.** On mount, and on Retry, it calls `getOrderExecutions(order)`.
- **Errors.** An error shows `role="alert"` with the message and a **Retry** button, as
  `OrderHistory` does.
- **Empty.** No rows shows "No executions for this order".
- **More than 500.** When `total > rows.length` it shows "Showing the first 500 of 750 executions",
  with the numbers filled in.
- **Grid.** An `AgGridReact` with:
  - `theme={omsGridTheme}`;
  - `rowData={rows}`;
  - `columnDefs={ORDER_EXECUTION_COLUMNS}`;
  - `defaultColDef={HISTORY_DEFAULT_COL_DEF}`;
  - `getRowId={(p) => rowIdOf('Execution', p.data)}`;
  - `autoSizeStrategy={FIT_COLUMNS_TO_WIDTH}`, with `onGridSizeChanged` and `onNewColumnsLoaded`
    calling `fitColumnsOnResize`;
  - `onRowClicked` and `onCellKeyDown` (Enter), both selecting the execution.
- **Height.** A fixed-height wrapper `.order-executions-grid`, `height: 320px`.
- **Execution detail.** When `selected` is set, it renders
  `<DetailModal data={selected} title="Execution details" domainObject="Execution"
  onClose={() => setSelected(null)} />`. Being a separate overlay, it covers the order modal, and
  closing it leaves the order modal and the tab as they were.

**3. `ORDER_EXECUTION_COLUMNS`** is a module-level constant, exported for the grid-modules test.
It has fixed columns, formatted with the blotters' helpers:

| field | header | formatting |
|---|---|---|
| execId | Exec ID | `IdCell`, width ≥ `ID_COLUMN_WIDTH` |
| orderId | Order ID | `IdCell`, width ≥ `ID_COLUMN_WIDTH` |
| execType | Exec Type | `execTypeLabel` + `EnumCellRenderer` |
| lastQty | Last Qty | `formatNumber`, right-aligned |
| lastPx | Last Px | `formatPrice`, right-aligned |
| cumQty | Cum Qty | `formatNumber`, right-aligned |
| leavesQty | Leaves Qty | `formatNumber`, right-aligned |
| avgPx | Avg Px | `formatPrice`, right-aligned |
| lastMkt | Last Mkt | as is |
| transactTime | Transact Time | `dateTimeService.formatForDisplay` |

**4. `DetailModal.tsx`.**
- `View` becomes `'details' | 'history' | 'executions'`, and `hasHistory` is renamed `isOrder`.
- A third tab, `tab('executions', 'Executions')`, is added, with an `executionsShown` flag set on
  first selection, as History has. Its panel renders `<OrderExecutions order={data} />`.
- The tab list's aria-label stays "Order views".

**5. `useKeyboard.ts#useDialog`: only the topmost dialog closes on Escape.**
- A module-level stack, `const openDialogs: RefObject<HTMLElement | null>[] = []`.
- **Open.** The effect pushes its `ref`.
- **Close.** The cleanup removes it.
- **Escape.** The handler acts only when its `ref` is the last entry of the stack that `isShown`.

A dialog in a hidden view keeps today's behaviour: it is skipped, and the visible top dialog
closes. A single dialog behaves exactly as before.

```mermaid
sequenceDiagram
    participant U as User
    participant DM as DetailModal (Order)
    participant OE as OrderExecutions
    participant API as OMSApiService
    participant Q as oms-core /api/query/executions/search
    U->>DM: select "Executions" tab (first time)
    DM->>OE: mount
    OE->>API: getOrderExecutions(order)
    API->>Q: GET ?rootOrderId=C1 | orderId=O1 &sort=transactTime,ASC&size=500
    Q-->>API: page {content, totalElements}
    API-->>OE: rows, total
    OE-->>U: ag-grid rows (oldest first)
    U->>OE: click row / Enter
    OE->>OE: DetailModal (Execution) over the order modal
    U->>OE: Escape → only the execution modal closes
```

| What Changes (proposal) | Where |
|---|---|
| Executions tab on the order detail | `DetailModal.tsx` |
| ag-grid of the order's executions, root/child rule, oldest first, 500 cap | `OrderExecutions.tsx`, `OMSApiService.getOrderExecutions` |
| Columns formatted as in the blotters | `ORDER_EXECUTION_COLUMNS` using `fieldFormat`, `IdCell`, `EnumCellRenderer`, `dateTimeService` |
| Click or Enter opens the execution detail on top | `OrderExecutions.tsx` → `DetailModal domainObject="Execution"` |
| Escape closes only the top dialog | `useKeyboard.ts#useDialog` stack |
| Loading, empty, error/Retry, ">500" note | `OrderExecutions.tsx` |

## Contract Changes

None. The change uses the existing `GET /api/query/executions/search` with its `orderId` and
`rootOrderId` filters, `sort` and `size`, which `oms-query-api.yml` already specifies. No OpenAPI or
Avro file changes, and there is no backend change.

## Data & Persistence

None. oms-ui only reads, through the query API.

## Events & Messaging

None. There is no Kafka or RSocket change. The tab reads REST, in both Live and History modes.

## Domain, State & Orchestration

None in the OMS. In the UI:
- **Tab loading.** The tab follows the History tab's lazy-load and Retry pattern.
- **Errors.** The message is the request's error message, or "Could not load executions" when it
  has none, as `OrderHistory` does.
- **Entitlement.** The query API's account entitlement filter (SPEC-0097) applies unchanged. A user
  sees only executions of accounts they are entitled to, the same as in the blotter.

## Alternatives & Decisions

- **Fixed column definitions, not `ColumnConfigService`.**
  - *Rejected:* building the columns from the Execution metamodel through
    `ColumnConfigService.getColumnConfig('Execution', fields)`. That ties the tab to the metamodel
    having been loaded (`getMetamodel` throws otherwise) and adds a second fetch and failure mode.
  - *Chosen:* the fixed set the proposal names, built with the same formatting helpers
    (`fieldFormat`, `IdCell`, `EnumCellRenderer`, `dateTimeService`). The values look identical to
    the blotters' and the tab has no extra dependency.
- **A third tab, mounted on first selection.**
  - *Rejected:* a section under Details, which would fetch on every open and squeeze the grid.
    This follows the proposal's resolved question 1.
- **Root orders filter on `rootOrderId`, child orders on `orderId`.**
  - *Rejected:* `orderId` only, which shows nothing for every client order.
  - *Rejected:* `rootOrderId` only, which would show a child market order its siblings' fills.
- **A single click opens an execution, as does Enter** (proposal question 3).
  - *Rejected:* a double click, as the blotters use. This grid has no other use for a single click,
    and the goal says "clicking".
- **The topmost dialog is tracked with a module-level stack in `useDialog`.**
  - *Rejected:* `stopPropagation` in each dialog. The listeners are all on `document`, so order and
    propagation cannot pick the top one.
  - *Rejected:* checking z-index or DOM order. This is fragile, and portals or overlays can change
    it.
  - The stack is the smallest change that keeps every dialog's API the same.
- **The page size is 500 with a "first 500 of N" note, not paging.** One order rarely has more;
  paging is out of scope.
- **Dependencies:** none new. ag-grid-community and ag-grid-react are already dependencies (P-17).

## Risks & Mitigations

- **A missing AG Grid module** shows only at run time (error #200).
  - *Mitigation:* `theme/gridModules.test.tsx` gains an "order executions" scenario that runs a real
    grid with `ORDER_EXECUTION_COLUMNS`, `onRowClicked` and keyboard navigation, so a missing module
    fails the build.
- **Nested dialogs: focus and Escape.**
  - *Escape:* AC-5 tests Escape on stacked dialogs.
  - *Focus:* `useDialog` already restores focus to where it was, so closing the execution detail
    returns focus into the order modal.
  - *Regression:* the existing single-dialog keyboard tests stay green (AC-9).
- **Large trees:** at most 500 rows are fetched, and the note says when more exist.
- **The modal kept mounted in a hidden view** (SPEC-0056 keep-mounted).
  - The stack skips dialogs that are not shown, so a hidden view's dialog cannot swallow Escape.
  - Covered by a `useDialog` test with a hidden dialog.

## Test Strategy

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit (RTL) | `DetailModal.test.tsx` › "order details offer Details, History and Executions; executions fetched only when selected"; "an execution's details have no tabs" | three tabs for an order; `getOrderExecutions` not called until the tab is clicked, then once; no tablist for an execution |
| AC-2 | unit | `OMSApiService.test.ts` › "getOrderExecutions filters a child order by orderId and a root order by rootOrderId" | GET `/api/query/executions/search` with params `{orderId:'O1'}` or `{rootOrderId:'C1'}` (root with rootOrderId = itself or absent), `sort:'transactTime,ASC'`, `size:500`, `page:0` |
| AC-3 | unit (RTL, grid stubbed) | `OrderExecutions.test.tsx` › "shows the executions in an ag-grid, oldest first, formatted like the blotters" | 3 rows passed to the grid in response order; column fields in the specified order; lastQty formatter gives `1,000`, lastPx `170.01`, execType a label |
| AC-3 | integration (real grid) | `theme/gridModules.test.tsx` › order executions scenario | a real AG Grid renders 3 rows with `ORDER_EXECUTION_COLUMNS` and no #200 error |
| AC-4 | unit (RTL) | `OrderExecutions.test.tsx` › "a click or Enter on a row opens the execution detail over the order" | `onRowClicked({data})` and `onCellKeyDown` with Enter each render a dialog named "Execution details" showing the execId; the grid is still rendered |
| AC-5 | unit (RTL) | `DetailModal.test.tsx` › "Escape closes the execution detail first, then the order detail"; `useKeyboard.test.ts` › "only the topmost shown dialog closes on Escape" | the first Escape removes "Execution details" and keeps "Order details" with the Executions tab selected; the second Escape calls the order's onClose; a hidden dialog is skipped |
| AC-6 | unit (RTL) | `OrderExecutions.test.tsx` › "an order without executions says so" | the text "No executions for this order"; no grid rows |
| AC-7 | unit (RTL) | `OrderExecutions.test.tsx` › "a failed load shows the error and Retry reloads"; `DetailModal.test.tsx` › "Details still works when executions fail" | alert with the message; Retry calls again and then shows rows; the Details tab panel still shows fields |
| AC-8 | unit (RTL) | `OrderExecutions.test.tsx` › "says when only the first 500 are shown" | totalElements 750 with 500 rows → "Showing the first 500 of 750 executions"; no note when they are equal |
| AC-9 | unit (whole suite) | `npm test` (Vitest): existing `DetailModal.test.tsx`, `OrderHistory.test.tsx`, `Blotter.test.tsx`, `StreamingBlotter.test.tsx`, `App.*.test.tsx`, `useKeyboard` users | all pass unchanged; also `npm run lint` and `tsc` via the module's verify |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | no contract touched |
| P-02 | Specification before code, generated models only | comply | uses the specified `/executions/search` and its filters; proposal and design before code |
| P-03 | Never edit generated code | comply | no generated code edited |
| P-04 | Contracts evolve compatibly | n/a | no contract change |
| P-05 | Every state change is recorded in the event log | n/a | read-only UI |
| P-06 | Kafka only through the transactional outbox | n/a | no messaging |
| P-07 | Schema changes through new Liquibase changesets | n/a | no database |
| P-08 | Concurrency and idempotency are explicit | n/a | read-only GET; no commands |
| P-09 | Commands and queries stay separate | comply | reads only through the query API (`/api/query/**`) |
| P-10 | State transitions go through the state machine and task pipeline | n/a | no state change |
| P-11 | Layering and conventions | comply | the API call in `OMSApiService`, a presentational component in `components/`, the keyboard behaviour in `hooks/useKeyboard.ts`; follows `OrderHistory` and `Blotter` patterns |
| P-12 | Jackson 3 only | n/a | frontend only |
| P-13 | Errors and validation follow the framework specs | comply | a request error is shown with Retry, as `OrderHistory` does; nothing is swallowed |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | each AC has a named Vitest test (table above), written failing first |
| P-15 | Observability | n/a | no backend flow; failed loads are shown to the user as today's tabs do |
| P-16 | Security | comply | the bearer-token client and account entitlements apply unchanged; no new input reaches the backend except the order's own id as a filter value |
| P-17 | Simplicity and dependencies | comply | no new dependency; one component, one service method, a small hook change |
| P-18 | Modules build standalone | comply | only oms-ui changes; verified by its own verify commands |
| P-19 | Documentation follows behaviour | comply | `ui/admin-ui.md` and `capabilities/admin-ui.md` updated |

## Knowledge Base Updates

- `ui/admin-ui.md`:
  - §8: the order detail has three tabs. Describe the Executions tab: the root and child rule, the
    columns, lazy load, Retry, the 500 note, and that a click or Enter opens the execution detail
    on top.
  - §7: the keyboard table gains "Enter or click on an execution row in the order detail → open
    it", and Escape on stacked dialogs closes the top one.
- `capabilities/admin-ui.md`: the behaviour summary mentions the order's executions, and the
  verification list gains `OrderExecutions.test.tsx`.
