# Proposal — SPEC-0114: Map rejectReason in the streaming order conversion

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The trade blotter gets orders from oms-streaming-service in two ways: a snapshot read from the
oms-core Query API when it subscribes, then live `OrderMessage`s from `oms_orders`. The two are
converted into the streaming `OrderDto` by different code:

- live: `OrderMessageMapper#toOrderDto` maps `rejectReason` (since SPEC-0003, FR-012);
- snapshot: `KafkaEventStreamProvider#convertQueryDtoToOrderDto` does not, although the query
  `OrderDto` has `rejectReason` (`oms-query-api.yml`) and the streaming `OrderDto` has the field.

So a rejected order that the blotter loads from the snapshot shows an empty "Reject Reason" in the
detail panel (`DetailPanel.tsx`), while the same order shows it when it arrives live. A rejected
order is final and gets no further live update, so after a reload or a new subscription its reason
is gone for good on the blotter. Traders and operations cannot see why an order was refused without
going to the Query API. SPEC-0094 found the gap while adding `notices` to the same method and left it
as a follow-up.

Comparing the two conversions field by field shows one more snapshot-only gap: `sequenceNumber`.
Live orders carry `sequenceNumber = eventId`; snapshot orders leave it null, so the snapshot
`OrderEvent.sequenceNumber` is null too and the filterable `sequenceNumber` field never matches a
snapshot row. The execution snapshot already sets `sequenceNumber` from `orderVersion`
(`OmsQueryClient`), so orders are the odd one out. It is fixed here because it is the same kind of
gap in the same method.

## What Changes

- Snapshot orders streamed to the blotter carry `rejectReason` from the Query API's
  `OrderDto.rejectReason`, as live orders carry it from `OrderMessage.rejectReason`.
- Snapshot orders, and their `SNAPSHOT` `OrderEvent`s, carry `sequenceNumber` equal to their
  `eventId` (the Query API's `eventVersion`), as live orders do.
- No contract, schema, topic or UI change. Not breaking: both fields already exist on the streaming
  `OrderDto` and are already sent (as null) to oms-ui.

## Scope

### In scope

- `KafkaEventStreamProvider#convertQueryDtoToOrderDto` in oms-streaming-service: map `rejectReason`
  and `sequenceNumber`.
- Unit tests in `KafkaEventStreamProviderTest` for both, including a rejected order from the query
  snapshot carrying its `rejectReason`, and a parity test against `OrderMessageMapper`.
- A one-line note in FR-012 that the streamed snapshot carries `rejectReason` too.

### Out of scope

- **`avgPx` on streamed orders.** Neither conversion maps it (the query `OrderDto` and `OrderMessage`
  both have it, and the blotter lists it), so it is blank on every streamed order, live or snapshot.
  Fixing it only in the snapshot would make each live update blank it again; it needs both mappers
  and its own ticket.
- **`securityType` source mismatch.** Live orders fill the streaming `securityType` from
  `OrderMessage.securityDesc` (the Avro message has no `securityType`); snapshot orders fill it from
  the query `securityType`. Which one is meant is a separate question for its own ticket.
- Other `OrderMessage` / query fields that the streaming `OrderDto` does not have at all (e.g.
  `placeQty`, `pendingOrderQty`, SLA timestamps). Adding streamed fields is a feature, not this fix.
- Any change to `rejectReason`'s meaning, clearing rules or to `notices` (SPEC-0094).
- oms-core, oms-contracts and oms-ui.

## Acceptance Criteria

- **AC-1** — Given the Query API snapshot holds a `REJECTED` order with `rejectReason`
  "Unknown symbol ZZZZ", when a client subscribes to the order stream with `includeSnapshot`, then the
  `SNAPSHOT` event for that order has `order.rejectReason` "Unknown symbol ZZZZ" (unit test in
  `KafkaEventStreamProviderTest`).
- **AC-2** — Given a snapshot order whose `rejectReason` is null, when it is streamed, then its
  `order.rejectReason` is null (no default or placeholder text).
- **AC-3** — Given a rejected order as a Query API `OrderDto` and as an `OrderMessage` with the same
  `rejectReason` and event version, when the first is streamed as a snapshot row and the second is
  converted by `OrderMessageMapper`, then the two streamed orders have equal `rejectReason` and
  equal `sequenceNumber`.
- **AC-4** — Given a snapshot order with `eventVersion` 7, when it is streamed, then the `SNAPSHOT`
  event's `sequenceNumber` and its `order.sequenceNumber` are both 7; given a snapshot order with no
  `eventVersion`, both are null.
- **AC-5** — Given the existing streaming tests (snapshot deduplication by version, notices,
  `StreamedFieldsTest`, entitlement), when `./gradlew check` runs in oms-streaming-service, then it
  passes with no existing test changed.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-streaming-service |
| Contracts (OpenAPI / Avro) | none; both fields already exist in the query `OrderDto` and the streaming `OrderDto` |
| Data (tables, migrations) | none |
| Events / Kafka topics | none; RSocket `orders.stream` snapshot events now carry `rejectReason` and `sequenceNumber` values instead of null |
| Consumers (oms-ui, downstream) | oms-ui blotter shows the reject reason on snapshot-loaded orders; no oms-ui code change |
| Knowledge base | `capabilities/functional-requirements/FR-012-expose-reject-reason.md` (snapshot streaming carries it) |

## Open Questions

- [resolved] Fix the other fields missing from the snapshot conversion here? → assumption: only the
  snapshot-only gaps (`rejectReason`, `sequenceNumber`), which are cheap and reversible. `avgPx`
  (missing on both paths) and the `securityType`/`securityDesc` mismatch are listed out of scope for
  their own tickets.
- [resolved] Should `sequenceNumber` on a snapshot order be the `eventVersion` or something else? →
  assumption: `eventVersion`, the same value as `eventId`, because live orders use `eventId` and the
  execution snapshot uses `orderVersion` the same way.
- [deferred] Raise follow-up tickets for `avgPx` and `securityType` → for the requester to decide;
  safe to defer because this ticket changes neither field.
