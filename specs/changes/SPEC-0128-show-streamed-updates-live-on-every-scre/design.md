# Design — SPEC-0128: Show streamed updates live on every screen

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

**oms-ui today**
- **Detail dialogs.** `components/StreamingBlotter.tsx` and `components/Blotter.tsx` keep the
  double-clicked row in `selectedItem` and render `<DetailModal data={selectedItem} …/>`. The dialog
  never sees later events: the streaming blotter's events go into its row store and grid only.
- **The order's Executions tab.** `components/OrderExecutions.tsx` (SPEC-0125) loads the order's
  executions once through `OMSApiService.getOrderExecutions`, filtered on `rootOrderId` for a root
  order and on `orderId` for a child order. Clicking a row opens a nested `DetailModal` with a copy
  of the row, which SPEC-0127 portals next to the order's dialog.
- **The stream.** `services/RSocketStreamingService.ts` is a singleton. It shares one connection,
  keeps a connection-state listener set, and offers `subscribeToOrders` and `subscribeToExecutions`
  with a `StreamFilter` (conditions, `includeSnapshot`, `snapshotLimit`). With a snapshot, the
  server first sends the matching rows from oms-core's query API, then `SNAPSHOT_END`, then live
  events, deduplicated per subscription.
- **Reconnects.** The closest example is `StreamingBlotter`'s subscribe effect plus its
  `handleConnectionStateChange`. When the shared connection returns to `connected` and its own
  subscription is dead, it subscribes again (SPEC-0056). The WebSocket URL comes from
  `ConfigService.getConfig().streamingUrl`, falling back to `DEFAULT_STREAMING_URL`.
- **Row identity.** `services/rowId.ts` identifies an execution by `orderId|execId`. Events carry
  `eventId` (the order's version, `txNr`) for orders and `orderVersion` for executions.

**oms-streaming-service today**
- `mapper/ExecutionMessageMapper.toExecutionDto` maps the Avro `org.example.common.model.msg.Execution`
  to `model/ExecutionDto`. The Avro record has `rootOrderId`, but the DTO has no such field, so it is
  dropped.
- `service/FilterService.EXECUTION_ACCESSORS` lists the fields a live execution can be filtered on.
  `rootOrderId` is not among them; an unknown field fails to match and logs a warning.
- `client/OmsQueryClient.toStoredExecutionDto` builds snapshot rows from oms-core's execution search.
  Its response, `ExecutionViewDto`, has `rootOrderId`, and the search accepts it as a filter
  (`oms-query-api.yml`).
- `service/MetadataService.getExecutionMetadata` advertises the filterable execution fields.

**Read:** `ui/admin-ui.md` (detail dialog §7, Executions tab, streaming blotters),
`architecture/context/streaming-service.md`, and SPEC-0056, SPEC-0057, SPEC-0125 and SPEC-0127.

## Approach

### oms-streaming-service (AC-8)

- `ExecutionDto` gains `private String rootOrderId;`.
- `ExecutionMessageMapper.toExecutionDto` sets `.rootOrderId(fill.getRootOrderId())`.
- `OmsQueryClient.toStoredExecutionDto` sets `.rootOrderId(getText(node, "rootOrderId"))`, so
  snapshot rows carry it too.
- `FilterService.EXECUTION_ACCESSORS` gains `Map.entry("rootOrderId", e -> e.getRootOrderId())`.
- `MetadataService.getExecutionMetadata` gains
  `field("rootOrderId", "String", "Root order ID for order hierarchy", true, true)`.
- A snapshot filtered on `rootOrderId` needs nothing more: `StreamFilter.toQueryParams` already turns
  each condition into a search parameter.

### oms-ui: one shared live subscription hook

**New `services/liveStream.ts`.**
- `getLiveStream(): Promise<StreamingServiceLike>` resolves the URL the way `StreamingBlotter` does
  (`ConfigService.getConfig().streamingUrl`, else `DEFAULT_STREAMING_URL`) and returns
  `RSocketStreamingService.getInstance({ wsUrl })`. Dialogs therefore share the blotters' connection.
- Tests replace the module with `vi.mock`.

**New `hooks/useLiveSubscription.ts`.**

```ts
useLiveSubscription<E>({
  stream: 'orders' | 'executions',
  conditions: StreamFilterCondition[] | null,  // null: subscribe to nothing
  includeSnapshot: boolean,
  snapshotLimit?: number,
  onEvent: (event: E) => void,                 // through a ref: no resubscribe on a new callback
  onResubscribed?: () => void,                 // called after a reconnect's resubscribe
}): void
```

- **On mount, or when `stream`, `includeSnapshot` or the conditions' JSON key change:**
  `getLiveStream()`, then `connect()` if the state is not `connected`, then subscribe with
  `{ logicalOperator: 'AND', filters: conditions, includeSnapshot, snapshotLimit }`.
- **Connection listener.** When the state becomes `connected` from another state and the
  subscription is missing or `!isActive()`, it subscribes again and then calls `onResubscribed`.
- **Errors.** A failed `getLiveStream`, `connect` or subscribe, and a stream `onError` or
  `onComplete`, are logged with `console.warn` and otherwise ignored. The subscription is marked
  dead, so the next `connected` subscribes again. Nothing is shown to the user, which is AC-6:
  the dialog keeps its data.
- **On unmount or a key change:** unsubscribe and remove the listener (AC-7).

### oms-ui: live objects (AC-1, AC-2, AC-5, AC-6)

**New `hooks/useLiveObject.ts`:** `useLiveObject(domainObject, data)` returns the data to show.
- It starts as `data` and resets when `data` itself changes.
- **Order** (`domainObject === 'Order'` and `data.orderId`):
  - Subscribes to `orders` with `[{ field: 'orderId', operator: 'EQ', value: orderId }]`,
    `includeSnapshot: true` and `snapshotLimit: 1`.
  - On a `SNAPSHOT`, `CREATE` or `UPDATE` event whose normalised order has that `orderId`, it sets
    `{ ...current, ...normalized }`. The streamed fields win, and fields the stream doesn't carry
    keep their loaded values.
  - **Stale events are skipped.** An event is ignored when its `eventId` is below the current
    version (`current.eventId ?? current.txNr`), when both are known.
  - **Other orders are ignored.** An event for a different `orderId` is dropped, as a guard on top
    of the server's filter (AC-2).
- **Execution** (`data.execId` and `data.orderId`):
  - Subscribes to `executions` with `execId EQ` and `orderId EQ` (execId is unique per order only),
    `includeSnapshot: true` and `snapshotLimit: 1`.
  - Events other than `SNAPSHOT_END` whose `orderId|execId` matches merge `event.execution` the
    same way. An event whose `orderVersion` is below the current one is skipped.
- **Anything else** (no id, other domain objects): no subscription; the data is returned unchanged.
- **Catching up after a reconnect.** The snapshot in each subscription returns the object's current
  state, so a resubscribe catches up on what changed while disconnected (AC-6).

**`DetailModal.tsx`:**
- `const live = useLiveObject(domainObject, data);`
- `live` replaces `data` in `isOrder`, `DetailPanel`, `OrderHistory` (orderId only) and
  `OrderExecutions`.
- Every dialog goes live this way: from the streaming and the REST blotters, and the nested
  execution dialog. The blotters do not change.

### oms-ui: the live Executions tab (AC-3, AC-4)

**`OrderExecutions.tsx`:**
- **Subscription.** `useLiveSubscription` on `executions` with `rootOrderId EQ order.orderId` for a
  root order and `orderId EQ order.orderId` for a child order (the same rule as
  `getOrderExecutions`). `includeSnapshot` is false: the REST load supplies the starting rows.
- **Upserts.** A `liveRef: Map<rowId, Execution>` holds every streamed execution of the dialog's
  lifetime. Each event is upserted into `liveRef` and into `rows` by `rowIdOf('Execution', …)`.
  - An event whose `orderVersion` is below the held row's is skipped.
  - A new row increases `total` by one.
  - Rows are kept sorted by `transactTime` ascending ("oldest first").
- **Merging with a REST load.** A load that completes merges `liveRef` over its result with the same
  rule, so a fill streamed while the REST call was in flight is not lost.
- **Reconnects.** `onResubscribed` calls `reload()`, which fetches over REST again to cover fills
  missed while disconnected.
- **Grid updates.** The grid already has `getRowId`, so AG Grid updates a changed row in place
  rather than adding one (AC-4).

### Proposal → code

| What Changes bullet | Where |
|---|---|
| Live order detail | `useLiveObject` (Order) used in `DetailModal` |
| Live Executions tab | `OrderExecutions` + `useLiveSubscription` |
| Live execution detail | `useLiveObject` (Execution) used in `DetailModal` |
| History unchanged | `OrderHistory` untouched; it only receives `live.orderId` |
| `rootOrderId` on execution events and filters | `ExecutionDto`, `ExecutionMessageMapper`, `OmsQueryClient`, `FilterService`, `MetadataService` |

```mermaid
sequenceDiagram
  participant D as DetailModal (useLiveObject)
  participant H as useLiveSubscription
  participant S as RSocketStreamingService (shared)
  participant SS as oms-streaming-service
  D->>H: orders, orderId EQ X, snapshot 1
  H->>S: connect() if needed, subscribeToOrders
  S->>SS: orders.stream
  SS-->>D: SNAPSHOT X, SNAPSHOT_END, UPDATE X …
  Note over S: connection drops, comes back
  S-->>H: state connected
  H->>S: subscribeToOrders again (snapshot = catch up)
```

## Contract Changes

None in oms-contracts. The Avro `Execution.rootOrderId` and the query API's
`ExecutionViewDto.rootOrderId` already exist.

The streaming service's RSocket payload is its own model (`org.example.streaming.model.ExecutionDto`,
documented in `architecture/context/streaming-service.md`). It gains one nullable field,
`"rootOrderId": "…"`, and one filter field. Both are additive: existing subscribers ignore an unknown
JSON field, and every existing filter behaves as before. The ui's `StreamingExecutionDto` type gains
`rootOrderId?: string`.

## Data & Persistence

None: no tables or stored files change. The dialogs hold their objects in React state only.

## Events & Messaging

- **Kafka.** No new events, topics or producers. oms-streaming-service reads the same `Execution`
  records and maps one more field.
- **Idempotency on the ui side.** A repeated or out-of-order event never moves an object back:
  orders compare `eventId`, executions `orderVersion`. Executions are keyed by `orderId|execId`, so
  a repeat updates the row in place, and a correction (a new execId) is a new row while the corrected
  one changes status.

## Domain, State & Orchestration

None: no state transitions, commands or validation. The ui only displays states the server sent.

## Alternatives & Decisions

- **Each open dialog subscribes to its own object.** Rejected alternative: reading the object from
  the opening blotter's row store.
  - That only works for the streaming blotter.
  - It loses updates once the row leaves the blotter's filter or rolling window.
  - It never covers the nested execution dialog.
  - A per-dialog subscription works from every opener, and its snapshot also catches up after a
    reconnect. The cost is one more stream per open dialog, at most three at a time (order,
    Executions tab, execution).
- **Child orders' fills come through `rootOrderId` on the execution stream.** Rejected alternatives:
  - Refetching over REST on each order update would miss corrections and busts that leave the
    order's quantities unchanged.
  - Subscribing to all executions and filtering in the browser would stream every fill to every open
    dialog.
- **The Executions tab starts from REST with a live stream without snapshot.** Rejected alternative:
  a stream snapshot instead of the REST load.
  - The snapshot returns the newest N by id, unlike the tab's "oldest first, up to
    `ORDER_EXECUTIONS_LIMIT`" from SPEC-0125.
  - Keeping the REST load leaves Refresh and the tab's existing tests unchanged.
- **Merging over the loaded object, not replacing it.** The streamed DTO carries fewer fields than
  the REST view, so replacing would blank fields in REST-opened dialogs.
- **A dialog may open the shared connection.** In REST mode, opening a detail connects the shared
  RSocket connection if it isn't connected. That connection then stays open and reconnects like the
  blotters'. Accepted: the goal asks for live dialogs in every mode, and one socket is cheap.
- **No new dependency or build change.**
- **Changed during implementation (review finding 1): the tab's first fetch waits for its
  subscription.**
  - The problem: `onResubscribed` only fired when a subscription that had been active was replaced.
    A tab opened while the stream was down never fetched again once it came back, so it missed the
    fills made meanwhile (AC-6). A fill made between the REST read and the subscription could be
    lost the same way.
  - The fix: the hook now reports every activation (`onSubscribed(first)`) and a failed first
    attempt (`onUnavailable`). The tab starts its first fetch once its subscription is active or
    failed, or after `STREAM_WAIT_MS` (1 s). Any activation after that fetch started fetches again.
  - Rejected: fetching again on every activation, including the first, would double every tab
    open's query.
- **Changed during implementation (review findings 3 and 4).**
  - A known execution keeps its loaded `execType`: oms-core stores the venue's, while a bust or
    correction is published as H or G. The status says what happened.
  - A REST-loaded order's `txNr` follows the streamed `eventId`.

## Risks & Mitigations

- **The streaming service is unreachable (REST mode on a stack without it).** `connect()` fails and
  the service retries with back-off. The hook only warns once per failure; the dialog shows its
  data. Tested in AC-6.
- **Existing tests open `DetailModal`, which would now try a real connection.** `setupTests.ts`
  mocks `services/liveStream` with an idle fake (`testing/fakeLiveStream.ts`) for every test. Tests
  that need events drive that fake.
- **A REST row lacks `eventId`.** Then `txNr` is the version. When neither is known, every event
  applies, which is safe because the server deduplicates per subscription.
- **Re-renders.** One state update per event per dialog. Order events for a single order are rare
  next to the blotter's thousands per second.
- **An `orderVersion` regression in the tab** after a correction: the corrected execution's new
  status carries a newer `orderVersion` (oms-core publishes it in the order's transaction), so the
  status change applies.

## Test Strategy

oms-ui tests are Vitest + Testing Library under `oms-ui/frontend/src/`. They drive the fake stream
from `testing/fakeLiveStream.ts`, which records subscriptions with their filters, emits events,
changes the connection state and records unsubscribes. oms-streaming-service tests are JUnit 5.

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit (component) | `components/DetailModal.live.test.tsx` › "an order's detail shows a streamed update of that order and keeps its tab" | The order subscription is `orderId EQ` with snapshot 1. After an UPDATE with cumQty 100 and state FILLED, the Details panel shows them; the dialog is still open, and with Executions selected first it stays selected. |
| AC-1 | unit (component) | `components/Blotter.test.tsx` › "a REST blotter's order detail shows a streamed update" and `components/StreamingBlotter.test.tsx` › "a streaming blotter's order detail shows a streamed update" | Both openers go live. |
| AC-2 | unit (component) | `DetailModal.live.test.tsx` › "updates of other orders do not change the order's detail" and › "an older version does not replace a newer one" | Values are unchanged after events for another orderId, and after an event with a lower eventId. |
| AC-3 | unit (component) | `components/OrderExecutions.test.tsx` › "a streamed fill of the order or a child order appears without Refresh" and › "a child order's tab subscribes on its orderId" | The subscription is `rootOrderId EQ` for a root order. A streamed NEW for a child orderId adds a row and the count grows by one. The tab ignores an event outside its filter. A child order's tab subscribes on `orderId EQ`. |
| AC-4 | unit (component) | `OrderExecutions.test.tsx` › "a streamed correction or bust updates its row in place" and › "a fill streamed during the load is kept" | A BUST of a loaded row changes its status with the row count unchanged; a repeat of a loaded row adds none; a fill streamed before the REST load resolves is in the grid after it. |
| AC-5 | unit (component) | `DetailModal.live.test.tsx` › "an execution's detail shows a streamed update" and › "the execution opened from the Executions tab updates live" | Subscribed with `execId EQ` and `orderId EQ`; after an event with status BUSTED, the detail shows it, both standalone and nested. |
| AC-6 | unit (hook + component) | `hooks/useLiveSubscription.test.tsx` › "a failed connect leaves the data and subscribes when connected" and › "a dropped stream resubscribes on reconnect"; `DetailModal.live.test.tsx` › "the detail keeps its data while disconnected and catches up after" | Connect rejects, then no error is shown and the data is unchanged. On `connected`, a new subscription is made; its SNAPSHOT shows the current state. In the tab, a resubscribe triggers a REST reload. |
| AC-7 | unit (hook + component) | `useLiveSubscription.test.tsx` › "unmount unsubscribes and removes the listener"; `DetailModal.live.test.tsx` › "closing the dialogs cancels their subscriptions" | Every subscription the fake recorded is unsubscribed after close. |
| AC-8 | unit | `ExecutionMessageMapperTest#carriesRootOrderId`, `FilterServiceTest#filtersExecutionsOnRootOrderId`, `OmsQueryClientTest#storedExecutionsCarryRootOrderId`, `MetadataServiceTest#executionRootOrderIdIsFilterable` | The DTO has R. An EQ R filter matches it and EQ another root does not. A snapshot row has R. The metadata lists the field. |
| AC-9 | suite | `spec verify` (oms-ui `npm test`, lint, gradle check; oms-streaming-service `./gradlew check`) | Everything passes, including `OrderHistory.test.tsx` and the SPEC-0074 history tests: History still loads only when shown. |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | No contract is added outside oms-contracts. The streaming DTO is the streaming service's own model, as before. |
| P-02 | Specification before code, generated models only | comply | The proposal and this design come before the code. Avro `Execution.rootOrderId` already exists and is read through the generated class. |
| P-03 | Never edit generated code | comply | No generated file is touched. |
| P-04 | Contracts evolve compatibly | comply | No oms-contracts change. The RSocket payload gains a nullable field and a filter field: additive. |
| P-05 | Every state change is recorded in the event log | n/a | No state change; display only. |
| P-06 | Kafka only through the transactional outbox | n/a | Nothing is published. |
| P-07 | Schema changes through new Liquibase changesets | n/a | No database. |
| P-08 | Concurrency and idempotency are explicit | comply | Out-of-order and repeated events are handled by version (`eventId`, `orderVersion`) and row key, tested in AC-2 and AC-4. |
| P-09 | Commands and queries stay separate | comply | Read-only streams and queries; no command changes. |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No state transitions. |
| P-11 | Layering and conventions | comply | ui: service (`liveStream`), hooks (`useLiveSubscription`, `useLiveObject`) and components use them. Streaming service: model, mapper, client, service as today. |
| P-12 | Jackson 3 only | comply | `OmsQueryClient` keeps its Jackson 3 `JsonNode`; no new imports. |
| P-13 | Errors and validation follow the framework specs | n/a | No API errors. A stream failure in a dialog is logged and retried, by design (AC-6). |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has a named test above, written before the code (plan). |
| P-15 | Observability | n/a | No new server path. The streaming service's existing stream metrics and logs cover the extra subscriptions. |
| P-16 | Security | comply | Dialog subscriptions go through the same authenticated streams (bearer token, SPEC-0105) and account entitlements (`AccountEntitlementTest`). No user sees another account's orders. |
| P-17 | Simplicity and dependencies | comply | No dependency; one hook reused by the three live places. |
| P-18 | Modules build standalone | comply | Each module builds alone. The ui and the service share only the JSON field name. |
| P-19 | Documentation follows behaviour | comply | KB pages below. |

## Knowledge Base Updates

- `oms-knowledge-base/ui/admin-ui.md`:
  - The detail dialog (§7) shows streamed updates of its order or execution in both data modes, and
    keeps its data while disconnected.
  - The Executions tab adds and updates streamed fills; Refresh stays.
  - History is not live.
- `oms-knowledge-base/architecture/context/streaming-service.md`: execution events carry
  `rootOrderId`, and it is a filter field.
