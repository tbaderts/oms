# Design — SPEC-0204: Handle reused order ids and registry outages correctly

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

Java paths are below `oms-core/src/main/java/org/omslab/core/`. Nothing here was run; it comes from reading the code and
the bytecode of the Confluent 7.9.9 client.

**Creates.** `OrderCreateCommandProcessor` runs the create pipeline. `AssignOrderIdTask` gives an order an id only if the create
brought none. `PersistOrderTask` looks for the `(sessionId, clOrdId)`, inserts the order, and turns a violation of
`uq_orders_session_cl_ord_id` into a refusal. Nothing looks at the `orderId`: `orders.order_id` has only the plain index
`idx_orders_order_id` (changelog 001). The clash comes later, in `OrderEventAppender`, as an
`OptimisticLockingFailureException`, which `CommandBackOffs` retries without end.

**Archiving.** `RetentionJob.archive` deletes an order's rows from five tables in one transaction, after the replica was verified.
The primary then knows nothing about the id. The replica still holds it in `order_event_keys`, so a second order with that id
stops replication.

**Decoding.** `CommandDecoder` wraps every `SerializationException` in `UndecodableCommandException`, an
`IllegalArgumentException`, which is never retried. What the Confluent deserializer throws:

| Cause | Thrown | Today |
|---|---|---|
| Registry refuses the connection, unknown host | `SerializationException` caused by an `IOException` | dead-lettered at once: **the defect** |
| Registry times out | Kafka `TimeoutException` | retried, because the decoder does not wrap it |
| Registry answers 408, 500, 503 or 504; 502 | Kafka `TimeoutException`; `DisconnectException` | retried, for the same reason |
| Unknown schema id (404) | `SerializationException` caused by a `RestClientException`, which is no `IOException` | dead-lettered at once, correct |
| Not Avro (wrong magic byte), no class for the record | `SerializationException` without an I/O cause | dead-lettered at once, correct |
| Valid schema id, but the body is cut off or malformed | `SerializationException`, which can be caused by an `EOFException` or Avro's `InvalidNumberEncodingException`. **Both are `IOException`s** | dead-lettered at once, correct |

So TD-36 is narrower than the proposal says: a 503 is retried already. The last row is a trap for the fix: if every
failure with an I/O cause went to `ErrorClassifier` unwrapped, damaged records would be retried for two minutes.

**Closest examples:** the duplicate check in `PersistOrderTask` for the refusal, `HeldKeys` for a small JDBC component that takes part
in the command's transaction, and changelog 037 for an index that is built on a table in use.

Knowledge-base pages read: `architecture/concepts/idempotence.md`, `architecture/concepts/retention-and-archive.md`,
`architecture/patterns/kafka-messaging.md`, `domain/model/order.md`, `domain/interfaces/command-api.md`, FR-001, FR-004.

## Approach

**1. An order id is used once.** Three parts work together:

- **A unique index on `orders.order_id`** replaces the plain one. It decides between concurrent creates.
- **A table `archived_order_ids`** keeps the id of every archived order on the primary. `RetentionJob` writes it in the
  transaction that deletes the order.
- **One lookup before the insert** refuses a used id with a clear reason.

```mermaid
flowchart TD
  C[create] --> D{"clOrdId exists?"}
  D -- yes --> R1[refused as today]
  D -- no --> O{"create brought an orderId?"}
  O -- no --> I[insert]
  O -- yes --> U{"in orders or archived_order_ids?"}
  U -- yes --> R2["refused: orderId is already used"]
  U -- no --> I
  I -- uq_orders_order_id violated --> R2
  I -- ok --> E[append event as today]
```

| Class | Change |
|---|---|
| `service/command/UsedOrderIds` (new, `@Component`, `JdbcTemplate`) | `boolean isUsed(String orderId)` and `void recordArchived(String orderId)`. The only class that knows the table |
| `service/command/tasks/PersistOrderTask` | After the `clOrdId` check: if the create brought its id (`context.getGeneratedOrderId() == null`) and `isUsed`, refuse. A violation of `uq_orders_order_id` on the insert is refused the same way |
| `archive/RetentionJob` | Calls `recordArchived(orderId)` in the delete transaction, before the deletes. It builds its `UsedOrderIds` from its own `JdbcTemplate`, so its constructors stay as they are |
| `common/model/Order` | `@UniqueConstraint` for `uq_orders_order_id`, next to the existing one |

`isUsed` is **one SQL statement** over both tables:

```sql
select exists (select 1 from orders where order_id = ?)
    or exists (select 1 from archived_order_ids where order_id = ?)
```

One statement sees one snapshot. Archiving moves the id from one table to the other in one transaction, so the statement finds it in
one of them at any moment. Two separate statements in the wrong order could miss it.

**2. A registry outage is retried.** `CommandDecoder.decode` still catches `SerializationException`, but rethrows it unchanged when the
registry could not be reached. That is: its cause chain holds an `IOException` that is neither an `EOFException` nor an
`InvalidNumberEncodingException`. `ErrorClassifier` already treats such a failure as retryable, so the error handler retries it
within `retry-for` and dead-letters it after that. Everything else becomes an `UndecodableCommandException` as today.

`CommandListener.consume` counts `oms.commands.consumed{type="undecodable",outcome="failed"}` only for an
`UndecodableCommandException`. It will count every `RuntimeException` of the decoder, so attempts during an outage show up too.

## Contract Changes

None — no field or answer changes its shape. `orderId` stays optional on a create. The refusal is the 400 `CommandResult` with status
`FAILED` that a refused create gives today.

## Data & Persistence

New changelog `oms-core/src/main/resources/db/changelog/040-order-id-used-once.yaml`, included at the end of
`db.changelog-master.yaml`:

```yaml
databaseChangeLog:
  - changeSet:
      id: 040-tag-before-order-id-used-once
      author: oms
      changes:
        - tagDatabase: { tag: before-040-order-id-used-once }
  - changeSet:
      id: 040-archived-order-ids
      author: oms
      changes:
        - createTable:
            tableName: archived_order_ids
            columns:
              - column: { name: order_id, type: VARCHAR(255), constraints: { nullable: false, primaryKey: true, primaryKeyName: pk_archived_order_ids } }
      rollback:
        - dropTable: { tableName: archived_order_ids }
  - changeSet:
      id: 040-orders-order-id-unique
      author: oms
      runInTransaction: false
      changes:
        - sql: { sql: "SELECT set_config('lock_timeout', '2min', false) FROM pg_settings WHERE name = 'lock_timeout' AND setting::int BETWEEN 1 AND 119999" }
        - sql: { sql: "DROP INDEX CONCURRENTLY IF EXISTS uq_orders_order_id" }
        - sql: { sql: "CREATE UNIQUE INDEX CONCURRENTLY uq_orders_order_id ON orders (order_id)" }
        - sql: { sql: "DROP INDEX CONCURRENTLY IF EXISTS idx_orders_order_id" }
        - sql: { sql: "RESET lock_timeout" }
      rollback:
        - sql: { sql: "CREATE INDEX IF NOT EXISTS idx_orders_order_id ON orders (order_id)" }
        - sql: { sql: "DROP INDEX uq_orders_order_id" }
```

- **The index is built as in changelog 037:** concurrently, each statement on its own, with a raised lock limit, and dropped first in case
  an earlier build failed.
- **Existing databases keep their orders.** Two stored orders with one id cannot exist, because their first events would have
  clashed. If they do, the build fails and names the id.
- **No context,** so the replica is migrated too. The unique index cannot stop replication where it ran before: `order_event_keys` on the
  replica already refuses a second order with the same id.
- **`archived_order_ids` is not published.** It stays empty on the replica, and `ReplicaVerifier` does not compare it.
- **No backfill.** Ids archived before this ticket stay unknown, as the proposal assumes.
- **Write cost:** none for a create, since one index replaces another. Archiving adds one small insert per order.
- **Growth:** the table keeps one row per archived order for good, an estimated 100 bytes with its index. An order's events take kilobytes,
  so it stays small next to the 30 days of orders for years (estimated, not measured).

## Events & Messaging

- **Events and topics:** none change. A refused create writes only its `REFUSED` row in `command_log`.
- **Ordering:** while the registry is away, a command that needs a schema that is not cached blocks its partition for up to `retry-for`.
  The order of commands is kept. After that it is dead-lettered with its original bytes and holds its tree, as for any other outage.
- **Consumer idempotency:** a command that fails in the decoder has not been dispatched, so a retry cannot apply it twice.

## Domain, State & Orchestration

No state transition and no new pipeline step.

- **New refusal in `PersistOrderTask`:** `orderId <id> is already used by another order`. Like the duplicate `clOrdId` it is set with
  `markValidationFailed` and returned as a failed result without an exception, so the transaction rolls back.
- **Kafka:** `OrderCreateCmd` has the policy `FINAL`, so the listener acknowledges the refusal.
- **REST:** 400 with the reason in the `CommandResult`.
- **Precedence:** the order rules and limits run first, then `clOrdId`, then `orderId`. An order resent unchanged is therefore still
  reported as a duplicate `clOrdId`.
- **Concurrent creates:** the second insert waits for the first transaction. If that commits, the second is refused; if it rolls back, the
  second succeeds. If the wait reaches the lock limit (3 s), that is a concurrency failure, and the retry is then refused.

## Alternatives & Decisions

- **D1: A table of archived ids on the primary.** Rejected:
  - asking the replica, which AC-4 rules out, because it may be unreachable;
  - keeping the rows in `order_event_keys`, which has one row per event and is compared with the replica;
  - a hash or Bloom filter, which could refuse an unused id.
- **D2: Record every archived id, not only those that a sender chose.** A sender can also reuse an id that the OMS generated.
- **D3: A unique index rather than only a lookup.** Two creates can both pass a lookup. Rejected: telling version 1 apart in
  `OrderEventAppender`, which would leave the rule without a key on `orders` (P-08).
- **D4: The lookup runs only when the create brought its id.** Generated ids are ULIDs, so normal creates pay nothing. The unique index
  still covers them.
- **D5: The decoder tells bad data from an unreachable registry.** It excludes the two I/O exceptions that decoding bytes can raise. An
  unknown I/O error is then retried for two minutes, which loses nothing. Rejected: a list of network exceptions, where a missing entry
  would dead-letter valid commands.
- **D6: `ErrorClassifier` stays as it is.** It has the same blind spot: in the other services a cut-off record is retried for the window
  before it is dead-lettered. That only delays, and it is outside this ticket's scope.
- **Changed during implementation:** `EventLogCoverageCheck` no longer handles two `orders` rows with one id, because the unique index
  rules that out.
- **D7: No dependency or build change.**

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| The unique index cannot be built within the lock limit | The start fails, and the next one drops the invalid index and builds again (as for 037) |
| An existing test or tool creates two orders with one `order_id` | The whole `integrationTest` suite and the stack scenarios run in `spec verify` |
| The window lasts longer than two minutes | `windowBackOff` counts only the waits. Each attempt also takes the registry client's own time, which is already bounded per attempt today |
| A Confluent upgrade changes the exceptions | `CommandDecoderTest` runs the real deserializer against an HTTP stub, one case per row of the table in Context |
| A rollback to before 040, also one to before 039 that 039 then refuses, drops `archived_order_ids` with its ids | Accepted in a development environment; the retention page says so. Found in the acceptance review |
| `db-cleanup.ps1` empties `orders` but not the replica, so those ids count as unused on the primary | Unchanged. The script keeps `archived_order_ids`, and its comment says so |

## Test Strategy

Test classes are below `oms-core/src/test/java/org/omslab/core/`. The tests marked **(fails first)** reproduce a defect before its fix.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `integration/OrderIdReuseIntegrationTest#usedOrderIdOverKafkaIsRefusedAndThePartitionMovesOn` (new, fails first) | One `REFUSED` row that names the `orderId`, no `FAILED` row, no dead letter; a command behind it on the same partition is applied |
| AC-2 | integration | `integration/OrderIdReuseIntegrationTest#usedOrderIdOverRestIs400` (new, fails first) | 400, status `FAILED`, the message names the `orderId` |
| AC-3 | integration | Both tests above, through a shared assertion | The order row, its events and its outbox rows are equal before and after; one order has the id, none has the new `clOrdId` |
| AC-4 | integration | `integration/ArchivedOrderIdIntegrationTest#archivedOrderIdIsRefusedWhileTheReplicaIsAway` (new, fails first; archive world of its own) | An order is archived. The replica database then refuses connections (`ALLOW_CONNECTIONS false`, sessions ended). The create over Kafka is refused as in AC-1. After the replica is back, a later closed order is replicated and archived |
| AC-5 | integration | `integration/OrderIdReuseIntegrationTest#concurrentCreatesWithOneOrderIdGiveOneOrder` (new, fails first) | The first create is held open in its transaction until the second waits for it in `pg_locks`; then one is applied, the other is refused, and one order exists |
| AC-5 | unit | `service/command/tasks/PersistOrderTaskTest#orderIdConstraintViolationIsRefused` (new) | A violation of `uq_orders_order_id` is a refusal without an exception; any other violation is still thrown |
| AC-6 | integration | `integration/OrderIdFormatIntegrationTest#legacyOrderIdKeepsWorking`, `#createAssignsUlidOrderId` (existing) | An unused id is kept, and a missing one is generated |
| AC-6 | unit | `service/command/tasks/PersistOrderTaskTest#generatedIdIsNotLookedUp` (new) | No lookup for an id that the OMS generated |
| AC-7 | unit | `config/CommandDecoderTest` (new, HTTP stub): `#refusedConnectionIsRetryable` (fails first), `#unavailableRegistryIsRetryable` | For a refused connection and for a 503, `ErrorClassifier.isRetryable` holds, and the same decoder decodes the record once the registry is back |
| AC-7 | integration | `integration/RegistryOutageIntegrationTest#commandIsAppliedOnceWhenTheRegistryReturns` (new, fails first; world of its own) | Once with a refused connection, once with 503: one event, no dead letter, no row in `held_command_keys` |
| AC-8 | integration | `integration/RegistryOutageIntegrationTest#commandIsDeadLetteredAfterTheWindow` (new) | More than one attempt is counted, then one dead letter with the original bytes |
| AC-9 | unit | `config/CommandDecoderTest#badRecordsAreUndecodable` (new) | No Avro, an unknown schema id (404), a cut-off body and a malformed number all give `UndecodableCommandException` |
| AC-9 | integration | `integration/CommandDeadLetterIntegrationTest#unhandledUndecodableAndGarbageKeepTheirBytes` (existing) | One attempt and one dead letter for each bad record |

**Changelog 040:** `integration/OrderIdUniqueMigrationIntegrationTest` (new) migrates a database with orders and keeps their rows, repairs an
invalid index, and rolls back to the tag.

**How `RegistryOutageIntegrationTest` controls the registry:** a `@Primary` `CommandDecoder` bean reads its schemas from an HTTP stub, which takes
them from the tests' mock registry. The client's own retries are off, so the 3 s retry window of the tests is the one measured. Each test
uses a command type that the decoder has not seen yet, so its schema is not cached.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract involved |
| P-02 | Specification before code, generated models only | n/a | No API or message changes |
| P-03 | Never edit generated code | comply | No generated code touched |
| P-04 | Contracts evolve compatibly | comply | No change of shape; a retryable 409 that could never succeed becomes a final 400 |
| P-05 | Every state change is recorded in the event log | comply | A refused create changes no order; applied creates append as today |
| P-06 | Kafka only through the transactional outbox | comply | No new publishing; dead letters go through the existing error handler |
| P-07 | Schema changes through new Liquibase changesets | comply | New changelog 040; 001 to 039 are not edited |
| P-08 | Concurrency and idempotency are explicit | comply | `uq_orders_order_id` guards concurrent creates; `archived_order_ids` has a primary key and is written in the archiving transaction |
| P-09 | Commands and queries stay separate | comply | Only the command path and the retention job change |
| P-10 | State transitions go through the state machine and task pipeline | comply | The check sits in the existing `PersistOrderTask`; no transition changes |
| P-11 | Layering and conventions | comply | `UsedOrderIds` follows `HeldKeys`; constructor injection |
| P-12 | Jackson 3 only | comply | No new data binding in production code |
| P-13 | Errors and validation follow the framework specs | comply | The refusal has the same form as a duplicate `clOrdId`; no exception is swallowed |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | See Test Strategy; both defects are reproduced before the fix |
| P-15 | Observability | comply | The refusal gets the dispatcher's one line with `orderId` and `clOrdId`; failed decode attempts are counted in `oms.commands.consumed` |
| P-16 | Security | comply | SQL uses parameters. The reason repeats only the id that the sender sent; it confirms that the id exists, without details of the order |
| P-17 | Simplicity and dependencies | comply | One small class, one table, one index in place of another; no dependency |
| P-18 | Modules build standalone | comply | Only oms-core changes; `oms-kafka-errors` is not touched |
| P-19 | Documentation follows behaviour | comply | See Knowledge Base Updates |

## Knowledge Base Updates

All below `oms-knowledge-base/`:

- `architecture/concepts/idempotence.md`: a row for the `orderId` of a create, the REST and Kafka answers, and "Archiving frees the ids" narrowed
  to the `clOrdId`.
- `architecture/concepts/retention-and-archive.md`: archiving records the id; the paragraph about TD-35 goes.
- `architecture/patterns/kafka-messaging.md`: what the command decoder retries and what it dead-letters at once.
- `domain/model/order.md`: `order_id` has a unique key; the bullet about the defect goes.
- `domain/interfaces/command-api.md`: `OrderCreateCmd` may bring an unused `orderId`; a used one gives 400.
- `capabilities/functional-requirements/FR-104-refuse-a-used-order-id.md` (new), linked from the folder's `index.md` and from
  `capabilities/order-capture.md`.
- `capabilities/use-cases/UC-001-submit-order.md`: the refusal as an alternative flow.
- `infrastructure/observability.md` (what `undecodable` counts during a registry outage), `architecture/concepts/state-store.md` and
  `architecture/context/c4-model.md` (the new table). Added during implementation: they describe what changed.
- `architecture/technical-debt/technical-debt-register.md`: TD-35 and TD-36 go.
- `log.md`: an entry for the ticket.

Outside the knowledge base: the header comment of `oms-core/scripts/db-cleanup.ps1`.
