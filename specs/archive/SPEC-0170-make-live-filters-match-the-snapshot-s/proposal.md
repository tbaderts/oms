# Proposal — SPEC-0170: Make live filters match the snapshot's

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The same filter selects different rows in the snapshot and in the live stream. The snapshot is
filtered by oms-core's search in SQL, the live events by `FilterService` in Java, and the two were
written apart. FR-025 says the same filter model is used for both.

| Condition | Snapshot and History (search) | Live stream |
|---|---|---|
| orderQty = 100 | matches 100.0000 | compares text, never matches 100.0000 |
| transactTime = …00.000Z | matches the instant | compares text, does not match |
| symbol = intc | exact, no match for INTC | ignores case, matches INTC |
| cashOrderQty > 0 | filters | field missing on the streamed order: every event is dropped |
| Unknown field | ignored: all rows | matches nothing, with a warning for every event |
| Two conditions with the same field and operator | only one is applied | both are applied |
| OR | sent as AND | OR |
| BETWEEN with only a lower bound | ignored: all rows | applied |
| Unknown enum value, unreadable number or time | mostly ignored: all rows | matches nothing |
| `%` or `_` in "Contains" | a wildcard in the order search | a literal character |
| execType of a busted fill | the type the fill was stored with | the type of the bust (H) |

A trader sees rows in the snapshot whose updates never arrive, or live rows a reload removes. Nothing
on the screen says which half is right. Fixing SPEC-0169 without this would make it worse: a live
event that wrongly fails the filter would then remove the row.

Related pages: [FR-025](../../../oms-knowledge-base/capabilities/functional-requirements/FR-025-filter-streams.md),
[Query Engine](../../../oms-knowledge-base/framework/query-engine.md).

## What Changes

**One meaning for each condition**, in the snapshot, in History and live:

- **Numbers** compare by value: 100 equals 100.0000.
- **Times** compare as instants in milliseconds, whatever the number of decimals written. The Kafka
  messages carry milliseconds, the database keeps finer times.
- **Text equals** is exact, case included. This is what the search does today, so the live stream changes.
- **Contains** ignores case and takes the text literally. A `%` at the start or end is dropped, as the
  execution search does today; any other `%` or `_` is an ordinary character.
- **Between** includes both bounds and may have only one of them.
- **Several conditions** all apply, also two with the same field and operator.
- **`cashOrderQty`** is carried on the streamed order (it is already on `oms_orders`), so it filters live.
- **`execType`** means the type the fill was stored with, also after a bust or a correction.

**A subscription that cannot be evaluated the same way on both sides is refused.** The stream ends
with an error that names the condition and the reason, before any row is sent, and the blotter shows it:

- a field the search cannot filter on, an unknown field, or an operator its type does not have;
- an empty value, a value that is not a number, a time or a value of the enum;
- **BREAKING** for ad-hoc RSocket clients: OR over several conditions, and the fields that only the live
  side knew (`text`, `exDestination`, `timeInForce`, `stopPx`, `cumQty` of an order and others).
  oms-ui sends neither.

**The query API gets one addition:** a filter parameter given more than once applies every value (AND).
Today only the first is used.

## Scope

### In scope

- Order and execution filters in the search, the snapshot request, the live stream and what the UI sends.
- One shared set of cases (condition, row, expected answer) that runs against the search on
  PostgreSQL and against the live filter.
- The filter tables in the service's README, FR-025 and the Query Engine page.

### Out of scope

- **Several values for one field:** SPEC-0175.
- **Saving and restoring a filter:** SPEC-0171.
- **Refusing unknown or malformed filters in the query API.** Its contract says they are ignored, and
  other clients may rely on that. The stream checks before it asks.
- **More filterable fields in the search.** A field that is refused today can be added later on both sides.
- **OR in the search.** Nothing sends it.

## Acceptance Criteria

- **AC-1** — Given the shared set of cases with every operator on every kind of field (text, number,
  time, enum), for orders and for executions, when it runs against the search on PostgreSQL and against
  the live filter, then both give the expected answer for every case.
- **AC-2** — Given an order of quantity 100 and an open subscription with orderQty = 100, when a live
  update of the order arrives with 100.0000, then it is sent; and the same holds for transactTime
  equal to the order's time, in the format the UI sends.
- **AC-3** — Given two conditions with the same field and operator (symbol contains "A", symbol contains
  "B"), when the filter is used in History, in the snapshot and live, then only rows that meet both
  are returned.
- **AC-4** — Given a Between with only a lower or only an upper bound, applied in the Filter Builder,
  when it is used in History, in the snapshot and live, then that bound applies in all three.
- **AC-5** — Given an order with a cash quantity and the filter cashOrderQty > 0, when the order
  changes, then the live stream sends the update.
- **AC-6** — Given a fill and a filter on its stored execType, when the fill is busted, then the live
  stream still treats it as matching, as the search does after the bust.
- **AC-7** — Given a subscription with an unknown field, a field the search does not filter on, an
  operator its type does not have, an unreadable value, or OR over two conditions, when it is
  requested, then the stream ends with an error that names the condition, no row and no request to
  oms-core has been sent, and one warning is logged.
- **AC-8** — Given a blotter whose filter is refused, when the error arrives, then the blotter shows
  the reason, and a valid filter applied next loads its rows.
- **AC-9** — Given every field the metamodel marks as filterable for orders and executions, when the
  lists are compared in a test, then the live stream accepts exactly the fields the search accepts from
  that list, with the same operators.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-contracts, oms-core, oms-streaming-service, oms-ui, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | `oms-query-api.yml`: a repeated filter parameter applies every value; `like` takes its text literally (both additive in the description). Avro: possibly one optional field on `Execution` for the stored execType (AC-6), decided in the design |
| Data (tables, migrations) | None |
| Events / Kafka topics | `oms_executions` possibly gets the optional field above |
| Consumers (oms-ui, downstream) | oms-ui sends one-sided ranges and repeated conditions completely. **BREAKING** for ad-hoc RSocket clients that use OR or the fields named above |
| Knowledge base | FR-025 (without OR), `framework/query-engine.md`, `domain/interfaces/query-api.md`, `capabilities/real-time-streaming.md`; README of oms-streaming-service |

## Open Questions

- [resolved] Does "equals" on text ignore case? → recommendation: no, exact in both. It keeps the
  search and its indexes as they are, and "Contains" already ignores case for a trader who types intc.
  The alternative is to ignore case in both, which changes the query API for every client.
- [resolved] What happens to OR? → recommendation: refused, and taken out of FR-025. The search has no
  OR and no client sends one. Supporting it would mean a new filter language in the query API.
- [resolved] What about fields only the live side can filter on? → refused, for the same reason. The
  alternative is to add each to the search.
- [resolved] May a live-only subscription (no snapshot) use more? → no. One rule is easier to explain,
  and a subscription often becomes one with a snapshot at the next reconnect.
