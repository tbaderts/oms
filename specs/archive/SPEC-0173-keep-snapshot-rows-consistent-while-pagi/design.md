# Design — SPEC-0173: Keep snapshot rows consistent while paging

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **How the snapshot pages.** `client/OmsQueryClient#fetchOrderSnapshot` and `#fetchExecutionSnapshot` ask the searches for page 0, 1, 2, … of
  at most 500 rows with `sort=id,DESC`, and go on while the page number is below `totalPages`. Rows that leave or enter the result between
  two requests move the page borders.
- **What the service knows.** `KafkaEventStreamProvider` notes the version of every row it sent in the snapshot, and drops live events at or
  below it. Live is attached before the first page is read (SPEC-0092).
- **What the blotter keeps.** `oms-ui/frontend/src/services/rowStore.ts` replaces a row with whatever arrives (`put`). `endSnapshot` inserts the
  collected rows from last to first, so of two reads of one order the first, older one stays. `putOldest` never replaces a row.
- **The searches.** `OrderSpecifications` and `ExecutionSpecifications` accept a fixed list of fields and ignore others. `id` is not among them,
  although both responses contain it and it is the default sort. `FilterPredicates.number` already compares `Long` attributes.
- **The metamodel** says `filterable: false` for `id`; so does the list of shared filter cases (SPEC-0170).

Read: `framework/query-engine.md`, `domain/interfaces/query-api.md`, `architecture/context/streaming-service.md`,
`capabilities/real-time-streaming.md`, SPEC-0169's and SPEC-0170's designs.

## Approach

**1. oms-core: `id` as a filter.** `"id"` joins the number fields in `OrderSpecifications` and in `ExecutionSpecifications.FILTERABLE`. All comparisons
come with it. The entitlement and the other filters are combined with it as with any field.

**2. oms-streaming-service: read on from the last row.** One private method replaces the two paging loops:

```java
/** Reads pages of at most pageSize rows, each older than the last row of the one before, until limit rows or the end. */
private <T> Flux<T> rowsFrom(Mono<Page<T>> first, int pageSize, int limit, Function<Long, Mono<Page<T>>> olderThan)

/** One page of a search: its rows, the ids of its first and last row, and how many rows matched that request. */
private record Page<T>(List<T> rows, Long firstId, Long lastId, long matching) {}
```

- Every request asks for `page=0`; from the second on it adds `id__lt=<lastId>`. A page is followed by another when `matching` is greater
  than its number of rows and fewer than `limit` rows have been read.
- A following page whose `firstId` is not below the `lastId` before it means that oms-core ignored the filter. The snapshot then ends
  with `IllegalStateException("oms-core does not support reading on by id; deploy it first")`. The same goes for a page without ids that
  should be followed.
- The number for `SNAPSHOT_END` is `matching` of the first page, as today.

```mermaid
sequenceDiagram
  participant S as streaming service
  participant Q as oms-core search
  S->>S: attach live, hold its events
  S->>Q: page=0, size=500, sort=id,DESC
  Q-->>S: ids 1200…701, 1200 matching
  S->>Q: the same with id__lt=701
  Q-->>S: ids 700…201, 700 matching
  S->>Q: the same with id__lt=201
  Q-->>S: ids 200…1, 200 matching
  S->>S: SNAPSHOT_END (1200), then the held live events that are newer
```

**3. oms-ui: a row never goes back.** `services/rowId.ts` gets `rowVersionOf(domainObject, row)`: an order's `eventId`, a fill's `orderVersion`,
nothing when it has none. `RowStore` takes a function `versionOf` in its constructor. One rule, used by all three ways in:

| Way in | Row not held | Held, and the arriving version is lower or the same | Held, and newer, or one of the two has no version |
|---|---|---|---|
| `put` (live) | added | ignored | replaced, becomes the most recently updated |
| `endSnapshot` | added | ignored | replaced |
| `putOldest` (late snapshot row) | added at the oldest end if there is room | ignored | newer: replaced in place; without a version: ignored, as today |

So a row read twice ends in its newer version, whichever page came first.

**Why nothing is lost.** An order that changes before its page is read arrives in the page in its new state; the held live event is not newer and
is dropped. One that changes afterwards arrives live with a higher version. One created meanwhile has a higher id than every page still
to come, and arrives live.

## Contract Changes

`oms-query-api.yml`, additive, version 3.6.0. In the general description, and accordingly in the paragraph of the execution search:

```yaml
    Filterable fields:
      - Numeric: id, price, orderQty, cashOrderQty
    …
    Reading a large result:
      - Pages by number shift when rows enter or leave the result between two requests. To read every row
        once, keep `sort=id,DESC` and `page=0`, and ask for the rows after the last one read with
        `id__lt=<its id>` (SPEC-0173). `totalElements` then counts the rows still to come.
```

No schema, parameter or generated class changes: filters are free query parameters. Avro: none.

## Data & Persistence

None — the primary keys of `orders` and `executions` serve `id < ? … order by id desc`.

## Events & Messaging

None — no topic, message or stream event changes.

## Domain, State & Orchestration

- The id is not a field of the live filter. A subscription that filters on it is refused (SPEC-0170), and the Filter Builder does not offer it.
- A malformed `id__lt` is ignored by the search like any malformed number. The service only sends ids it was given.
- When the snapshot ends with the error of step 2, the log has one ERROR line and the subscriber's stream ends with its text.

## Alternatives & Decisions

- **D1 — Read on by id, not by page number.** One database transaction over all pages would hold a connection for each subscriber (rejected in
  the proposal). Sorting by time would need a tie-breaker and changes when an order changes.
- **D2 — No new endpoint or parameter such as `after`.** The id as an ordinary filter needs no new rule in the search and is in the response.
- **D3 — `totalElements` is still counted on every page**, as today. It is how the service knows whether to go on, so a full last page causes no
  empty request.
- **D4 — A row of the same version is ignored in the blotter.** For an order it is the same state. For a fill it matters: after a bust the stored
  row keeps the version of the event that applied it, so a repeated live event of the original fill has that same version and must not
  bring the fill back.
- **D5 — Versions are compared for rows the blotter holds.** For a row that was evicted nothing is remembered, so an old event can show it again until
  its next change. Remembering 100,000 versions for that is not worth it.
- No new dependency and no build change.

## Risks & Mitigations

- **The streaming service is deployed first.** Snapshots of more than 500 rows then fail with a clear error instead of reading on without end.
  The deployment order is in the README and the release note of the commit.
- **An order without a version** (none are written today) behaves as before the ticket.
- **Rows with equal ids** do not exist; `id` is the primary key.

## Test Strategy

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit | `OmsQueryClientTest#aRowThatLeavesBetweenPagesMovesNoOther` | a stub over a list that changes between two requests: the other 1,199 orders, each once |
| AC-2 | unit | `OmsQueryClientTest#rowsCreatedMeanwhileAreNotReadTwice`; `KafkaEventStreamProviderTest#anOrderCreatedDuringTheSnapshotArrivesLive` | no id twice; the new order comes after `SNAPSHOT_END` |
| AC-3 | unit, component | `KafkaEventStreamProviderTest#changesBeforeAndAfterItsPageAreBothShown`; `StreamingBlotter.test.tsx` "an order read twice shows its newer version" | the last version wins in the service and in the grid |
| AC-4 | unit | `rowStore.test.ts` "a row never goes back to an older version" (live, snapshot, late row; orders and fills), "a row of the same version is ignored", "a row without a version is replaced"; `rowId.test.ts` "the version of an order and of a fill" | 4 after 5 ignored, 6 shown |
| AC-4 | component | `StreamingBlotter.test.tsx` "a repeated older event changes nothing in the grid" | for an order and for a fill |
| AC-5 | unit | `OmsQueryClientTest#fillsStoredMeanwhileMoveNoPage` | 1,200 fills, each once |
| AC-6 | unit | `OmsQueryClientTest#fetchOrderSnapshot_stopsAtLimitAndReportsMatching` (changed), `#aLimitWithinASecondPageAsksTwice` | 700 newest, 1,200 matching, two requests |
| AC-7 | unit | `OmsQueryClientTest#anOmsCoreWithoutTheFilterEndsTheSnapshot` | the error after the second request, for both searches |
| AC-8 | integration (PostgreSQL) | `OrderSpecificationsIntegrationTest#olderThanAnId`, `ExecutionSearchIntegrationTest#olderThanAnId`; `QueryEntitlementIntegrationTest#readingOnByIdStaysWithinTheEntitlement` | only older, matching, entitled rows, and their count |
| AC-8 | integration (query profile) | `QueryProfileIntegrationTest#readsOnById` | the query service gives the same rows as oms-core |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | `oms-query-api.yml` in oms-contracts only |
| P-02 | Specification before code, generated models only | comply | The contract comes first; no model changes |
| P-03 | Never edit generated code | n/a | No generated file is touched |
| P-04 | Contracts evolve compatibly | comply | Additive; an older client is not affected, and the wrong deployment order ends with an error (AC-7) |
| P-05 | Every state change is recorded in the event log | n/a | No order state changes |
| P-06 | Kafka only through the transactional outbox | n/a | Nothing is published |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | comply | Versions decide in the blotter; no rule on the server changes |
| P-09 | Commands and queries stay separate | comply | Only the query side changes; it stays read-only |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No state transition changes |
| P-11 | Layering and conventions | comply | Same classes and layers as the other filter fields |
| P-12 | Jackson 3 only | n/a | No JSON code changes |
| P-13 | Errors and validation follow the framework specs | comply | Search errors are unchanged; the stream ends with an RSocket error |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | See Test Strategy; each test is written first |
| P-15 | Observability | comply | The snapshot log lines stay; one ERROR line for an oms-core that is too old |
| P-16 | Security | comply | The entitlement is applied to every page as before (AC-8); ids are already in the responses |
| P-17 | Simplicity and dependencies | comply | No library; two paging loops become one |
| P-18 | Modules build standalone | comply | Consumers of oms-contracts are checked by `spec verify` |
| P-19 | Documentation follows behaviour | comply | See Knowledge Base Updates |

## Knowledge Base Updates

- `framework/query-engine.md`: the id as a filter, and how to read a large result.
- `domain/interfaces/query-api.md`: version 3.6.0.
- `architecture/context/streaming-service.md`: how the snapshot reads on; oms-core first when deploying.
- `capabilities/real-time-streaming.md`: what a snapshot contains when orders change meanwhile; versions in the blotter.
- `ui/admin-ui.md`: a row never goes back. `oms-streaming-service/README.md`: deployment order. `log.md`: one entry.
