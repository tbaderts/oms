# Design — SPEC-0149: Hold a key's commands behind a dead-lettered command

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **The command consumer.** `CommandListener.consume(ConsumerRecord<String, byte[]>)` decodes the
  record, converts it to the command API's model and calls `CommandDispatcher.dispatch(command,
  CommandOrigin.kafka(producer, receivedAt))`. It counts `oms.commands.consumed{type, outcome}`
  with the outcomes `applied`, `refused` and `failed`.
- **The error handler** (`KafkaConsumerConfig.commandErrorHandler`) decides per failure:
  `CommandBackOffs.backOffFor` (a kept refusal of a venue fact is not retried, a concurrency
  failure is retried until it clears), then `ErrorClassifier`. A record that is given up goes
  through one `DeadLetterPublishingRecoverer`, whose destination function logs, counts
  `deadLetterMetrics.deadLettered(...)` and returns `<topic>.oms-core.DLT`; its header function
  adds `dlt-source`. The offset is committed after the dead letter is written.
- **Record keys.** The outbox keys its messages by the root order id. Command senders key by the
  order the command addresses: the simulator sends `kafkaTemplate.send(topic, orderId, command)`,
  and a create is keyed by what the client chooses. So for a child order the record key is the
  child's id, not the root's. `orders.root_order_id` names the tree.
- **The dispatcher** is the one place every entry path passes (REST, Kafka, the schedulers). It
  runs the command in one transaction and writes the command log: APPLIED inside the transaction,
  REFUSED or FAILED after it.
- **The schedulers** (`OrderExpiryService`, `EndOfDayService`) dispatch one command per order with
  `CommandOrigin.scheduler(...)`, catch failures per order and count them in
  `oms.end-of-day.failures{step, venue}`.
- **Redrive.** `CommandRedriveService` reads one record of the dead-letter topic, copies key,
  value and the headers that are not dead-letter headers, adds `oms-redrive-of`
  (`REDRIVE_HEADER`), and writes it to the command topic. A record that must not be redriven is
  refused with `NotRedrivableException` (`422`, `urn:oms:error:not-redrivable`). The dead letter
  carries the original position in `kafka_dlt-original-topic`, `-partition` and `-offset`.
- **The streaming service** (`KafkaEventStreamProvider`) emits each consumed order message to a
  sink all subscriptions share. It filters per subscription against the versions of that
  subscription's snapshot; a redelivered or late message after that is not filtered.
- **Dashboards.** `oms-pipeline` has "Dead letters / s" as panel 21; its highest panel id is 33.
- Changelogs go up to 029.

Closest example: SPEC-0135, which added `VenueFactRefusedException` and its path through the
error handler, and the outbox's hold behind a parked row.

## Approach

### 1. The table of holds

One row per dead-lettered command record (Data & Persistence): the record's position, its key,
the root order id of the tree it belongs to when that is known, why it was dead-lettered, and
when it was redriven.

- **An order is held** while a row exists whose `record_key` is the order's id, or whose
  `root_order_id` is the root of the order's tree. A hold therefore covers the whole order tree:
  a client's cancel request on the parent is held while a fill of its market order waits as a
  dead letter.
- A row for a record that names no known order (a create, a record that cannot be decoded) holds
  by its record key only.
- New component `org.example.oms.service.command.HeldKeys` (`JdbcTemplate`) is the only code that
  reads or writes the table.

### 2. Writing a hold

In the recoverer's destination function, before the dead letter is sent, for every record with a
key:

```sql
INSERT INTO held_command_keys (topic, record_partition, record_offset, record_key, root_order_id, cause, held_at)
VALUES (?, ?, ?, ?, (SELECT coalesce(root_order_id, order_id) FROM orders WHERE order_id = ?), ?, now())
ON CONFLICT DO NOTHING
```

- `cause` is the simple name of the failure's root cause, the value the dead-letter metric uses.
- A record that is dead-lettered again after a redelivery hits the primary key and changes
  nothing (AC-9).
- If the insert fails, the function throws and the record is redelivered: there is no dead letter
  without its hold.
- Every dead-lettered command holds, the held ones of part 3 included. So a key stays held until
  each of its dead letters has been dealt with (AC-5).
- A duplicate that is acknowledged and a concurrency failure that is retried never reach the
  recoverer (AC-10).

### 3. Refusing a command of a held order

`CommandOrigin` gets an optional `KafkaRecord record` (topic, partition, offset, key, and the
hold a redriven record refers to); `CommandListener` passes it. In
`CommandDispatcher.runInTransaction`, before `route`:

```java
heldKeys.heldBehind(orderIdOf(command), origin)
        .ifPresent(hold -> { throw new KeyHeldException(orderIdOf(command), hold); });
```

`heldBehind` is one statement on the command's connection:

```sql
SELECT topic, record_partition, record_offset FROM held_command_keys
WHERE (record_key = :orderId OR record_key = :recordKey
       OR root_order_id = (SELECT coalesce(root_order_id, order_id) FROM orders WHERE order_id = :orderId))
  AND NOT (topic = :topic AND record_partition = :partition AND record_offset >= :offset)
ORDER BY held_at, record_offset LIMIT 1
```

- The last condition applies to Kafka commands only: a record is not held by its own row or by a
  later record of its partition, so a dead-lettered record that is redelivered is handled as it
  was the first time.
- A redriven record (part 4) is not checked.
- The exception rolls the transaction back. The dispatcher writes a REFUSED row to the command
  log with the reason `Held behind <topic>/<partition>/<offset>` and rethrows.

What each entry path does with `KeyHeldException`:

| Path | Behaviour |
|---|---|
| Kafka | `CommandBackOffs.backOffFor` gives it no retry, like a kept refusal. The recoverer writes it to the dead-letter topic with the header `dlt-held-behind: <topic>/<partition>/<offset>`, logs one WARN line, writes its hold (part 2), and the offset is committed (AC-2). The listener counts it with the new outcome `held` |
| REST | `GlobalExceptionHandler` answers `409`, type `urn:oms:error:key-held`, with `orderId` and `heldBehind` (AC-6) |
| Schedulers | `OrderExpiryService` and `EndOfDayService` catch it per order, log at INFO and count `oms.end-of-day.skipped{step, venue}`. The order is picked up again by the next run after the release (AC-7) |

Commands of other orders are not touched (AC-3). Any instance sees a hold as soon as it is
committed, because the check reads the table (AC-8).

### 4. Redrive and release

`CommandRedriveService.doRedrive`, for a dead letter whose original position has a row:

1. **Order.** If the same tree has an earlier row (by `held_at`, then offset) with `redriven_at`
   empty, the call is refused with `NotRedrivableException`: `Redrive <position of the earlier
   dead letter> first`. So a tree's dead letters can only be redriven in their original order.
2. The redriven record gets one more header, `oms-redrive-hold: <original topic>/<partition>/<offset>`,
   and the row's `redriven_at` is set after the write is confirmed.
3. `dlt-held-behind` is dropped like the other dead-letter headers.

The consumer treats a record with `oms-redrive-hold` as follows:

- It is dispatched without the check of part 3.
- When it has been handled without an exception (applied, or refused and acknowledged), the
  listener deletes the row it refers to.
- When it is dead-lettered again, the recoverer writes the new row and deletes the old one. The
  tree stays held behind the new dead letter.
- A redelivery after a crash repeats the same steps; the delete of a missing row does nothing.

The tree is free when its last row is gone. A command that arrives between two redrives finds a
row and is held (AC-5). In the example of the proposal, the fill and the cancel are redriven in
that order, applied in that order, and the tree is released after the cancel (AC-4).

A dead letter without a row (written before this change, or released by hand) is redriven as
today.

### 5. What an operator sees

- **Gauge `oms.commands.held_keys`**: the number of held trees,
  `count(DISTINCT coalesce(root_order_id, record_key))`. `HeldKeys` refreshes it after each hold
  and release it performs, and every 15 seconds on the scheduler leader
  (`oms.commands.held-keys.refresh`, read as the orders-by-state gauge is).
- **Dashboard `oms-pipeline`**: panel 34 "Held order trees", next to "Dead letters / s":
  `max(oms_commands_held_keys{service_name="oms-core"})`.
- **Runbook `oms-dead-letters`**: a step "A held key": the query that lists a tree's holds in
  order, redriving them one by one with the existing endpoint, what the `422` of an out-of-order
  redrive means, and how to release a hold without redriving (delete the row; the command is then
  lost on purpose).
- No new alert: `oms-dead-letters` fires for the first dead letter, and every held command is one
  more.

### 6. The consumer rule and the streaming service

- `kafka-messaging.md` states the rule: for an order, a consumer ignores a message whose version
  is at or below the last one it applied.
- oms-streaming-service: new class `org.example.streaming.service.LateVersionFilter`, a bounded
  map from order id to the highest `eventId` emitted (least recently used entries leave first;
  `streaming.late-version-filter.max-orders`, default 100,000). `KafkaEventStreamProvider` asks it
  before it emits an order message to the shared sink and drops a message that is not newer,
  counting `streaming.order.events.dropped{reason="late-version"}`.
- The map is empty after a restart, so the first message of each order passes; the
  per-subscription filter against the snapshot still applies.
- Execution messages are not changed: they have their own natural key.

Mapping of the proposal's What Changes: a dead letter holds its key → parts 1 and 2; a command
for a held key → part 3; other keys → part 3; redrive in order and release → part 4; visibility →
part 5; the consumer rule and the streaming service → part 6.

## Contract Changes

`oms-cmd-api.yml`, the `409` response of `POST /command/execute`, additive:

```yaml
        '409':
          description: >-
            Conflict, as Problem+JSON. Either the command's commandId was already applied to the
            order (type urn:oms:error:duplicate-command), or the order changed concurrently and the
            command can be retried (type urn:oms:error:concurrent-modification), or the order's
            tree is held behind a dead-lettered command until an operator has redriven it (type
            urn:oms:error:key-held, with orderId and heldBehind).
```

Avro: none. Record headers are not part of a schema; the two new ones are in Events & Messaging.

## Data & Persistence

One new changelog `0NN-held-command-keys.yaml`, with the next free number when the ticket is
implemented, included in `db.changelog-master.yaml`.

```yaml
- changeSet:
    id: 0NN-tag-before-held-command-keys
    changes:
      - tagDatabase: { tag: before-0NN-held-command-keys }
- changeSet:
    id: 0NN-held-command-keys
    changes:
      - createTable:
          tableName: held_command_keys
          columns:
            - column: { name: topic, type: VARCHAR(255), constraints: { nullable: false } }
            - column: { name: record_partition, type: INT, constraints: { nullable: false } }
            - column: { name: record_offset, type: BIGINT, constraints: { nullable: false } }
            - column: { name: record_key, type: VARCHAR(255), constraints: { nullable: false } }
            - column: { name: root_order_id, type: VARCHAR(255) }
            - column: { name: cause, type: VARCHAR(255) }
            - column: { name: held_at, type: TIMESTAMPTZ, constraints: { nullable: false } }
            - column: { name: redriven_at, type: TIMESTAMPTZ }
      - addPrimaryKey:
          tableName: held_command_keys
          columnNames: topic, record_partition, record_offset
          constraintName: pk_held_command_keys
      - createIndex: { tableName: held_command_keys, indexName: idx_held_command_keys_record_key, columns: [ { column: { name: record_key } } ] }
      - createIndex: { tableName: held_command_keys, indexName: idx_held_command_keys_root_order_id, columns: [ { column: { name: root_order_id } } ] }
    rollback:
      - dropTable: { tableName: held_command_keys }
```

- The position is that of the record in the command topic, which is what the dead letter's
  `kafka_dlt-original-*` headers carry.
- No entity: the table is read and written with `JdbcTemplate`, so `ddl-auto: validate` is not
  involved.
- Not published to the replica and not touched by the retention job. A row lives until its dead
  letter is redriven and handled, or an operator deletes it.
- A record key longer than 255 characters is cut; such a key names no order.

## Events & Messaging

- **The command dead-letter topic** also receives held commands. They carry the same headers as
  every dead letter plus `dlt-held-behind`. Their value and key are unchanged, so they are
  redriven like any other.
- **A redriven command** carries `oms-redrive-hold` next to `oms-redrive-of`.
- **Idempotency.** A redriven command is deduplicated by its `commandId` or `execId` as before.
  A held command that is redelivered writes the same hold row once and a second copy to the
  dead-letter topic, as a redelivered dead letter does today.
- **Ordering.** Within a partition, held records are in the dead-letter topic in offset order.
  Across partitions of one tree the order is the time they were held.
- **Consumers of `orders`**: the rule of part 6. The streaming service drops a late version.

## Domain, State & Orchestration

No order state or transition changes. A held command changes nothing: it is refused before its
pipeline runs.

| Entry path | Answer for a command of a held tree |
|---|---|
| Kafka | dead letter marked `dlt-held-behind`, offset committed, command log REFUSED |
| REST | `409` `urn:oms:error:key-held`, title "Order Held", detail `Order <id> is held behind a dead-lettered command (<position>)`, command log REFUSED |
| Scheduler | skipped and counted, command log REFUSED |

## Alternatives & Decisions

- **D1 — A hold covers the order tree, found through `orders.root_order_id`.** The proposal calls
  the record's key the root order id. That holds for the outbox, not for command senders: the
  simulator keys a child order's commands by the child's id. Holding only that key would let a
  command on the parent run ahead of the child's dead-lettered fill. The row keeps the record key
  as well, so a record that names no order still holds what was sent with its key.
- **D2 — The check is in the dispatcher, in the command's transaction.** Alternatives: in the
  listener before decoding (covers Kafka only), or a task in every pipeline (fifteen places).
  The dispatcher covers the three entry paths with one statement on the connection the command
  uses anyway.
- **D3 — The table is read for every command; there is no cache.** A cache per instance would
  save one statement per command and need invalidation across instances for REST, the schedulers
  and a partition that moves. The statement is two index probes in a table that is empty almost
  always. The load test of SPEC-0144 measures it; a cache can follow if it shows.
- **D4 — A held Kafka command travels the existing dead-letter path as an exception**, like
  `VenueFactRefusedException`. No second way to write to the dead-letter topic.
- **D5 — The hold is released when the redriven record has been handled, not when it is sent.**
  Otherwise a REST command could run between the redrive call and the redriven record's arrival.
- **D6 — Out-of-order redrives are refused.** The proposal leaves the order to the operator; one
  comparison in the redrive call makes the wrong order impossible instead of documented.
- **D7 — The late-version filter is a bounded map in memory.** A durable record of the last
  version per order would be a second state store for a blotter that reloads its snapshot anyway.
- No new dependency and no build change.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| One more statement on every command | Two index probes in the command's transaction; measured by SPEC-0144; D3 names the fallback |
| A tree stays held because nobody redrives | The gauge and the panel show it; `oms-dead-letters` fires with every held command; the proposal defers an alert on the age of a hold |
| A refused venue fact that has nothing to do with ordering holds its tree | The proposal decides that every dead letter holds; the runbook says how to release without redriving |
| A redrive is refused because an earlier dead letter is still open | The `422` names the one to redrive first |
| The hold is written and the dead letter is not (the send fails) | The record is redelivered and handled as before, because a record is not held by its own row |
| A sender forges `oms-redrive-hold` to pass a hold | Only services with write access to the command topic could; the header is documented as reserved for the redrive |
| SPEC-0141 logs a failed dispatch as an error line | The held outcome is logged at WARN; whichever ticket is implemented second adds the case |
| SPEC-0146 writes REDRIVE rows from the same redrive service | Separate edits in the same method; implemented one after the other |
| The streaming filter drops a message after an order id is reused | Order ids are not reused |

## Test Strategy

`HeldKeyIntegrationTest` is a new class in `org.example.oms.integration` (Kafka and PostgreSQL by
Testcontainers). A fault is injected with a spied task that throws a not-retryable exception for
one command id.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `HeldKeyIntegrationTest#aDeadLetteredCommandHoldsItsKey` | One row with the record's key, topic, partition and offset; `oms.commands.held_keys` is 1 |
| AC-2 | integration | `HeldKeyIntegrationTest#aLaterCommandOfTheKeyIsHeld` | A valid cancel after a dead-lettered fill: no new event, a dead letter with `dlt-held-behind`, the consumer group's offset is past it, a REFUSED row with `Held behind` |
| AC-3 | integration | `HeldKeyIntegrationTest#anotherKeyOnThePartitionIsApplied` | A command of another order with a key in the same partition is applied |
| AC-4 | integration | `HeldKeyIntegrationTest#redrivingInOrderRestoresTheSequence` | Fill then cancel redriven: the fill's event has the lower version, `cumQty` includes the fill, the table has no row for the tree, the gauge is 0 |
| AC-4 | integration | `HeldKeyIntegrationTest#anOutOfOrderRedriveIsRefused` | Redriving the cancel first: `422` naming the fill's position |
| AC-5 | integration | `HeldKeyIntegrationTest#aCommandBetweenTwoRedrivesIsHeld` | After the first of two redrives a new command is dead-lettered as held |
| AC-6 | integration | `HeldKeyIntegrationTest#aRestCommandOfAHeldOrderAnswers409` | `409`, `urn:oms:error:key-held`, `heldBehind` set; no event. Also for the parent of a held child order (D1) |
| AC-6 | unit | `GlobalExceptionHandlerTest#aHeldKeyIsAConflict` (the class is new unless an earlier ticket has added it) | The problem's status, type, title and properties |
| AC-7 | integration | `HeldKeyIntegrationTest#expirySkipsAHeldOrderAndExpiresItAfterRelease` | `oms.end-of-day.skipped{step="expire"}` rises by 1 and the order is not expired; after the rows are gone the next run expires it |
| AC-8 | integration | `TwoInstanceIntegrationTest#aHoldWrittenByOneInstanceHoldsOnTheOther` | A hold row written through the first context; a command dispatched in the second is refused as held |
| AC-9 | unit | `HeldKeysTest#holdingTheSameRecordTwiceKeepsOneRow` (PostgreSQL by Testcontainers, tagged integration) | Two calls for one position leave one row |
| AC-9 | integration | `HeldKeyIntegrationTest#aRedeliveredDeadLetterIsNotHeldByItsOwnRow` | The record dispatched again from its own position fails as before, not as held |
| AC-10 | unit | `CommandListenerTest#aDuplicateAndAConcurrencyFailureHoldNothing`, `KafkaConsumerConfigTest#aHeldKeyIsNotRetried` | No call to `HeldKeys.hold`; `KeyHeldException` gets the no-retry back-off |
| AC-11 | unit (oms-streaming-service) | `KafkaEventStreamProviderTest#aLateVersionIsNotEmitted`, `LateVersionFilterTest#dropsAtOrBelowTheLastVersion`, `#forgetsTheLeastRecentlyUsedOrder` | Versions 4, 5, 4 of one order: subscribers get 4 and 5 once; the counter rises by 1; the map stays within its bound |
| AC-12 | docs | `node tools/docs-check/docs-check.mjs --root ..` and `okf-check` (the oms-knowledge-base module's verify), plus `AlertRulesProvisioningTest#everyRuleCarriesItsAnnotationsAndLinksAnExistingPanel` | The pages are valid and linked; the verification quotes the rule in `kafka-messaging.md` and the runbook step |
| (dashboard) | integration | `GrafanaDashboardsTest` (existing) | Panel 34 queries a known metric |
| (redrive header) | unit | `CommandRedriveServiceTest#aRedriveOfAHeldRecordCarriesItsHoldAndDropsHeldBehind` | `oms-redrive-hold` present, `dlt-held-behind` absent, `redriven_at` set |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | The `409` description changes in `oms-contracts/src/main/openapi/oms-cmd-api.yml` only |
| P-02 | Specification before code, generated models only | comply | The contract text changes first; no model changes |
| P-03 | Never edit generated code | n/a | No generated code touched |
| P-04 | Contracts evolve compatibly | comply | One more problem type under an existing status; headers are additive |
| P-05 | Every state change is recorded in the event log | comply | A held command changes no state; when it is redriven and applied its event is appended as usual |
| P-06 | Kafka only through the transactional outbox | comply | Nothing new is published; dead letters and redrives keep their existing, approved paths |
| P-07 | Schema changes through new Liquibase changesets | comply | A new changelog with a tag and a rollback |
| P-08 | Concurrency and idempotency are explicit | comply | The hold insert is idempotent on the record's position; the check runs in the command's transaction; release follows handling; AC-8 and AC-9 test both |
| P-09 | Commands and queries stay separate | comply | Only the command path changes |
| P-10 | State transitions go through the state machine and task pipeline | comply | A held command is refused before the pipeline; an applied one goes through it unchanged |
| P-11 | Layering and conventions | comply | One component owns the table; the dispatcher, the listener and the error handler call it |
| P-12 | Jackson 3 only | n/a | No JSON handling |
| P-13 | Errors and validation follow the framework specs | comply | A problem detail with its own `urn:oms:error:` type; the redrive refusal uses the existing not-redrivable problem |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has a test above; AC-12 is a documentation criterion checked by the documentation checks and quoted in the verification |
| P-15 | Observability | comply | A gauge, a counter outcome, a skipped counter, a dashboard panel, WARN lines with positions, a runbook step |
| P-16 | Security | comply | No new endpoint; the reserved header is documented; the redrive stays an operator action |
| P-17 | Simplicity and dependencies | comply | One table, one component, the existing dead-letter path; no cache, no dependency |
| P-18 | Modules build standalone | comply | oms-contracts, oms-core and oms-streaming-service each build on their own |
| P-19 | Documentation follows behaviour | comply | The pages below are updated |

## Knowledge Base Updates

- `oms-knowledge-base/architecture/patterns/kafka-messaging.md` — the consumer rule on versions;
  the hold behind a dead-lettered command; the headers `dlt-held-behind` and `oms-redrive-hold`;
  that command records are keyed by the order they address and a hold covers the tree.
- `oms-knowledge-base/infrastructure/observability.md` — the gauge, the skipped counter, the
  `held` outcome, the panel, and the runbook step under `oms-dead-letters`.
- `oms-knowledge-base/domain/interfaces/command-api.md` — the `409` `key-held`.
- The redrive documentation (`oms-knowledge-base/domain/interfaces/` admin section) — the order
  rule and the release.
- `oms-knowledge-base/domain/interfaces/message-api.md` — what a consumer does with a late
  version.
- `oms-knowledge-base/architecture/assessments/architecture-review-2026-12-16.md` and `log.md` —
  R-7 and R-8 closed.
- `oms-core/grafana/dashboards/oms-pipeline.json` — panel 34.
- `CLAUDE.md` — the dead-letter note under Monitoring.
