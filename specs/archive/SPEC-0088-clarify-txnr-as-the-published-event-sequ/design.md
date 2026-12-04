# Design — SPEC-0088: Clarify txNr as the published event sequence

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

The sequence already exists (SPEC-0027). This is the path it takes today:

- **Entity.** `oms-core/src/main/java/org/example/common/model/Order.java`: `txNr` is the version of
  the order's latest event, with Javadoc to that effect. Only `OrderEventAppender` sets it.
- **Event log and outbox.**
  `oms-core/src/main/java/org/example/oms/service/OrderEventAppender.java`, lines 144–167:
  - `version = order.getTxNr() + 1`, then `order.setTxNr(version)`;
  - appends `order_events(order_id, version)`, which is unique;
  - stages outbox rows with `aggregateVersion = version` (lines 97, 208, 259).
- **Publication.** `OutboxPayloads` maps an `ORDER` row with
  `OrderMessageMapper.toOrderMessage(snapshot, row.getAggregateVersion())`, which sets
  `OrderMessage.eventId`. Execution rows carry the same number as `orderVersion` on `Execution`
  and `OrderExecution`.
- **Query side.**
  - `QueryOrderDtoMapper.toOrderDtoWithEventVersion` sets `eventVersion` from `txNr` (null for 0).
  - MapStruct maps `txNr` onto the query `OrderDto.txNr` by name.
- **Contracts today:**
  - `oms-contracts/src/main/avro/OrderMessage.avsc`: `eventId` is `["null","long"]` with **no doc**.
  - `Execution.avsc:128` and `OrderExecution.avsc:159`: `orderVersion` has a doc naming
    `order_events.version`.
  - `oms-query-api.yml` `OrderDto`: `txNr` has **no description**; `eventVersion` is documented.
- **Existing tests.** `oms-core/src/test/java/org/example/oms/integration/`:
  - `OrderVersionIntegrationTest` (SPEC-0027) covers most guarantees:
    - txNr = latest event version after each command;
    - the published eventIds as a **set**;
    - the concurrent-writer race;
    - txNr = eventVersion via `/api/query/search`.

    It checks no duplicates or order on the topic, and doesn't use `GET /orders/{orderId}`.
    `OrderVersionTwoInstanceIntegrationTest` extends it and reruns every method against two
    instances.
  - `OrderExecutionPublicationIntegrationTest` checks that `Execution.orderVersion` equals
    `OrderExecution.orderVersion`, but not that it equals the order message's `eventId`.
  - `ExecutionBustIntegrationTest#bustOfPartialFillRecomputesTheOrder` checks the bust's
    `Execution.orderVersion`, but not the order message's `eventId`.
- **Stale text:**
  - `CLAUDE.md` → Domain Model: "versioned with `txNr` for optimistic locking".
  - `oms-knowledge-base/architecture/concepts/state-store.md:35`: "versioned with `txNr`
    (optimistic locking)".
  - `oms-streaming-service/src/main/java/org/example/streaming/model/OrderEvent.java:28`: comment
    "Database event ID for deduplication".
- **Knowledge-base pages read:**
  - `domain/model/order.md` (accurate);
  - `domain/model/glossary.md` (the `txNr` row lacks the other names);
  - `domain/interfaces/message-api.md` (`eventId` described in the topic table).

**Closest example:** `OrderVersionIntegrationTest`, for the topic-reading and concurrent-pipeline
patterns. The new test class is its sibling, on the `AbstractOrderTreeIntegrationTest` base used by
`ExecutionBustIntegrationTest`. That base has `createDefaultOrder`, `ack`, `fillMarket`,
`postCommand`, `bustJson`, `events` and `awaitRecord`.

## Approach

The change is mostly documentation and tests. Production code changes only if a new test fails.

```mermaid
flowchart LR
  cmd[command] --> app[OrderEventAppender<br/>txNr+1 = version]
  app --> ev[(order_events.version)]
  app --> ob[(outbox.aggregate_version)]
  ob --> relay[OutboxRelay]
  relay --> om[oms_orders<br/>OrderMessage.eventId]
  relay --> ex[oms_executions / oms_order_executions<br/>orderVersion]
  app --> row[(orders.tx_nr)]
  row --> q[query API<br/>txNr = eventVersion]
```

Where each What-Changes bullet happens:

| What changes | Where |
|---|---|
| `eventId` / `orderVersion` docs | `OrderMessage.avsc`, `Execution.avsc`, `OrderExecution.avsc` (doc attributes only) |
| `OrderDto.txNr` description | `oms-query-api.yml` → `components.schemas.OrderDto.properties.txNr` |
| Sequence guarantees tested | New `oms-core/.../integration/PublishedEventSequenceIntegrationTest`; new `oms-contracts/.../contracts/SequenceFieldDocContractTest` |
| Docs | `CLAUDE.md`, `state-store.md`, `glossary.md`, `message-api.md`; the streaming `OrderEvent.java` comment |
| Fixes | Only if a test in the new class fails. They go into the write path the failure names, and are recorded below under Alternatives & Decisions |

## Contract Changes

Doc and description text only. No field, type, default, order or name changes.

**`oms-contracts/src/main/avro/OrderMessage.avsc`.** `eventId` gains a doc:

```json
{
  "name": "eventId",
  "type": [ "null", "long" ],
  "doc": "The order's transaction sequence: the order_events.version of the change this message publishes, equal to the order's txNr after it (SPEC-0027). Per order, it starts at 1 and rises by exactly 1 per published change, with no gaps and no repeats. Execution and OrderExecution messages of the same change carry it as orderVersion. Always set by the producer."
}
```

**`Execution.avsc` and `OrderExecution.avsc`.** `orderVersion` doc becomes:

```json
"doc": "The order's transaction sequence (order_events.version, the order's txNr) of the change this record publishes; equals the eventId of the OrderMessage of the same change."
```

**`oms-contracts/src/main/openapi/oms-query-api.yml`, `OrderDto`:**

```yaml
        txNr:
          type: integer
          format: int64
          description: >-
            The order's transaction sequence: the order_events.version of its latest change, 0
            before the first. Same value as eventVersion (which is absent at 0), as eventId on
            oms_orders and as orderVersion on the execution topics (SPEC-0027). Prefer eventVersion.
```

**Compatibility (P-04).** Avro `doc` is ignored by schema resolution and by Schema Registry
compatibility, and an OpenAPI description isn't part of the wire contract, so the change is
compatible both ways. The existing `OrderMessageCompatibilityTest`, `ExecutionCompatibilityTest`
and `OrderExecutionCompatibilityTest` keep passing against the `compat/` baselines.

**Generated classes.** The Avro classes' embedded `SCHEMA$` and the query `OrderDto` Javadoc
change. Incremental Avro generation leaves the embedded schema stale, so `oms-contracts` needs a
clean build (`./gradlew clean build`).

## Data & Persistence

None. `orders.tx_nr`, `order_events.version` and `outbox.aggregate_version` stay as they are, and
there is no migration.

## Events & Messaging

There are no new events or topics, and no shape change. The new test asserts these guarantees on
the existing `orders` (`oms_orders`), `oms_executions` and `oms_order_executions` topics:

- **Per-order ordering.** All three topics are keyed by `rootOrderId` (SPEC-0019), so one order's
  records share a partition. The test reads `eventId`s in **offset order** and expects
  `[1, 2, 3, 4]`; a set would hide duplicates and reordering.
- **Same number per change.** For one change, the `OrderMessage.eventId` equals the
  `orderVersion` on both execution topics.
- **No gaps, no repeats.**
  - Refused commands and lost races stage no outbox row. The whole transaction rolls back.
  - Relay redelivery may repeat a record. That's already documented as deduplicated on
    `(orderId, execId, orderVersion)` and `eventId`. The test reads one test run with no relay
    failure injected, so it expects each version exactly once.

## Domain, State & Orchestration

None. No transitions, tasks or validation rules change. The refused commands in AC-3 use paths
that already exist:
- `CheckExpectedVersionTask` for a stale `expectedVersion`;
- the state machine for an illegal transition (`OrderAcceptCmd` on an order that is already
  `LIVE`).

## Alternatives & Decisions

- **Decision: document and test; don't rename.** Alternatives:
  - rename everything to `version`: breaking under P-04 for every consumer of `oms_orders`, and for
    oms-ui and oms-streaming-service;
  - add a new `sequenceNumber` field alongside: a fifth name for the same number.

  Both were rejected. The approved proposal defers the rename.
- **Decision: one new integration test class, `PublishedEventSequenceIntegrationTest`.**
  Alternatives:
  - add methods to `OrderVersionIntegrationTest`: rejected, because
    `OrderVersionTwoInstanceIntegrationTest` extends it and would rerun the Kafka-reading tests
    against two instances, slower and with no added value for this AC set;
  - spread the assertions over `OrderExecutionPublicationIntegrationTest` and
    `ExecutionBustIntegrationTest`: rejected, because a reviewer couldn't find the sequence
    contract in one place.
- **Decision: the base class is `AbstractOrderTreeIntegrationTest`.** It already has the market
  order, ack, fill and bust helpers and `awaitRecord`. A small private `orderRecords(orderId,
  expectedCount)` helper reads the `orders` topic from the earliest offset into an offset-ordered
  list. It follows `OrderExecutionPublicationIntegrationTest.consumeUntil`.
- **Decision: AC-4 runs two fills through `ExecutionCommandProcessor` in parallel transactions.**
  It uses the same latch pattern as
  `OrderVersionIntegrationTest#concurrentFillsThroughThePipelineOneWaitsThenApplies`: fill A holds
  the order row lock, fill B waits, then applies. Rejected alternative: two Kafka fills sent
  back-to-back, which aren't guaranteed to overlap.
- **Decision: a new `SequenceFieldDocContractTest` in oms-contracts for AC-7.**
  - Avro docs are read through `getClassSchema().getField(..).doc()`.
  - The OpenAPI description is read from `/META-INF/oms-contracts/openapi/oms-query-api.yml`, the
    same way `ExecutionViewContractTest` reads it.
- **No new dependency or build change.**

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| Other tests' records on the shared topics | Every assertion filters by this test's order ids, as the existing topic tests do |
| An order with a child spreads over partitions | The test uses standalone orders, where the root is the order itself, so there is one key and one partition |
| Stale embedded Avro schema after a doc-only change | Plan runs `cd oms-contracts && ./gradlew clean build` before the consumer modules |
| A new test exposes a real sequence break | That is a production fix in scope (proposal). It gets an entry here, and the plan is reopened if the fix is larger than one write path |
| Concurrency test flakiness | Same latch-and-row-lock pattern as the existing, stable `OrderVersionIntegrationTest` test, with 15 s timeouts |

## Test Strategy

`PublishedEventSequenceIntegrationTest` (PESIT) is the new
`oms-core/src/test/java/org/example/oms/integration/PublishedEventSequenceIntegrationTest.java`.
`SequenceFieldDocContractTest` is the new
`oms-contracts/src/test/java/org/example/common/contracts/SequenceFieldDocContractTest.java`.

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | PESIT#lifecyclePublishesEventIdsOneToFourInOrder | create → ack → fill 300 of 1000 → fill 700. In offset order, the `orders`-topic eventIds for the order are `[1,2,3,4]`, equal the `order_events` versions, and the last equals `txNr` 4 |
| AC-2 | integration | PESIT#executionRecordsCarryTheOrderMessagesEventId | For each fill, `oms_executions` and `oms_order_executions` `orderVersion` equal the eventId of the `OrderMessage` with the same cumQty (versions 3 and 4) |
| AC-3 | integration | PESIT#refusedCommandsConsumeNoVersion | On a LIVE order at version n, send `OrderCancelRequestCmd` with `expectedVersion` n−1, then a second `OrderAcceptCmd`. Both are refused: event count, `txNr` = n and the order's outbox row count are unchanged. A following fill publishes eventId n+1, and the topic list is `[1..n+1]` with no duplicate |
| AC-4 | integration | PESIT#concurrentFillsPublishEachVersionOnce | Two fills in parallel transactions at version n. Events n+1 and n+2, final `txNr` n+2, and the `orders`-topic eventIds for the order are `[1..n+2]` with each exactly once |
| AC-5 | integration | PESIT#bustPublishesTheNextVersion | Order filled at version n; bust a fill. The `OrderMessage` with eventId n+1 and the `oms_executions` record with execType H both carry n+1, which equals `txNr` |
| AC-6 | integration | PESIT#getOrderReportsTxNrEqualToEventVersion | `GET /api/query/orders/{orderId}` after a fill: `$.txNr` == `$.eventVersion` == 3 |
| AC-7 | unit (contract) | SequenceFieldDocContractTest#eventIdAndOrderVersionDocsNameTheEventLogVersion, #queryTxNrIsDescribed; existing *CompatibilityTest classes | The docs of `OrderMessage.eventId`, `Execution.orderVersion` and `OrderExecution.orderVersion` contain `order_events.version`; the `OrderDto.txNr` description is non-empty and mentions `eventVersion`; `./gradlew check` passes |
| AC-8 | doc check | `node tools/okf-check/okf-check.mjs oms-knowledge-base`, plus grep in verification | No okf-check errors; the glossary `txNr` row names `eventId`, `orderVersion`, `eventVersion` and `aggregateVersion`; `CLAUDE.md` and `state-store.md` no longer say "for optimistic locking" alone |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | Only `oms-contracts/src/main/{avro,openapi}` files change |
| P-02 | Specification before code, generated models only | comply | Contract doc changes are the first task; no hand-written models |
| P-03 | Never edit generated code | comply | Regenerated by `./gradlew clean build`, not edited |
| P-04 | Contracts evolve compatibly | comply | Doc and description only; existing compatibility tests against `compat/` baselines stay green |
| P-05 | Every state change is recorded in the event log | comply | No new state change; the tests strengthen the event-log ↔ published-version link |
| P-06 | Kafka only through the transactional outbox | comply | No publishing code added; the tests read topics only |
| P-07 | Schema changes through new Liquibase changesets | n/a | No database schema change |
| P-08 | Concurrency and idempotency are explicit | comply | AC-3 and AC-4 test that refused and concurrent commands leave no gap or duplicate in `txNr` and the published sequence |
| P-09 | Commands and queries stay separate | comply | Query API only read (AC-6); no change to either path |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No transition or pipeline change |
| P-11 | Layering and conventions | comply | Test follows `OrderVersionIntegrationTest` and `ExecutionBustIntegrationTest` patterns and base class |
| P-12 | Jackson 3 only | comply | Contract test reads YAML the way existing contract tests do; no Jackson 2 data-binding imports |
| P-13 | Errors and validation follow the framework specs | n/a | No error or validation change |
| P-14 | Test first, every AC proven by an automated test | comply | Each AC maps to a named test above; AC-8 to okf-check plus a grep |
| P-15 | Observability | n/a | No new flow, log or metric |
| P-16 | Security | n/a | No input boundary or secret touched |
| P-17 | Simplicity and dependencies | comply | No new dependency; one test class per module; no renames |
| P-18 | Modules build standalone | comply | `./gradlew check` in oms-contracts and every consumer in `impacts` (Avro classes regenerate) |
| P-19 | Documentation follows behaviour | comply | Knowledge-base pages below plus `CLAUDE.md` |

## Knowledge Base Updates

- `domain/model/glossary.md`: the `txNr` row calls it the order's transaction sequence and names
  `eventId` and `orderVersion` (Kafka), `eventVersion` (APIs) and `aggregateVersion` (outbox).
- `architecture/concepts/state-store.md` (line 35): "versioned with `txNr`, the version of its
  latest event, published as `eventId`" instead of "(optimistic locking)" alone.
- `domain/interfaces/message-api.md`: a short "Order sequence" paragraph. It states the per-order
  guarantees that AC-1 to AC-5 test (starts at 1, +1 per change, shared by the order and execution
  messages of one change, no gaps from refusals or races), next to "Precision and versions".
- `domain/model/order.md`: cross-check only; it is already accurate.
- `CLAUDE.md` (not the knowledge base): the Domain Model line for Order.
- `oms-streaming-service/.../model/OrderEvent.java:28`: the comment becomes "The order's event-log
  version (OrderMessage.eventId), for deduplication".
