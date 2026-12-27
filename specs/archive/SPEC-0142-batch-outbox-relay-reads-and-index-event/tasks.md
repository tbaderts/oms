# Tasks — SPEC-0142: Batch outbox relay reads and index event versions

> **Stage 3 of 3 — the executable plan.** The implement stage works top to bottom and ticks each
> box only when its `verify:` check passes. Keep tasks small (one focused change, about one
> red→green cycle) and in dependency order:
>
> 1. Contracts (oms-contracts) and regeneration
> 2. Migration (new Liquibase changelog)
> 3. Behaviour, one task per AC or slice: write the failing test, implement, make it green
> 4. Wiring: API, messaging, configuration
> 5. Observability (logs, metrics)
> 6. Knowledge base and docs
> 7. Full verification (`spec verify`)
>
> Format, which the gate parses:
>
> ```
> - [ ] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.example.oms…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Add `SqlCounter.statements(String regex)`: the number of prepared statements whose SQL matches, since the last `reset()`. If `main` already has the method (SPEC-0143 adds the same one), use it and skip the change (AC-4, AC-5)
  - files: oms-core/src/test/java/org/example/oms/integration/SqlCounter.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.FillWriteSetIntegrationTest'` passes
- [x] **T-2** Add the harness `OutboxRelayThroughputRunnerTest#drainsABacklog` (enabled only with `OMS_RELAY_BENCH=true`): pause the relay with `relay.stop()`, apply orders with an accept and three fills each through the command dispatcher until the outbox holds at least 20,000 rows, `relay.start()`, time the drain until the outbox is empty, and write a result file (rows, fills per order, batch size, seconds, published messages per second, commit, host). Run it on the code as it is, with batch size 100, and keep the result as the "before" run (AC-9)
  - files: oms-core/src/test/java/org/example/oms/load/OutboxRelayThroughputRunnerTest.java, oms-knowledge-base/architecture/assessments/relay-throughput-2026-12-reports/before-100.json
  - verify: `cd oms-core && ./gradlew test` passes with the runner skipped, and after `OMS_RELAY_BENCH=true OUTBOX_BATCH_SIZE=100 ./gradlew integrationTest --tests 'org.example.oms.load.OutboxRelayThroughputRunnerTest'` the result file has at least 20,000 rows, three fills per order and a rate above 0
- [x] **T-3** Write `OrderEventIndexIntegrationTest` (`lookupByOrderIdAndVersionUsesTheIndexInEveryPartition`, `readingAnOrdersEventsInVersionOrderNeedsNoSort`, `theIndexIsBuiltOverExistingEvents`) and `PartitionMaintenanceIntegrationTest#aNewPartitionCarriesTheOrderIdVersionIndex` failing. Then add the changelog with the next free number: `CREATE INDEX idx_order_events_order_id_version ON order_events (order_id, version)`, then `DROP INDEX idx_order_events_order_id`, with the rollback of the design, included at the end of `db.changelog-master.yaml` (AC-1, AC-2, AC-3)
  - files: oms-core/src/main/resources/db/changelog/030-order-events-order-id-version-index.yaml, oms-core/src/main/resources/db/changelog/db.changelog-master.yaml, oms-core/src/test/java/org/example/oms/integration/OrderEventIndexIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/PartitionMaintenanceIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.OrderEventIndexIntegrationTest' --tests 'org.example.oms.integration.PartitionMaintenanceIntegrationTest' --tests 'org.example.oms.integration.LiquibaseMigrationIntegrationTest'` passes
- [x] **T-4** Write a failing integration test of the two batch queries (in `OutboxBatchIntegrationTest`: `readsSnapshotsByOrderIdAndVersionPairs`, `readsExecutionsByOrderIdAndExecIdPairs`, each returning exactly the rows asked for and nothing for a pair that does not exist). Then add `OrderEventRepository.findByOrderIdsAndVersions` and `ExecutionRepository.findByOrderIdsAndExecIds` as the native `unnest` queries of the design. If the arrays cannot be bound through Spring Data, run the same SQL with `EntityManager.createNativeQuery(…, <entity>.class)` behind the same repository methods and record it under Notes (AC-4, AC-5)
  - files: oms-core/src/main/java/org/example/oms/repository/OrderEventRepository.java, oms-core/src/main/java/org/example/oms/repository/ExecutionRepository.java, oms-core/src/test/java/org/example/oms/integration/OutboxBatchIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.OutboxBatchIntegrationTest'` passes
- [x] **T-5** Write `OutboxBatchIntegrationTest#aBatchReadsAndDeletesInThreeStatements` (50/50 and 5/5; its delete count stays red until T-6) and `#anOrderWithManyEventsCostsTheSameStatements` failing, and extend `PointerOutboxIntegrationTest#aPointerWithNoTargetFailsAndHoldsItsAggregate` to assert that the other rows of the batch are published. Then make `OutboxPayloads.resolve` two passes: collect the batch's `(orderId, version)` and `(orderId, execId)` keys, run at most two queries, build each row's record from the result maps; a missing key, an event without a snapshot and a refused snapshot fail their own row with today's messages; a failure of a batch query is not caught (AC-4, AC-5, AC-8)
  - files: oms-core/src/main/java/org/example/oms/service/OutboxPayloads.java, oms-core/src/test/java/org/example/oms/integration/OutboxBatchIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/PointerOutboxIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.PointerOutboxIntegrationTest' --tests 'org.example.oms.integration.OutboxBatchIntegrationTest'` passes except the delete count of `aBatchReadsAndDeletesInThreeStatements`, and `./gradlew test --tests 'org.example.oms.service.OutboxRelayTest'` passes
- [x] **T-6** Write `OutboxRelayTest#acknowledgedRowsAreDeletedTogetherAndAFailedRowKeepsItsRow` and `#aKeysVersionsAreSentInOrderInAMixedBatch` failing. Then make `OutboxRelay.apply` collect the ids of the acknowledged rows and call `outboxRepository.deleteAllByIdInBatch(ids)` once after its loop, skipped when the list is empty; failure recording stays as it is. Adjust the existing `OutboxRelayTest` cases that verify `delete(row)` (AC-4, AC-6, AC-7)
  - files: oms-core/src/main/java/org/example/oms/service/OutboxRelay.java, oms-core/src/test/java/org/example/oms/service/OutboxRelayTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.OutboxRelayTest'` and `./gradlew integrationTest --tests 'org.example.oms.integration.Outbox*' --tests 'org.example.oms.integration.PointerOutboxIntegrationTest'` pass
- [x] **T-7** Run the harness on the changed code with batch sizes 100, 250 and 500 on the same host as T-2, and keep the three result files. A size with a drain that timed out is not a candidate (AC-9)
  - files: oms-knowledge-base/architecture/assessments/relay-throughput-2026-12-reports/after-100.json, oms-knowledge-base/architecture/assessments/relay-throughput-2026-12-reports/after-250.json, oms-knowledge-base/architecture/assessments/relay-throughput-2026-12-reports/after-500.json
  - verify: the three files exist, each with at least 20,000 rows and the host of `before-100.json`
- [x] **T-8** Write `RelayThroughputRecordTest#theRateAfterIsNotLowerThanBefore` failing (it reads the committed result files and `application.yml`). Then set the default of `kafka.outbox.batch-size` to the batch size of the fastest "after" run, in `application.yml` and in the relay's `@Value` default (AC-9)
  - files: oms-core/src/test/java/org/example/oms/load/RelayThroughputRecordTest.java, oms-core/src/main/resources/application.yml, oms-core/src/main/java/org/example/oms/service/OutboxRelay.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.load.RelayThroughputRecordTest'` passes
- [x] **T-9** Write the assessment `relay-throughput-2026-12.md` (the four runs, published messages per second and batch size of each, the index build time over 100,000 events from T-3's log, the chosen default) and list it in the assessments index. Update `domain/model/outbox-message.md` (one query each for a batch's snapshots and executions, one delete, the new default), `domain/model/order-event.md` (the index), `infrastructure/observability.md` where it names the batch size, and `log.md` (R-19 closed) (AC-9)
  - files: oms-knowledge-base/architecture/assessments/relay-throughput-2026-12.md, oms-knowledge-base/architecture/assessments/index.md, oms-knowledge-base/domain/model/outbox-message.md, oms-knowledge-base/domain/model/order-event.md, oms-knowledge-base/infrastructure/observability.md, oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0, and the assessment states four rates and four batch sizes
- [x] **T-10** Run spec verify (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9)
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0142` exits 0 (in a worktree: with `--base origin/main`)

## Notes

- This ticket is a pilot ticket of SPEC-0159: it is implemented in the worktree `../oms-142`, once
  SPEC-0159's T-5 has created it. The changelog takes the next free number when the branch is
  rebased; if SPEC-0143 lands first, the file, its changeset ids and its include line are renamed.
- T-2 comes before any change to the relay, so that the "before" run measures today's code. T-2
  and T-7 need a quiet machine: no other verify run and no compose stack running.

### Found while implementing (2026-12-24)

- **Implemented on `main`**, not in a worktree: SPEC-0159 has not created one, and the work it builds on
  is not committed yet.
- **`executions` names its column `execid`**, not `exec_id` as in the design's query.
- **The delete count of AC-4 is proven by the unit test.** Hibernate prepares a row-by-row delete once
  and sends it as a JDBC batch, so counting prepared statements gives 1 before the change too.
  `OutboxRelayTest#acknowledgedRowsAreDeletedTogetherAndAFailedRowKeepsItsRow` counts the calls.
- **`payloadRowsAreDeletedWithThePointers`** was added: the deleted rows stay managed until the commit
  and must not be written back as updates.
- **The runs of T-7 need `--rerun`**: Gradle does not see the environment variables and skipped the
  second and third run as up to date.
- **`capabilities/event-publication.md`** names the batch size too and was updated;
  `infrastructure/observability.md` does not name it.
- **`isolate` in `AbstractKafkaPostgresIntegrationTest` is protected**, so that the harness in
  `org.example.oms.load` can use it.

### After the independent review (2026-12-24)

- **Blocking, fixed: one unreadable row stopped the whole relay.** The batch query for events now reads
  a projection, and an execution batch that cannot be read is read row by row, so only the messages of the
  unreadable row fail (`OutboxBatchIntegrationTest#anUnreadableTargetFailsItsOwnRowsOnly`).
- **The query is `findSnapshots`**, not `findByOrderIdsAndVersions` as in T-4, because it returns a projection.
- **`oms-core/build.gradle` changed**, against the design's "no build change": the reports folder is an input
  of the `test` task. Without it `RelayThroughputRecordTest` would be up to date after a report changed.
- **The new index and the drop of the old one are two changesets.** The test runs changelog 030 and its
  rollback, and explains the relay's own queries.
- **Measured again**, with five drains per run and the median, and the pair at size 100 twice in opposite
  order: the machine's speed drifts by a factor of up to 1.7. Two files were added to those of T-7:
  `before-100-repeat.json` and `after-100-repeat.json`.
- **Not measured:** how long other orders wait when one order tree is busy, with a batch of 500. The
  assessment says so; SPEC-0144's load runs can measure it.
- **Second review: met, six minor findings, all fixed.** Follow-up, not done here: dead letters are sent one
  by one in the claiming transaction and may wait 10 s each, so six timeouts in one drain reach the 60 s
  idle-in-transaction limit. The drain then rolls back and its rows are published again.
