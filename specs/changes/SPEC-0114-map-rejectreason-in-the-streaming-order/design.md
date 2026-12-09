# Design — SPEC-0114: Map rejectReason in the streaming order conversion

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

oms-streaming-service builds its own `org.example.streaming.model.OrderDto` from two sources:

- **Live** — `mapper/OrderMessageMapper#toOrderDto(OrderMessage)` maps the Avro message from
  `oms_orders`. It sets `rejectReason(msg.getRejectReason())`, `eventId(msg.getEventId())` and
  `sequenceNumber(msg.getEventId())`. Covered by `OrderMessageMapperTest#mapsRejectReason`.
- **Snapshot** — `service/KafkaEventStreamProvider#convertQueryDtoToOrderDto(query OrderDto)`
  (private, around line 270) maps each row of `OmsQueryClient.OrderSnapshot.rows()`. It sets
  `eventId(queryDto.getEventVersion())` but neither `rejectReason` nor `sequenceNumber`. Its result
  goes to `OrderEvent.fromOrder(order, SNAPSHOT)`, which copies `order.getEventId()` and
  `order.getSequenceNumber()` onto the event.

The query `OrderDto` (`oms-contracts/src/main/openapi/oms-query-api.yml`, schema `OrderDto`) already
has `rejectReason` (string, maxLength 255) and `eventVersion` (int64). The streaming `OrderDto`
already has `rejectReason` and `sequenceNumber`, and `streamedFields.json` / `StreamedFieldsTest`
already list `rejectReason`.

Closest example: SPEC-0094's `notices` mapping in the same method, and its test
`KafkaEventStreamProviderTest#convertsQueryNotices`, which drives a mocked `OmsQueryClient` snapshot
through `getOrderEventStream(... includeSnapshot(true) ...)` and asserts on `event.getOrder()`. The
execution snapshot sets `sequenceNumber` from `orderVersion` (`OmsQueryClient`, around line 214),
the pattern this change follows for orders.

Read: `capabilities/real-time-streaming.md`, `capabilities/functional-requirements/FR-012-expose-reject-reason.md`,
SPEC-0094 design (`specs/archive/SPEC-0094-…/design.md`).

## Approach

Two builder lines are added to `KafkaEventStreamProvider#convertQueryDtoToOrderDto`, nothing else
in production code:

```java
        return OrderDto.builder()
                .eventId(queryDto.getEventVersion())
                // Same as live orders, whose sequenceNumber is their eventId (OrderMessageMapper).
                .sequenceNumber(queryDto.getEventVersion())
                ...
                .text(queryDto.getText())
                .rejectReason(queryDto.getRejectReason())
                .notices(...)
```

| What Changes (proposal) | Where |
|---|---|
| Snapshot orders carry `rejectReason` | `convertQueryDtoToOrderDto`: `.rejectReason(queryDto.getRejectReason())`, a straight copy, null stays null |
| Snapshot orders and their `SNAPSHOT` events carry `sequenceNumber = eventId` | `convertQueryDtoToOrderDto`: `.sequenceNumber(queryDto.getEventVersion())`; `OrderEvent.fromOrder` already copies it to the event |

```mermaid
sequenceDiagram
  participant UI as oms-ui blotter
  participant P as KafkaEventStreamProvider
  participant Q as OmsQueryClient (oms-core Query API)
  UI->>P: orders.stream (includeSnapshot)
  P->>Q: fetchOrderSnapshot
  Q-->>P: query OrderDto rows (rejectReason, eventVersion)
  P->>P: convertQueryDtoToOrderDto (+rejectReason, +sequenceNumber)
  P-->>UI: SNAPSHOT events, SNAPSHOT_END, then live UPDATEs
```

The `.toInstant()` calls and every other line of the method stay as they are. The method stays
private and inline (no extraction to a mapper class; see Alternatives).

## Contract Changes

None — the query `OrderDto.rejectReason` / `eventVersion` and the streaming `OrderDto.rejectReason`
/ `sequenceNumber` all exist. No OpenAPI, Avro or RSocket payload shape changes; two fields that were
always null on snapshot events now have values.

## Data & Persistence

None — oms-streaming-service has no database and this ticket does not touch oms-core.

## Events & Messaging

None on Kafka: no topic, message or consumer change. On the RSocket `orders.stream` route, `SNAPSHOT`
events now carry `order.rejectReason` and `sequenceNumber` / `order.sequenceNumber`. Deduplication
of live events against the snapshot still uses `eventId` only (unchanged); `sequenceNumber` is not
used for ordering or deduplication anywhere in the service.

## Domain, State & Orchestration

None — no state transition, task, validation or error response. `rejectReason`'s meaning (latest
venue refusal, cleared by a new cancel/replace request) is owned by oms-core and is passed through
unchanged.

## Alternatives & Decisions

- **Decision: add the two lines to the existing private method.** Alternative: move the snapshot
  conversion into a MapStruct mapper or into `OrderMessageMapper` so both paths share one class.
  Rejected for this ticket: the two sources have different types (Avro enums vs generated query
  enums, `Instant` vs offset times), the method already has tests through the provider, and the
  proposal limits scope to the two missing fields (P-17). The parity test (AC-3) guards the two
  paths against drifting apart on these fields instead.
- **Decision: `sequenceNumber = eventVersion`.** Alternatives: the query `txNr` (same value, but
  documented as "prefer eventVersion" and 0 rather than absent before the first event), or leave it
  null. Rejected: `eventVersion` is what live orders use (`eventId`) and what the snapshot already
  uses for `eventId`, so the two fields stay equal on both paths.
- **Decision: no default for a null `rejectReason`.** Pass null through, as the live mapper does
  (AC-2).
- No new dependency or build change.

## Risks & Mitigations

- **A test or UI code relied on null `sequenceNumber` on snapshot events.** `grep` finds no oms-ui use
  of `order.sequenceNumber`; `FilterService` treats it as an ordinary filterable field. AC-5 runs the
  whole module's `check`, so an existing test depending on it would fail.
- **The two conversions drift again** when a field is added later. Mitigated for these fields by the
  AC-3 parity test; the general drift (`avgPx`, `securityType`) is recorded in the proposal's out of
  scope for follow-up tickets.
- **Length/format of `rejectReason`.** It is already bounded (255) by the query contract and shown as
  text by the UI; no new risk.

## Test Strategy

All tests are unit tests in `oms-streaming-service/src/test/java/org/example/streaming/service/KafkaEventStreamProviderTest.java`
(JUnit 5, Mockito, `StepVerifier`), following `convertsQueryNotices`: mock `OmsQueryClient`, return
`orderSnapshot(...)` with rows built by `snapshotOrder(...)` plus the fields under test, subscribe
with `StreamFilter.builder().includeSnapshot(true).build()` and `ALL_ACCOUNTS`. Each is written
first and fails before the change (AC-1, AC-3, AC-4 fail; AC-2 passes before and after, as the
guard against a placeholder default).

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit | `KafkaEventStreamProviderTest#snapshotCarriesRejectReason` (new) | Snapshot row `snapshotOrder("A", 2L).state(State.REJ).rejectReason("Unknown symbol ZZZZ")`; the first event is `SNAPSHOT` for A with `getOrder().getRejectReason()` = "Unknown symbol ZZZZ" and `getOrder().getState()` = "REJ". |
| AC-2 | unit | `KafkaEventStreamProviderTest#snapshotWithoutRejectReasonHasNone` (new) | Snapshot row `snapshotOrder("B", 1L)` with no `rejectReason`; `getOrder().getRejectReason()` is null. |
| AC-3 | unit | `KafkaEventStreamProviderTest#snapshotAndLiveAgreeOnRejectReasonAndSequence` (new) | Query row A (eventVersion 5, REJ, rejectReason "Unknown symbol ZZZZ") streamed as snapshot; `OrderMessage` A (eventId 5, State.REJ, same rejectReason) through `new OrderMessageMapper().toOrderDto(...)`; `rejectReason` and `sequenceNumber` are equal on the two streamed `OrderDto`s (and equal "Unknown symbol ZZZZ" / 5). |
| AC-4 | unit | `KafkaEventStreamProviderTest#snapshotSequenceNumberIsTheEventVersion` (new) | Rows `snapshotOrder("A", 7L)` and `snapshotOrder("B", null)`; event A has `getSequenceNumber()` 7 and `getOrder().getSequenceNumber()` 7; event B has both null. |
| AC-5 | unit (module build) | `cd oms-streaming-service && ./gradlew check` | Whole module green, including the unchanged `snapshotDeduplicatesLiveEventsPerOrderByVersion`, `convertsQueryNotices`, `StreamedFieldsTest`, `liveEventsFilteredByEntitlement`, `OrderMessageMapperTest#mapsRejectReason`; `git diff` shows no existing test method changed. |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract touched; the module adds no openapi/avro sources |
| P-02 | Specification before code, generated models only | comply | Reads the generated query `OrderDto` getters that the spec already defines; no hand-written model |
| P-03 | Never edit generated code | comply | Only `KafkaEventStreamProvider.java` and its test change; nothing under `build/generated` |
| P-04 | Contracts evolve compatibly | n/a | No contract change; RSocket payload keeps its shape (fields were already present, now filled) |
| P-05 | Every state change is recorded in the event log | n/a | No order state change; read-side conversion only |
| P-06 | Kafka only through the transactional outbox | n/a | Nothing is published to Kafka |
| P-07 | Schema changes through new Liquibase changesets | n/a | No database in this module, no schema change |
| P-08 | Concurrency and idempotency are explicit | n/a | No new concurrency or consumer; snapshot/live deduplication on `eventId` unchanged |
| P-09 | Commands and queries stay separate | comply | The snapshot still comes from the Query API only |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No state transition |
| P-11 | Layering and conventions | comply | Change stays in the existing service method, follows the SPEC-0094 `notices` line beside it |
| P-12 | Jackson 3 only | comply | No new imports; no Jackson use added |
| P-13 | Errors and validation follow the framework specs | n/a | No new validation or error response |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Four new unit tests in `KafkaEventStreamProviderTest`, written before the two lines; AC-5 by the module `check` |
| P-15 | Observability | n/a | No new flow, log or metric; existing snapshot logging unchanged |
| P-16 | Security | comply | No secrets; entitlement unchanged (snapshot is read with the subscriber's token, live filtered by account) |
| P-17 | Simplicity and dependencies | comply | Two builder lines, no dependency or build change, no refactor (see Alternatives) |
| P-18 | Modules build standalone | comply | Only oms-streaming-service changes; verified by its own `./gradlew check` |
| P-19 | Documentation follows behaviour | comply | FR-012 notes the streamed snapshot carries `rejectReason`; real-time-streaming.md notes snapshot `sequenceNumber` |

## Knowledge Base Updates

- `oms-knowledge-base/capabilities/functional-requirements/FR-012-expose-reject-reason.md` — one
  sentence: the blotter stream carries `rejectReason` on snapshot orders as well as live ones
  (SPEC-0114); add `KafkaEventStreamProvider.java` to `sources`; bump `updated`.
- `oms-knowledge-base/capabilities/real-time-streaming.md` — in the deduplication paragraph, note
  that snapshot orders carry `sequenceNumber` equal to `eventId`, as live ones do (SPEC-0114).
- Run `node tools/okf-check/okf-check.mjs oms-knowledge-base` (0 errors).
