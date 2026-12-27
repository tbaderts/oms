# Proposal — SPEC-0173: Keep snapshot rows consistent while paging

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

A snapshot of more than 500 rows can miss orders, or show an old state, when orders change while it is
read. The snapshot is read from the search in pages of 500, by page number, newest first.

- **A row is skipped.** When an order leaves the filter between two pages, the rows behind it move up
  by one, and the first row of the next page is never read. The order is missing until its next event.
- **A row is read twice.** When an order is created between two pages, the last row of a page is read
  again on the next one, perhaps in a newer version. `RowStore` keeps the first, older read. The service
  has noted the newer version as shown, so it drops the live update that would correct the row.
- **An old event can win.** `RowStore` replaces a row with whatever arrives. A live event delivered
  again after a newer one puts the old state back. SPEC-0149 stops this for orders in the service, but
  not for fills, and not after a restart of the service.

It needs a busy market and many matching orders, which is when a trader depends on the blotter. If
nothing is done, an order can be missing from a list of working orders with no sign of it.

Related pages: [Streaming Service](../../../oms-knowledge-base/architecture/context/streaming-service.md),
[Query Engine](../../../oms-knowledge-base/framework/query-engine.md).

## What Changes

- **The snapshot continues from the last row it read, not from a page number.** Changes in rows already
  read no longer shift the ones still to come. This holds for orders and for fills.
- **The query API can be asked for rows older than a given one**: both searches accept a filter on the
  storage id, which they already return and sort by (additive).
- **The blotter never replaces a row with an older version**, wherever the older one comes from: a
  snapshot page, a late snapshot row or a repeated live event.
- **The number of matching rows** still comes from the first page.

## Scope

### In scope

- The snapshots of `orders.stream` and `executions.stream`.
- The version check in the blotter's row store, for orders and fills.

### Out of scope

- **Paging in History.** A user turning pages by number may still see a row twice; that is usual for a
  list that changes, and every page is right when it is read.
- **One database snapshot for all pages.** The snapshot need not show a single moment: live events
  received since the subscription bring every row up to date.
- **Rows that leave the filter after they were read:** SPEC-0169.
- **The order in which the grid shows rows.**

## Acceptance Criteria

- **AC-1** — Given 1,200 matching orders, when one of the first 500 leaves the filter after the first
  page was read, then the snapshot still contains every one of the other 1,199 orders once.
- **AC-2** — Given 1,200 matching orders, when new matching orders are created after the first page was
  read, then no order is in the snapshot twice, and each new order arrives as a live event after
  `SNAPSHOT_END`.
- **AC-3** — Given an order that changes while the snapshot is read, once before and once after its page
  is read, when the snapshot has ended, then the blotter shows the version after the last change.
- **AC-4** — Given a blotter that shows an order at version 5 or a fill at order version 5, when a
  snapshot row or a live event with version 4 of the same row arrives, then the row stays at version 5;
  when version 6 arrives, then it is shown.
- **AC-5** — Given 1,200 fills of which the first page has been read, when further fills are stored,
  then the execution snapshot contains each of the 1,200 once.
- **AC-6** — Given a snapshot limit of 700 and 1,200 matching orders, when a client subscribes, then it
  gets the newest 700, `SNAPSHOT_END` says 1,200, and oms-core has been asked for two pages, as today.
- **AC-7** — Given an oms-core that ignores the new filter (an older version) and answers with the same
  page again, when the snapshot is read, then the stream ends with an error and does not ask without end.
- **AC-8** — Given the searches for orders and for executions, when they are called with a storage id as
  an upper bound together with other filters and an account entitlement, then they return only older,
  matching, entitled rows; and the query service on the replica gives the same answer.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-contracts, oms-core, oms-streaming-service, oms-ui, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | `oms-query-api.yml`: `id` as a filter field with comparisons, for `/search` and `/executions/search` (additive). Avro: none |
| Data (tables, migrations) | None. The primary key serves the new condition |
| Events / Kafka topics | None |
| Consumers (oms-ui, downstream) | oms-core must be deployed before the streaming service (AC-7 covers the wrong order). The metamodel does not offer the storage id as a filter |
| Knowledge base | `framework/query-engine.md`, `domain/interfaces/query-api.md`, `architecture/context/streaming-service.md`, `capabilities/real-time-streaming.md` |

## Open Questions

- [resolved] Page by id, or read all pages in one database transaction? → by id, as the ticket suggests.
  A transaction across HTTP requests would hold a connection for each subscriber.
- [resolved] Can an order be missed whose id is lower but which was committed later than the page was
  read? → it arrives as a live event, because the live part is attached before the first page is read.
