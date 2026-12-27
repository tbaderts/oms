# Design — SPEC-0142: Batch outbox relay reads and index event versions

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

All paths are under `oms-core/src/main/java/org/example/oms/` unless they start with another
folder.

- **`service/OutboxRelay.java`** drains the outbox. `drainBatch()` (line 299) claims up to
  `batchSize` rows with `OutboxRepository.claimPending`, groups them by topic and aggregate, asks
  `OutboxPayloads.resolve` for each row's record, sends each aggregate's rows one after the other
  (`chain`), and then calls `apply` (line 461). `apply` deletes each acknowledged row with
  `outboxRepository.delete(row)` (line 470) and records each failure on its row.
- **`service/OutboxPayloads.java`** builds the record of each row. A pointer row (no payload)
  names its order, version and, for an execution, its `execId`.
  - `snapshotOf` (line 126) runs `orderEventRepository.findByOrderIdAndVersion` once per distinct
    `(order, version)` of the batch; a small map already serves the two rows of one fill.
  - `executionOf` (line 142) runs `executionRepository.findByOrderIdAndExecId` once per execution
    row.
  - A row whose target is missing, or whose snapshot is of a newer schema version, gets a failed
    `Resolution`; the other rows are not affected.
- **The index.** Changelog `017-partition-order-events.yaml` created
  `idx_order_events_order_id ON order_events (order_id)` on the partitioned table, next to
  `(order_id, exec_id)`, `(order_id, command_id)`, `(correlation_id)` and `(time_stamp)`. Unique
  keys live in `order_event_keys`. An index on the parent is created on every partition, present
  and future.
- **Who reads by `order_id`.** `OrderEventRepository`: `findByOrderIdAndVersion` (the relay),
  `findByOrderIdOrderByVersionAsc` (replay), `findTopByOrderIdAndEventOrderByVersionDesc` and
  `findFirstByOrderIdAndVersionLessThanEqualOrderByVersionDesc`.
- **The batch size** is `kafka.outbox.batch-size` (`OUTBOX_BATCH_SIZE`, default 100) in
  `oms-core/src/main/resources/application.yml`, injected into the relay's constructor.
- **Tests that exist.** `OutboxRelayTest` (unit, mocks), `PointerOutboxIntegrationTest`,
  `OutboxClaimIntegrationTest`, `PartitionMaintenanceIntegrationTest`,
  `LiquibaseMigrationIntegrationTest`. `integration/SqlCounter.java` is a Hibernate statement
  inspector that `FillWriteSetIntegrationTest` uses to count sequence calls.

Closest example: the snapshot map in `OutboxPayloads.resolve` (SPEC-0105), which this change
extends from "one read per distinct key" to "one read per batch". Read:
`oms-knowledge-base/domain/model/outbox-message.md`, `domain/model/order-event.md` and
`architecture/patterns/kafka-messaging.md` (Producing).

## Approach

### 1. The index

A new changelog replaces the index (see Data & Persistence). No Java code changes for it: the
existing queries get the better access path from the planner.

### 2. One read per batch

`OutboxPayloads.resolve(rows)` becomes two passes.

- **Pass 1** collects the keys of the batch's pointer rows: the distinct `(orderId, version)` of
  ORDER and EXECUTION rows, and the distinct `(orderId, execId)` of EXECUTION rows. It then runs
  at most two queries:
  ```java
  // OrderEventRepository
  @Query(nativeQuery = true, value = """
      SELECT e.* FROM order_events e
      JOIN unnest(cast(:orderIds AS text[]), cast(:versions AS bigint[])) AS k(order_id, version)
        ON e.order_id = k.order_id AND e.version = k.version""")
  List<OrderEvent> findByOrderIdsAndVersions(@Param("orderIds") String[] orderIds,
                                             @Param("versions") Long[] versions);

  // ExecutionRepository
  @Query(nativeQuery = true, value = """
      SELECT x.* FROM executions x
      JOIN unnest(cast(:orderIds AS text[]), cast(:execIds AS text[])) AS k(order_id, exec_id)
        ON x.order_id = k.order_id AND x.exec_id = k.exec_id""")
  List<Execution> findByOrderIdsAndExecIds(@Param("orderIds") String[] orderIds,
                                           @Param("execIds") String[] execIds);
  ```
  The two arrays of a query are parallel: element *i* of each forms one key. A query is skipped
  when its key set is empty.
- **Pass 2** builds each row's record from the two result maps, with the code that exists today
  (`recordOf`). A snapshot is decoded once per `(order, version)`.
- **Per-row failures stay per row.** A key that is not in the result, an event without a snapshot
  and a snapshot the codec refuses give that row a failed `Resolution` with today's messages. A
  decode failure is remembered for its key, so the ORDER and the EXECUTION row of one fill fail
  alike.
- **A failure of a batch query itself** (the database is unreachable, a statement timeout) is not
  caught: it leaves `drainBatch`, the claiming transaction rolls back, no row is sent or charged
  an attempt, and the next poll tries again. Today such an error aborts the transaction as well.

### 3. One delete per batch

`OutboxRelay.apply` keeps its loop and its rule (per aggregate, rows are handled in order up to the
first row that is not acknowledged). Instead of deleting inside the loop it collects the ids of the
acknowledged rows and, after the loop, calls `outboxRepository.deleteAllByIdInBatch(ids)` once,
which issues one `DELETE … WHERE id IN (…)`. It is skipped when nothing was acknowledged. Failure
recording is unchanged.

### 4. The measurement and the new default

- A harness `OutboxRelayThroughputRunnerTest` (in `src/test/java/org/example/oms/load/`, enabled
  only with `OMS_RELAY_BENCH=true`, like `LoadSuiteRunnerTest` with `OMS_LOAD_SUITE`) runs against
  Testcontainers:
  1. it pauses the relay with `relay.stop()`, as `PointerOutboxIntegrationTest` does, and releases
     it with `relay.start()`;
  2. it applies orders with an accept and three fills each through the command dispatcher until
     the outbox holds at least 20,000 rows;
  3. it releases the relay and times the drain until the outbox is empty;
  4. it writes a result file with the rows, the fills per order, the batch size, the seconds, the
     published messages per second, the commit and the host.
- The harness is added first and run on the code before the change with batch size 100. That is
  the "before". After the change it is run with 100, 250 and 500.
- The result files are committed under
  `oms-knowledge-base/architecture/assessments/relay-throughput-2026-12-reports/`, as the load
  baseline's reports are, and the assessment page `relay-throughput-2026-12.md` states the
  figures.
- The default of `kafka.outbox.batch-size` becomes the batch size of the fastest "after" run, in
  `application.yml` and in the relay's `@Value` default.

Mapping of the proposal's What Changes: the index → part 1; one query per batch for snapshots and
executions → part 2; one delete → part 3; the new default and the measurement → part 4.

## Contract Changes

None — no API or schema changes. The relay publishes the same records.

## Data & Persistence

New changelog `oms-core/src/main/resources/db/changelog/030-order-events-order-id-version-index.yaml`
(the next free number when the ticket is implemented), included at the end of
`db.changelog-master.yaml`. One changeset:

```sql
CREATE INDEX idx_order_events_order_id_version ON order_events (order_id, version);
DROP INDEX idx_order_events_order_id;
```

- The index is created on the partitioned parent, so PostgreSQL creates it on every existing
  partition and on each partition created later. Dropping the parent index drops its partition
  indexes.
- The new index is created before the old one is dropped, so there is no moment without an index
  on `order_id`.
- It is not unique: a unique index on a partitioned table must include the partition key
  (`time_stamp`). Uniqueness of `(order_id, version)` stays with `order_event_keys`.
- Rollback: `CREATE INDEX idx_order_events_order_id ON order_events (order_id); DROP INDEX
  idx_order_events_order_id_version;`.
- No applied changelog is edited (P-07). No entity changes: `OrderEvent` declares no index.
- **Locking.** `CREATE INDEX` on the parent blocks writes to `order_events` for the length of the
  build (see the proposal's Open Questions). The migration test builds the index over 100,000
  events and the assessment records the time.

Outbox rows: no schema change. They are deleted by id in one statement, inside the transaction
that claimed them `FOR UPDATE`, so the delete takes no lock the transaction does not hold already.

## Events & Messaging

- No new event, message or topic. The relay stays the only publisher (P-06).
- **Ordering is unchanged.** `claimPending` still returns the rows in id order and holds a higher
  version behind a lower one; `chain` still sends an aggregate's rows one after the other.
- **At-least-once is unchanged.** A row is deleted only after its acknowledgement, in the claiming
  transaction. If the transaction fails after the sends, the rows stay and are sent again, as
  today; consumers deduplicate on the version.
- A larger batch means more aggregates per drain, and the drain's timeout
  (`kafka.outbox.drain-timeout-ms`, 30 s) covers the whole batch. The measurement checks that no
  drain of the chosen size times out.

## Domain, State & Orchestration

None — no state transition, validation rule or error response is involved.

## Alternatives & Decisions

- **D1 — An exact batch read with `unnest` of two parallel arrays.** Alternatives:
  `WHERE order_id IN (…) AND version IN (…)`, filtered in memory; one query per row in a JDBC
  batch. The first reads the cross product of the two lists that exists, which for a long order in
  the batch is again many rows. The second is still one statement per row. `unnest` reads exactly
  the keys asked for, by the new index.
- **D2 — Native queries on the repositories, not `JdbcTemplate`.** A repository query returns the
  mapped entities, which the snapshot codec and the mappers take today, and it passes through
  Hibernate, where the statement inspector of the tests can count it. If the array parameters
  cannot be bound through Spring Data on this Hibernate version, the same SQL is run with
  `EntityManager.createNativeQuery(…, OrderEvent.class)`; the plan's first task proves the binding.
- **D3 — Replace `idx_order_events_order_id` instead of adding a second index.** The new index
  starts with `order_id`, so it serves every query the old one served. Keeping both would add a
  ninth index write to every event, against R-21.
- **D4 — A plain `CREATE INDEX`.** Alternative: a build per partition with
  `CREATE INDEX CONCURRENTLY` and `ALTER INDEX … ATTACH PARTITION`. It cannot run in a
  transaction or a `DO` block, so it needs a custom Liquibase change in Java that lists the
  partitions and cleans up after a failed attempt. Rejected for now, as the reopened proposal
  records: no deployment exists that must stay writable during a migration, and changelog 017
  already blocked the table.
- **D5 — A failed batch query rolls the drain back; it is not turned into per-row failures.**
  Alternative: mark every pointer row of the batch as failed. Rejected: that would charge every
  row an attempt for one database error and could park a whole batch.
- **D6 — The measurement is a harness on Testcontainers, not a load-suite run.** See the reopened
  proposal: in the compose stack a backlog with fills cannot be built while the relay is paused.
- **D7 — `SqlCounter` learns to count statements by pattern.** Alternative: a datasource proxy
  library. Rejected: a new test dependency for something the existing inspector can do (P-17).
- No new dependency and no build change.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| The planner does not use the new index on small test tables | The plan tests switch `enable_seqscan` (and for the ordered read `enable_sort`) off in their transaction, so they assert that an index plan exists and what its conditions are |
| Array binding differs between the Spring Data and Hibernate versions | D2: the plan's first task is a failing test of the two repository queries; the fallback is named |
| A batch of 500 makes one drain exceed its timeout | The harness reports timed-out drains; a size with any is not chosen |
| The bulk delete bypasses the persistence context | The deleted rows are not touched afterwards; rows with a recorded failure are different rows and are flushed as today. `OutboxRelayTest` covers the mixed case (AC-6) |
| A managed `OrderEvent` returned by a native query is modified by accident | The relay only reads them; the drain's transaction writes outbox rows only. `OrderEvent` is not updated anywhere after its insert |
| The index build blocks writes on a large `order_events` | Accepted and recorded (D4); the build time is measured |
| The changelog number is taken by another ticket landing first | The file, its changeset id and its include line are renamed to the next free number before the ticket lands; no applied changelog is involved |

## Test Strategy

`SqlCounter` gains `SqlCounter.statements(String regex)`: the number of prepared statements whose
SQL matches, since the last reset. Integration tests extend
`AbstractKafkaPostgresIntegrationTest` and run with `./gradlew integrationTest`.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `OrderEventIndexIntegrationTest#lookupByOrderIdAndVersionUsesTheIndexInEveryPartition` (new) | With events in two monthly partitions and `enable_seqscan` off, `EXPLAIN (FORMAT JSON)` of the lookup shows, for every partition, a scan of the new index with both columns in its index condition; `pg_indexes` has no `idx_order_events_order_id` |
| AC-2 | integration | `OrderEventIndexIntegrationTest#readingAnOrdersEventsInVersionOrderNeedsNoSort` (new) | With `enable_seqscan` and `enable_sort` off, the plan of `WHERE order_id = ? ORDER BY version` has no Sort and no Seq Scan node and scans the new index |
| AC-3 | integration | `PartitionMaintenanceIntegrationTest#aNewPartitionCarriesTheOrderIdVersionIndex` (new) | A partition created by partition maintenance has an index on `(order_id, version)` |
| AC-4 | integration | `OutboxBatchIntegrationTest#aBatchReadsAndDeletesInThreeStatements` (new, parameterized 50/50 and 5/5) | With the relay paused, a planted batch of pointer and execution rows is drained; `SqlCounter` counts one statement on `order_events`, one on the executions table and one `delete` on `outbox` |
| AC-5 | integration | `OutboxBatchIntegrationTest#anOrderWithManyEventsCostsTheSameStatements` (new) | For an order with 300 events and one pending row, the published record equals the snapshot of the row's version, and the statement counts equal those for an order with one event |
| AC-6 | unit + integration | `OutboxRelayTest#acknowledgedRowsAreDeletedTogetherAndAFailedRowKeepsItsRow` (new); `OutboxDeadLetterIntegrationTest` (existing, unchanged) | One `deleteAllByIdInBatch` call with exactly the acknowledged ids; the failed row is not in it, has its attempts raised by one and its error set |
| AC-7 | unit | `OutboxRelayTest#aKeysVersionsAreSentInOrderInAMixedBatch` (new) | In a batch with rows of three keys, version 4 of a key is sent, and acknowledged, before its version 5 is sent |
| AC-8 | integration | `PointerOutboxIntegrationTest#aPointerWithNoTargetFailsAndHoldsItsAggregate` (extended) | The row without a target fails as today, and the other rows of the same batch are published |
| AC-9 | harness + record check | `OutboxRelayThroughputRunnerTest#drainsABacklog` (new, `OMS_RELAY_BENCH=true`); `RelayThroughputRecordTest#theRateAfterIsNotLowerThanBefore` (new, unit) | The harness writes a result per run. The record test reads the committed result files: each has at least 20,000 rows and three fills per order, all name the same host, the best "after" rate is not lower than the "before" rate, and the default batch size in `application.yml` is that run's |
| migration | integration | `LiquibaseMigrationIntegrationTest` (existing) and `OrderEventIndexIntegrationTest#theIndexIsBuiltOverExistingEvents` (new) | The changelog applies on a database with 100,000 events in several partitions; the build time is logged |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract involved |
| P-02 | Specification before code, generated models only | n/a | No API or model changes |
| P-03 | Never edit generated code | n/a | No generated code touched |
| P-04 | Contracts evolve compatibly | n/a | No contract changes |
| P-05 | Every state change is recorded in the event log | comply | The event log is only read; `OrderEventAppender` stays its only writer |
| P-06 | Kafka only through the transactional outbox | comply | The relay stays the only publisher; rows are still deleted only after their acknowledgement |
| P-07 | Schema changes through new Liquibase changesets | comply | New changelog 030 with a rollback; changelog 017 is not edited |
| P-08 | Concurrency and idempotency are explicit | comply | Rows stay claimed `FOR UPDATE` until the delete in the same transaction; per-key order and at-least-once delivery are unchanged (Events & Messaging) |
| P-09 | Commands and queries stay separate | n/a | No API changes |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No transition involved |
| P-11 | Layering and conventions | comply | Queries on the repositories, record building in `OutboxPayloads`, publishing in `OutboxRelay`, as today |
| P-12 | Jackson 3 only | comply | Snapshots are still decoded by `OrderSnapshotCodec`; no new JSON code |
| P-13 | Errors and validation follow the framework specs | comply | Per-row resolution failures keep their messages and their handling by the relay's error policy (D5) |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has a test above; the repository query tests and the statement-count tests are written before the change |
| P-15 | Observability | comply | `oms.outbox.publish`, `oms.outbox.dwell`, `oms.outbox.pending` and `oms.outbox.drains` are unchanged and are what the measurement reads |
| P-16 | Security | n/a | No authentication, authorization or secret involved |
| P-17 | Simplicity and dependencies | comply | No new dependency (D7); a plain changelog (D4) |
| P-18 | Modules build standalone | comply | Only oms-core changes; `./gradlew check` is its verify command |
| P-19 | Documentation follows behaviour | comply | The pages below are updated |

## Knowledge Base Updates

- `oms-knowledge-base/domain/model/outbox-message.md` — the relay reads a batch's snapshots and
  executions in one query each and deletes in one statement; the new default batch size.
- `oms-knowledge-base/domain/model/order-event.md` — the index on `(order_id, version)` in place of
  the one on `order_id`.
- `oms-knowledge-base/architecture/assessments/relay-throughput-2026-12.md` (new) with its reports
  folder, and `assessments/index.md` — the before and after measurement.
- `oms-knowledge-base/infrastructure/observability.md` — the batch size, where it is named.
- `oms-knowledge-base/log.md` — R-19 closed.
