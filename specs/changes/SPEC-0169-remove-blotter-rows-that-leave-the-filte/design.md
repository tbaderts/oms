# Design — SPEC-0169: Remove blotter rows that leave the filter

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

Specs read: [Real-time Streaming](../../../oms-knowledge-base/capabilities/real-time-streaming.md),
[Streaming Service](../../../oms-knowledge-base/architecture/context/streaming-service.md),
[Admin UI](../../../oms-knowledge-base/ui/admin-ui.md), FR-025, [Testing](../../../oms-knowledge-base/delivery/testing.md).

**Service** (`oms-streaming-service/src/main/java/org/example/streaming/`):

- `service/KafkaEventStreamProvider#getOrderEventStream` and `#getExecutionEventStream` build a
  subscription: the hot sink, filtered by `FilterService`'s predicate and the entitlement, then
  `boundedForSubscriber` (at most `max-pending` events wait), merged after the snapshot with
  `Flux.mergeSequential`. A last filter drops live events at or below the version the snapshot showed.
- A live event that does not match is dropped by the first filter. That is the fault.
- `service/LateVersionFilter` (SPEC-0149) is the closest example for the new class: a small bounded map
  from an order to a version, with synchronized methods.

**UI** (`oms-ui/frontend/src/`):

- `components/StreamingBlotter.tsx`: `handleOrderEvent` and `handleExecutionEvent` call `takeRow`,
  which puts the row into `services/rowStore.ts`; `flush` hands the grid one transaction for each frame.
  M is `snapshotTotal` plus `newSinceSnapshotRef`, raised for an order's version 1 and for every live
  fill that is not held.
- `RowStore` can evict its oldest row and then puts a `remove` into the next transaction. It has no way
  to remove a given row.
- The dialogs (`hooks/useLiveObject.ts`, `components/OrderExecutions.tsx`) filter on ids and skip an
  event without an `order` or `execution`.

## Approach

> Two details changed at the verify stage: when a change is judged, and how M counts. See the last point of
> Alternatives & Decisions; the text below is the design as approved.

```mermaid
sequenceDiagram
  participant K as Kafka sink
  participant R as FilteredRows (one per filtered subscription)
  participant B as bounded buffer
  participant C as Client
  C->>R: subscribe with a filter
  Note over R: snapshot rows are recorded as they are sent
  K->>R: event during the snapshot read, does not match
  Note over R: only key and version are kept
  K->>R: event during the snapshot read, matches
  R->>B: waits
  R->>C: SNAPSHOT rows, SNAPSHOT_END, LEAVE for shown rows changed meanwhile
  B->>R: judged by version and filter
  R->>C: row, LEAVE or nothing
```

**1. `service/FilteredRows<E>`** (new, package-private): what one filtered subscription has been sent.
It is built from functions for the key, the version, the match and the leave event, so orders and fills
share it. Its state is a map from key to `(version, shown)`. All methods are synchronized, because the
Kafka thread and the subscriber's thread both call them.

| Method | Called | Does |
|---|---|---|
| `sentInSnapshot(E)` | for each snapshot row sent | records key, version, shown |
| `endSnapshot()` → `List<E>` | once, after `SNAPSHOT_END` | returns a leave event for each shown row whose non-matching change during the read is newer; from now on changes are passed on |
| `admits(E)` → boolean | when a live event arrives, before the bounded buffer | matching: remembers the key, true. Not matching: during the read keeps its key and highest version aside, false; afterwards true only when the key is known |
| `judge(E)` → `E` or null | when the client takes the event | the table below |

| `judge` | version at or below the known one | newer, or without a version |
|---|---|---|
| matches | null | the event; shown, version recorded |
| does not match, shown | null | the leave event; not shown, version recorded |
| does not match, not shown | null | null; version recorded |

- The version of a row that left stays in the map. That is what stops an older, repeated version from
  bringing it back (AC-5), whatever order the held changes and the buffered events are judged in.
- A key that was never sent and never matched is not kept, so nothing is sent about it (AC-3). Rows
  beyond the snapshot limit are not in the map either, because only rows really sent are recorded.
- The map holds at most 200,000 keys, twice the largest snapshot; the ones used longest ago are
  forgotten first. The client keeps at most 100,000 rows, so it does not hold a forgotten one.

**2. `KafkaEventStreamProvider`.** With a non-empty filter, both methods use `FilteredRows`:
`sink.filter(entitled).filter(rows::admits)` → `boundedForSubscriber` → merged after
`snapshot rows, SNAPSHOT_END, defer(rows::endSnapshot)` → `mapNotNull(judge for live events)`. The
entitlement comes first, so an event of another account never reaches the class. Without a snapshot,
`endSnapshot()` is called at the start. **Without a filter the code path stays as it is** (AC-9). The
shared part of the two methods moves into one private generic method for the filtered path.

**3. The leave event.** `OrderEvent.leave(orderId, version)` and
`ExecutionEvent.leave(orderId, execId, version)`, see Events & Messaging.

**4. `RowStore`.** `remove(key)`: the row goes, and the next delta removes it from the grid if the grid
has it. `evict` uses the same private method. A getter `evicted` says whether a row was evicted since
`clear()`.

**5. `StreamingBlotter`.** A leave event counts as an event, removes the row and requests a flush. The
flush already waits while the blotter is paused or hidden (AC-6). M becomes:

`max(N, snapshotTotal + entered − left)`

- `left` counts leave events. The server sends one only for a row it sent, which was counted.
- `entered` counts a live row that is not held, when it is new on the server (an order's version 1; a
  fill that is not BUSTED or CORRECTED, as before) **or** when the snapshot was complete and nothing has
  been evicted: then an unknown row cannot have been counted already.
- The snapshot was complete when the marker's count is not larger than the number of rows held then.

**6. Types.** `LEAVE` in `OrderEventType` and `ExecutionEventType`; `order` and `execution` are not
present on it. The dialogs need no change; a test pins that (AC-9).

## Contract Changes

None in oms-contracts: the RSocket events are not described there. The event as JSON:

```json
{"eventType": "LEAVE", "orderId": "O-1", "eventId": 4, "sequenceNumber": 4, "timestamp": "…", "order": null}
{"eventType": "LEAVE", "orderId": "O-1", "execId": "E-1", "sequenceNumber": 7, "timestamp": "…", "execution": null}
```

`eventId` and `sequenceNumber` are the order's version, as on live events; `timestamp` is when the event
was sent. The event type is additive. An oms-ui from before this ticket logs "Failed to parse orders
event" for it and goes on.

## Data & Persistence

None. `FilteredRows` lives in memory with its subscription.

## Events & Messaging

- **Topics:** none added or changed. `oms_orders` and `oms_executions` are consumed as before.
- **RSocket:** the event type `LEAVE` on `orders.stream` and `executions.stream`, sent only on a
  subscription with a filter, only for a row sent on it, and at most once until the row is sent again.
- **Order:** for one key, the events a client receives have rising versions.
- **Repeated delivery:** a filtered subscription now drops a repeated fill it has already sent; without
  a filter the client still replaces the row, as today.
- **Pending limit:** changes that do not match are not held in the buffer while the snapshot is read,
  and later only when the row is known. A narrow filter in a busy market does not reach
  `max-pending` sooner than today, apart from the leave events themselves.

## Domain, State & Orchestration

None. No order state, command or validation changes.

## Alternatives & Decisions

- **D1 — The server decides what left; it remembers what it sent.** Rejected: *the client applies the
  filter to every change*. It would need every change, including orders it may not see, and a third
  copy of the filter. Rejected: *the server sends a leave event for every non-matching change*. It
  would reveal order ids the subscriber was never sent (the goal forbids it) and multiply the traffic.
- **D2 — A new event type, no flag on the existing one.** An update with `matches: false` would be
  shown as a row by any client that does not know the flag.
- **D3 — Changes that do not match are kept aside during the snapshot read, not buffered.** Rejected:
  *put all entitled events into the bounded buffer and judge them later*. It is simpler, but the
  subscription of a narrow filter would end with an overflow in a busy market where it does not today.
- **D4 — A subscription without a filter does not use the class.** Every row matches, so it would cost
  memory for nothing, and today's behaviour is pinned by its tests.
- **D5 — M is exact only when the client knows it.** Asking oms-core for the count after each change
  would be exact, at the price of a query for each event.
- **D6 — No new metric.** The change is inside an existing flow; a leave is logged at DEBUG with the
  order id. A counter would also need the meter lists in oms-core, which SPEC-0168 is changing.
- No new dependency and no build change.
- **Changed at the verify stage (code review F-1, F-3, F-4).** The approach, the events and the acceptance criteria
  are the same; two details of it changed:
  - `FilteredRows` judges a change **when it arrives** (`arrived`, in place of `admits` and `judge`), because
    judging it when the client takes it let later changes of a row that had left fill the bounded buffer. During
    the snapshot read it holds the newest change of each row, matching or not, and `endSnapshot()` returns what the
    client gets for them; the matching ones held count toward `max-pending`. A row that left and came back during
    the read is therefore sent once, as it is now. Shown rows and rows that left are bounded separately, 200,000
    each: in one map, rows passing through the filter pushed out a quiet row that was still shown.
  - In the blotter, a row that entered without being counted in M (cut snapshot) is not subtracted when it leaves,
    and one seen leaving counts again when it comes back. With `left` counting every leave event, M fell to N.

## Risks & Mitigations

- **Memory for each filtered subscription.** About 100 bytes for each key, so 20 MB at the limit of
  200,000 keys and about 1 MB for the usual 10,000 rows. The snapshot's version map, which this replaces
  on the filtered path, already has that size.
- **Two threads.** The end of the snapshot and an arriving change could cross. Both run under the lock:
  a change is either in the list that `endSnapshot()` returns or is passed on afterwards.
  `FilteredRowsTest` runs them against each other.
- **A wrong filter answer now removes a row.** Where `FilterService` differs from the search
  (SPEC-0170), a live event of a shown row makes it leave, where today it stays with old values.
  Example: orderQty = 100. SPEC-0170 is the next ticket; the two should be deployed together.
- **A fill that was never sent, repeated in an old version.** It can appear for a moment, until its own
  later version, repeated as well, makes it leave.
- **Old client, new server:** see Contract Changes. **New client, old server:** nothing changes.

## Test Strategy

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit | `KafkaEventStreamProviderTest#aRowThatStopsMatchingLeaves` | filter state = LIVE, A sent at 3, FILLED at 4: one `LEAVE` with order id and version, `order` null |
| AC-1 | integration | `EntitledStreamIntegrationTest#aLeaveEventReachesTheClient` | over real Kafka and RSocket: the event arrives, its JSON names no other field of the order |
| AC-2 | unit | `KafkaEventStreamProviderTest#aBustedFillLeavesAStatusFilter` | filter status = APPLIED, bust: one `LEAVE` with order id, exec id and version |
| AC-3 | unit | `KafkaEventStreamProviderTest#nothingIsSaidAboutRowsNeverSent` | never matched, beyond the limit, other account: no event |
| AC-4 | unit | `KafkaEventStreamProviderTest#aRowThatLeavesDuringTheSnapshotReadLeavesAfterIt` | `SNAPSHOT_END`, then `LEAVE`; also when it left and came back during the read |
| AC-5 | unit | `KafkaEventStreamProviderTest#anOlderVersionDoesNotBringARowBack` | after leaving at 4: 3 gives nothing, 5 gives the row |
| AC-1–AC-5 | unit | `FilteredRowsTest` | the `judge` table, the bound, the crossing of `endSnapshot` and `admits` |
| AC-5, AC-6 | unit (Vitest) | `StreamingBlotter.test.tsx` "a row that leaves the filter goes, and comes back when it matches again" | grid rows after each event |
| AC-6 | unit (Vitest) | `StreamingBlotter.test.tsx` "a paused or hidden blotter drops the row when it is released"; `rowStore.test.ts` "remove" cases | the grid keeps the row while held and loses it on release |
| AC-7 | unit (Vitest) | `StreamingBlotter.test.tsx` "N of M follows rows that enter and leave" | 1 of 1, 2 of 2, 1 of 1; for orders and for executions |
| AC-8 | unit (Vitest) | `StreamingBlotter.test.tsx` "M is never smaller than N after a cut snapshot" | cut at the limit, rows enter and leave |
| AC-9 | unit | `KafkaEventStreamProviderTest#withoutAFilterNoRowLeaves` and its existing tests, unchanged; `useLiveObject.test.tsx`, `OrderExecutions.test.tsx` "ignores a leave event" | same events as before; the dialogs keep their data |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No OpenAPI or Avro change |
| P-02 | Specification before code, generated models only | n/a | No contract change; the event classes are the service's own |
| P-03 | Never edit generated code | n/a | None touched |
| P-04 | Contracts evolve compatibly | comply | The new RSocket event type is additive; older clients skip it |
| P-05 | Every state change is recorded in the event log | n/a | Read side only |
| P-06 | Kafka only through the transactional outbox | n/a | Nothing is published |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema |
| P-08 | Concurrency and idempotency are explicit | comply | Judged by version; repeated and older events have no effect; one lock for each subscription |
| P-09 | Commands and queries stay separate | n/a | No command or query changes |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No order state changes |
| P-11 | Layering and conventions | comply | One class in `service`, next to `LateVersionFilter`; the controller is unchanged |
| P-12 | Jackson 3 only | comply | No new JSON code |
| P-13 | Errors and validation follow the framework specs | n/a | No new error |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | See Test Strategy |
| P-15 | Observability | comply | DEBUG log with the order id; no metric, see D6 |
| P-16 | Security | comply | The entitlement is applied before anything is remembered; nothing is sent about rows never sent (AC-3) |
| P-17 | Simplicity and dependencies | comply | One small class, no dependency |
| P-18 | Modules build standalone | comply | Each module's own check |
| P-19 | Documentation follows behaviour | comply | See below |

## Knowledge Base Updates

- `capabilities/functional-requirements/FR-025-filter-streams.md`: the rule that a stream holds only
  matching rows, and the leave event.
- `capabilities/real-time-streaming.md`: the leave event, when it is sent, repeated fills.
- `architecture/context/streaming-service.md`: what a filtered subscription remembers.
- `ui/admin-ui.md`: rows that leave, also while paused; what M counts.
- `log.md`; and the README of oms-streaming-service.
