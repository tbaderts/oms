# Design — SPEC-0191: Publish order executions without a projection table

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

Paths are below `oms-core/src/main/java/org/omslab/core/` unless they start with a module.

- **Publishing today.** `service/execution/tasks/ProjectTask.java` runs in two pipelines: fills
  (`ExecutionCommandProcessor`), and busts, whacks and corrections (`ExecutionLifecycleCommandProcessor`). It calls every
  `Projection` bean. The only one, `projection/OrderExecutionProjection.java`, builds an `OrderExecution` with
  `mapper/OrderExecutionMessageMapper.java`, copies it into a row, saves the row, and returns the message. `ProjectTask`
  stages the message through `OrderEventAppender.stageMessage`.
- **Reading today.** `GET /api/query/executions`: `api/ExecutionViewController.java` →
  `service/OrderExecutionProjectionQueryService.java`. No code outside oms-core's tests calls it. I searched this
  repository, the developer cockpit and the knowledge server again.
- **Rebuilding today.** `projection/ProjectionsEndpoint.java` → `projection/ProjectionRebuilder.java`.
- **Replication today.** Changelog 017 publishes the table in `oms_history`. `archive/ReplicaSchema.java` migrates the
  replica at start-up, after the primary, and then refreshes the subscription. `archive/ReplicaVerifier.java` compares the
  table and `archive/RetentionJob.java` deletes from it.

Closest examples: changelog 036 and `InstrumentReplicationIntegrationTest` for a change of the publication on both
databases; `PublishExecutionEventTask` for a task that stages messages.

Knowledge-base pages read: `architecture/concepts/projections.md`, `domain/model/order-execution-projection.md`,
`architecture/concepts/retention-and-archive.md`, `architecture/concepts/state-store.md`, `domain/interfaces/message-api.md`.

**Probe.** I dropped a published table on two throwaway PostgreSQL 18.7 servers while the replica was behind.

| Order of steps | Result |
|---|---|
| Primary drops the table; the replica drops its own at once, then goes on applying | Replication stops **for all tables**: `logical replication target relation "public.proj" does not exist`, again every 5 s |
| Primary drops the table; the replica first waits for a row that was written after that, then drops its own | Everything arrives, and the subscription forgets the table by itself |
| The stopped replica gets an empty table of that name again | Replication continues |

So the replica may drop the table only after it has applied everything the primary wrote before dropping it.

## Approach

```mermaid
flowchart LR
  P[PublishExecutionEventTask<br/>RecordExecutionLifecycleTask] --> S[StageOrderExecutionTask]
  S -->|OrderExecutionMessageMapper| M[OrderExecution]
  M -->|OrderEventAppender.stageMessage| O[(outbox)]
  O --> R[OutboxRelay] --> T[oms_order_executions]
```

1. **Publish without storing.** `ProjectTask` becomes `StageOrderExecutionTask`, in the same place of both pipelines. It
   builds the message with the unchanged mapper and stages it. Topic, key, content, order in the outbox and transaction
   stay the same.
2. **Remove what only the table needs:**
   - package `projection`: `Projection`, `ProjectionContext`, `OrderExecutionProjection`, `ProjectionRebuilder`,
     `ProjectionsEndpoint`. `StagedMessage` stays and moves to package `service`, next to `OrderEventAppender`;
   - `model/OrderExecutionProjectionRow`, `repository/OrderExecutionProjectionRepository`,
     `service/OrderExecutionProjectionQueryService`, `service/ExecutionOrder`, `mapper/ExecutionViewDtoMapper`,
     `AccountEntitlementSpecifications.projection`;
   - `projections` in `management.endpoints.web.exposure.include` (`application.yml`), the dashboard panel
     *Projection rebuilds (24 h)* in `oms-core/grafana/dashboards/oms-overview.json`, and its name in
     `scripts/dashboard-panel-check.ps1` and `scripts/lgtm-smoke-test.ps1`.
3. **Rename the controller.** `ExecutionViewController` keeps only `searchExecutions` and becomes
   `ExecutionQueryController`.
4. **Archiving.** The table leaves `RetentionJob.DELETE_ORDER` and `ReplicaVerifier.TABLES`.
5. **Drop the table** on the primary, and on the replica once it has caught up (see Data & Persistence).

```java
@Component
public class StageOrderExecutionTask implements Task<OrderTaskContext> {
    // constructor: OrderExecutionMessageMapper mapper, OrderEventAppender orderEventAppender,
    //              @Value("${kafka.order-execution-topic:oms_order_executions}") String topic

    public TaskResult execute(OrderTaskContext context) throws TaskExecutionException {
        // no "eventVersion" in the context: TaskExecutionException, as in ProjectTask today
        OrderExecution message = mapper.toOrderExecutionMessage(context.getExecution(), order, version, Instant.now());
        orderEventAppender.stageMessage(new StagedMessage(
                topic, OrderEventAppender.partitionKey(order), order.getOrderId(), version, message));
        return TaskResult.success(getName(), ...);
    }
}
```

## Contract Changes

`oms-contracts/src/main/openapi/oms-query-api.yml`, version **3.7.0 → 4.0.0**. **BREAKING.**

- Removed: path `/executions` (`getExecutions`), schema `ExecutionViewDto`, and the two description lines about
  `/executions`.
- Unchanged: `/executions/search`, `ExecutionDto`, `ExecutionStatus` and all order operations.
- Generated code: `ExecutionViewDto` disappears; `ExecutionsApi` keeps `searchExecutions` only.
- **Consumers it breaks: none known.** oms-ui and the streaming service call `/executions/search`.

Avro: none. `OrderExecution` and its compatibility tests stay as they are.

The operator endpoint `POST /actuator/projections/{name}/rebuild` is not in a contract. **BREAKING** for an operator who
calls it; it has nothing left to do.

## Data & Persistence

New changelog `oms-core/src/main/resources/db/changelog/038-drop-order-execution-projection.yaml`, included last:

```yaml
databaseChangeLog:
  - changeSet:
      id: 038-tag-before-drop-order-execution-projection
      author: oms
      changes:
        - tagDatabase:
            tag: before-038-drop-order-execution-projection
  - changeSet:
      id: 038-empty-order-execution-projection-on-rollback
      author: oms
      context: replica
      changes:
        - empty: {}
      rollback:
        - sql:
            sql: TRUNCATE TABLE order_execution_projection
  - changeSet:
      id: 038-unpublish-order-execution-projection
      author: oms
      context: primary
      preConditions:
        - onFail: MARK_RAN
        - sqlCheck:
            expectedResult: 1
            sql: SELECT count(*) FROM pg_publication_tables WHERE pubname = 'oms_history' AND tablename = 'order_execution_projection'
      changes:
        - sql:
            sql: ALTER PUBLICATION oms_history DROP TABLE order_execution_projection
      rollback:
        - sql:
            sql: ALTER PUBLICATION oms_history ADD TABLE order_execution_projection
  - changeSet:
      id: 038-drop-order-execution-projection
      author: oms
      context: primary or replica_drained
      changes:
        - sql:
            sql: SET LOCAL lock_timeout = '5s'
        - sql:
            sql: DROP TABLE order_execution_projection
        - sql:
            sql: DROP SEQUENCE order_execution_projection_seq
      rollback: # CREATE SEQUENCE and CREATE TABLE exactly as after changelog 037, with keys and indexes; empty
```

**The replica.** `ReplicaSchema` runs the changelog with context `replica`, which leaves the table in place. The new
context `replica_drained` runs a changeset only when it is safe:

- **No subscription before this start:** nothing is on its way to the replica. `ReplicaSchema` migrates it with context
  `replica`, subscribes it and then runs the changelog with `replica,replica_drained`.
- **A subscription exists:** after migrating and subscribing, and only while the replica still has the table,
  `ReplicaSchema`
  1. writes the heartbeat row on the primary (`ReplicationHeartbeat.UPSERT … RETURNING beat_at`);
  2. waits up to 10 s until the replica's `replication_heartbeat.beat_at` is that value and no table of the subscription is
     still being copied. Changes are applied in commit order, so everything older has arrived;
  3. runs the changelog with `replica,replica_drained`.
- Only then does it report `ready`, which starts this instance's heartbeat.
- **Not caught up in 10 s, or an error:** a WARN line; the table stays, and the next start tries again. An unused table
  does no harm: archiving, replication and the query service ignore it.

`ReplicaSchema` gets the primary's `JdbcTemplate` as a constructor parameter; `ReplicaConfig` passes it.

**Rollback.** First the replica, then the primary, because the primary publishes the table again. The tables come back
empty; on a replica that missed the upgrade, the operator empties the table by hand before the second step. The old version fills the primary's with its rebuild endpoint. The schema after the rollback equals the one before
the migration, so that rollbacks to older tags still work.

Orders, events and executions are not touched.

## Events & Messaging

- No new message, topic or event. One `OrderExecution` per fill, bust, whack or correction, through the outbox, as today.
- The outbox type `PROJECTION` keeps its name (D4). Rows staged by the old version are published by the new one.
- Consumers detect duplicates as today, by `orderId`, `execId` and `orderVersion`.

## Domain, State & Orchestration

- No transition or validation changes. Both pipelines keep their order; one task has a new name, which also appears in
  its trace span.
- A failure while the message is built or staged fails the task and rolls the command back, as today.
- `GET /api/query/executions` and `POST /actuator/projections/…` answer 404 to a caller with sufficient rights, like
  any unknown path.

## Alternatives & Decisions

- **D1: Remove the projection framework, not only the table.** Rejected: keeping `Projection` for a later use. It has one
  implementation, and without rows its methods `table` and `retainOnly` and the rebuild have no meaning. Git keeps it.
- **D2: The replica drops the table only after it has caught up.** Rejected: dropping it in context `replica` like any
  other change, because a replica that is behind then stops for all tables (see the probe). Rejected: never dropping it
  there, because AC-4 asks for it and the two schemas would differ for good. Rejected: recreating the replica, because it
  holds archived orders that the primary no longer has.
- **D3: Prove "caught up" with the heartbeat row.** Rejected: comparing WAL positions. The slot's position moves only when
  the replica reports it, by default every 10 s on an idle system. The heartbeat row arrives within milliseconds and is
  already there.
- **D4: Keep the outbox type `PROJECTION`.** It is stored in rows, shown in the admin UI and also used for busted
  executions. Renaming it does not serve this goal; SPEC-0190 renames the outbox fields.
- **D5: Remove the endpoint without a period of deprecation.** No caller is known, and the maintainer decided that nobody
  needs to query the projection.
- **D6: All instances stop before the upgrade.** Rejected: two releases, first without the writes and then without the
  table. That is right where instances are replaced one by one; this is a development environment, normally with one instance.
- **Changed during implementation: what "caught up" means (D3).** The replica must hold exactly the heartbeat that
  `ReplicaSchema` wrote. A later one does not count: after the primary's clock was set back, an older beat looks later. The
  heartbeat of this instance therefore starts only after the drop attempt, so that nothing overwrites the marker; if it is
  missed all the same, the table stays until the next start. And no table of the subscription may still be copying.
  The design asked for state `r` of the dropped table, but the refresh just before already takes that table out of the
  subscription, so it has no state any more.
- **Changed after the code review: a replica without a subscription is subscribed first and loses the table afterwards**, without
  the wait. The design ran both contexts at once, so a reader of the table would have kept the replica from being subscribed.
- **Changed during implementation: whether a subscription exists is asked on a connection of its own.** The replica's
  pool waits 30 s for a database that cannot be reached, which would hold up the start.
- **Changed during implementation: rolling back only the primary beyond 038 is refused by replication, not repaired.** The
  primary then publishes a table that the replica lacks, so the old version's refresh of the subscription fails. The rule
  is therefore *first the replica, then the primary*, and the rollback tests of SPEC-0182 follow it. Rejected: letting
  the replica keep the table for this case, because AC-4 asks for its removal.
- **Changed after the code review: a rollback empties the table on the replica.** A replica that was behind still has the
  table with its rows, while the primary's comes back empty and counts its ids from 1 again. The first new row would
  clash there and stop replication. A changeset in context `replica` does nothing on the way up and truncates the table
  on a rollback.
- **Changed after the code review: the drop waits at most 5 s for its lock.** `ReplicaSchema` runs it at start-up, and a reader
  of the table on the replica would otherwise hold up the start without a limit. Then the table stays until the next start.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| An old oms-core instance still runs after the table is gone: its fills fail, and over Kafka they can end as dead letters | D6. The changelog's comment and the log entry of the knowledge base say so |
| An old query service still runs: its `/executions` fails | It is deployed together with oms-core; all other queries work |
| The replica is behind or down during the upgrade | The table stays there until a later start finds the replica caught up. Tested |
| The message changes by accident | The test for AC-1 is written first and passes on the old code; the mapper is not changed |
| Tests used the table or the projection as a place to block or fail a fill | They use a lock on `executions` or a spy on `StageOrderExecutionTask` instead. Their assertions stay |
| Start-up waits for the replica | At most 10 s, and only while the table still exists there |

## Test Strategy

Test classes are below `oms-core/src/test/java/org/omslab/core/`, package `integration` unless stated.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `OrderExecutionPublicationIntegrationTest#fillsOverRestAndKafka_publishOneOrderExecutionEach` (existing), `#bustWhackAndCorrection_publishOneOrderExecutionEach` (new, green before the change) | One record per step, with its key and every field |
| AC-2 | integration | `OrderExecutionStagingIntegrationTest#failureAfterStaging_rollsBackTheFill` (new; the class replaces `ProjectionIntegrationTest`) | The spied task stages the message and then fails: no `OrderExecution` in the outbox or on the topic; order, events and executions unchanged; the next fill applies |
| AC-3 | integration | `OrderExecutionPublicationIntegrationTest#refusedFills_publishNothing` (existing) | A repeated `execId` publishes nothing more |
| AC-4 | integration | `ProjectionTableRemovalIntegrationTest#upgradeRemovesTheTableFromBothDatabases` (new) | From the tag before 038 with orders and projection rows: table and sequence gone on both, not published, all other rows equal |
| AC-5 | integration | `QueryServiceReplicaIntegrationTest#archivedOrderStaysReadableOnQueryService` (changed) | A new filled order is returned by the query service's order search and `/executions/search` |
| AC-6 | integration | `RetentionJobIntegrationTest#archivesAnOrderClosedBeyondRetention` (existing) | Verified on the replica and removed from the primary |
| AC-7 | integration | `OperatorAccessIntegrationTest#projectionEndpointsAreGone` (new) | 404 for both calls with the role `oms-ops` and all accounts |

More tests:

- `ProjectionTableRemovalIntegrationTest#aReplicaThatIsBehindKeepsTheTableUntilItHasCaughtUp` (D2): a lock on
  the replica holds up replication, the primary writes and migrates, oms-core starts. The table stays, replication then delivers everything, and
  the next start drops the table.
- `ProjectionTableRemovalIntegrationTest#aNewReplicaNeverHasTheTable`, `#rollbackRestoresTheSchema` and
  `#afterARollbackOfBothTheTableIsRemovedAgain`, `#aRollbackEmptiesATableTheReplicaHasKept` and
  `#aReaderOfTheTableDoesNotHoldUpTheStart`.
- `service.execution.tasks.StageOrderExecutionTaskTest` (unit; replaces `ProjectTaskTest`): message, key and version; no
  event version fails the task; a failure while staging is thrown on.
- `oms-contracts` `ExecutionViewContractTest` becomes `ExecutionSearchContractTest`: `/executions` and
  `ExecutionViewDto` are gone, `/executions/search` is there.

Removed with their subject: `ProjectionRebuildIntegrationTest`, `ExecutionViewQueryIntegrationTest`, and the rebuild cases
in `ReplicaIntegrationTest`, `SnapshotUpcastIntegrationTest`, `OrderTreeRippleIntegrationTest`,
`PoolAndStatementTimeoutIntegrationTest`. `OrderExecutionProjectionRenameMigrationTest` migrates to the tag before 038
instead of to the end. Other tests that list the table or read it only to check amounts lose that part.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | The contract changes only there |
| P-02 | Specification before code, generated models only | comply | Contract first, then regenerate |
| P-03 | Never edit generated code | comply | Only regenerated |
| P-04 | Contracts evolve compatibly | comply | Marked BREAKING in the proposal, version 4.0.0, consumers listed: none. Avro unchanged |
| P-05 | Every state change is recorded in the event log | comply | Appending is unchanged |
| P-06 | Kafka only through the transactional outbox | comply | `OrderEventAppender.stageMessage`, in the command's transaction |
| P-07 | Schema changes through new Liquibase changesets | comply | New changelog 038; 001 to 037 are not edited |
| P-08 | Concurrency and idempotency are explicit | comply | Locks, version check and the unique key on `executions` are unchanged; a repeated fill stages nothing |
| P-09 | Commands and queries stay separate | comply | One read model less; the query API stays read-only |
| P-10 | State transitions go through the state machine and task pipeline | comply | Same pipelines, one task replaced |
| P-11 | Layering and conventions | comply | Task, mapper and appender as in `PublishExecutionEventTask` |
| P-12 | Jackson 3 only | n/a | No JSON handling |
| P-13 | Errors and validation follow the framework specs | comply | Removed paths give the standard 404; a failed task stays a fault |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | See Test Strategy |
| P-15 | Observability | comply | The rebuild metric and its panel go together; `ReplicaSchema` logs the drop, or why it waits |
| P-16 | Security | comply | Two endpoints less; the access rules stay. Only a comment in `SecurityConfig` changes, which makes a security review due |
| P-17 | Simplicity and dependencies | comply | Removes far more than it adds; no dependency |
| P-18 | Modules build standalone | comply | The contract's consumers are verified too |
| P-19 | Documentation follows behaviour | comply | See below |

## Knowledge Base Updates

**Deleted**, with their ids as aliases of the page that takes over:

- `architecture/concepts/projections.md` → `domain/model/outbox-message.md`, which takes over how a message with its own
  payload is staged and read.
- `domain/model/order-execution-projection.md` → `domain/interfaces/message-api.md`, which takes over the fields of
  `OrderExecution` and what a bust or correction publishes.
- `capabilities/functional-requirements/FR-054-…` and `FR-069-…`: the requirements no longer exist.

**Changed:**

- Query side: `domain/interfaces/query-api.md`, `capabilities/order-query.md`, `framework/query-engine.md`,
  `framework/cqrs.md`, use case UC-007.
- Storage and replica: `architecture/concepts/state-store.md`, `retention-and-archive.md` (also: how a replicated table is
  dropped), `idempotence.md`, `event-sourcing.md`, `architecture/context/c4-model.md`, `architecture/context/oms-core.md`,
  `domain/model/order.md`, ADR-002.
- Operations: `capabilities/failure-recovery.md`, use case UC-024, `infrastructure/observability.md`,
  `infrastructure/local-docker-stack.md`, `architecture/patterns/transaction-handling.md`, `logging-and-tracing.md`.
- Others: `capabilities/event-publication.md`, `domain/concepts/execution-reporting.md`, `domain/model/glossary.md`,
  `framework/core-architecture.md`, `framework/event-log.md`, `delivery/testing.md`, NFR-023, NFR-024, FR-022, ADR-008
  (projections are no longer built), the `index.md` files, and the technical debt register: TD-19 is closed.
- `log.md`: an entry, because an endpoint and a table disappear and all instances must stop for the upgrade.

Outside the knowledge base: `README.md`, `oms-core/README.md`, the two SVG images in `oms-core/docs/images`,
`oms-core/scripts/db-cleanup.ps1` and `integration-load-harness.ps1`, the example feature in
`tools/okf-check/test/kb-coverage.test.mjs`, and finding 16 and T-15 in the review report.
