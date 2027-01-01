# Design — SPEC-0190: Give the order version one name everywhere

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **Where the number is made.** `OrderEventAppender.appendOrderEvent` (oms-core, `service/`) takes `order.getTxNr() + 1`,
  sets it on the order, writes the `order_events` row and stages the outbox row. It returns the version as a `long`.
  Tasks pass it on under the context key `eventVersion`.
- **Where messages get it.** `OutboxPayloads` builds `OrderMessage` and `Execution` from pointer rows and gives them
  `outbox.aggregate_version`. `StageOrderExecutionTask` and the bust path of the appender stage complete messages.
- **How events are numbered.** `OrderEvent.id` comes from `order_event_seq` in blocks of 50 per instance (SPEC-0047), so
  with two instances a later event can have a lower id. SPEC-0188 made the one decision that depended on ids use
  versions, and `EventOrderArchitectureTest` keeps it that way.
- **What orders the writes to a tree.** `TreeLock` locks the root order's row first, before any event of the tree is
  written, and holds it until the transaction ends.
- **The execution row.** `Execution.recordReversal` sets `bustedAtVersion` and leaves `orderVersion` at the version that
  applied the fill. The Kafka message of the bust carries the version of the bust.
- **Consumers.** `KafkaEventStreamProvider` (streaming) and `rowId.ts` (oms-ui) use the version to drop older updates,
  `OrderTracker.ts` (mission-control) to drop repeated ones, and `ExchangeEngine` (simulator) to build command ids.
- **Closest examples.** Changelog 033 for a change to `order_event_keys` on primary and replica, changelog 010 for the
  last change to this number, and `kb-coverage.test.mjs` for a check that reads several modules.
- **Pages read.** `framework/event-log.md`, `architecture/concepts/event-sourcing.md`, `domain/model/glossary.md`,
  `domain/interfaces/message-api.md`, `infrastructure/local-docker-stack.md`.

## Approach

```mermaid
sequenceDiagram
  participant T as Task
  participant A as OrderEventAppender
  participant DB as PostgreSQL
  participant R as OutboxRelay
  participant K as Kafka
  T->>A: append (root order is locked)
  A->>DB: nextval(order_event_seq), insert order_events (id, version)
  A->>DB: insert outbox (event_id, order_version, message_key)
  A-->>T: AppendedEvent(eventId, orderVersion)
  R->>DB: read outbox row, snapshot by (order_id, version)
  R->>K: OrderMessage / Execution (eventId, version or orderVersion)
```

### oms-core

- **`AppendedEvent(long eventId, long orderVersion)`** (new record in `service/`) is what every `append…` method of
  `OrderEventAppender` returns. `LifecycleRecord` holds it in place of its `version`. Tasks put it in the context under
  one key, `AppendedEvent.KEY`, which replaces `eventVersion`; `RecordPlacementTask` uses `CLIENT_EVENT` for the client
  order's event. `RippleToParentTask`, `FanOutToChildrenTask` and `StageOrderExecutionTask` read it from there.
- **Outbox rows** get `eventId` from it. `StagedMessage` becomes
  `(topic, messageKey, orderId, eventId, orderVersion, payload)`.
- **`OrderEvent`** draws its ids with `allocationSize = 1`.
- **`Execution`**: `recordApplied` sets `orderVersion` and `appliedAtOrderVersion`. `recordReversal` always sets
  `orderVersion`, and `reversedAtOrderVersion` only the first time, as `bustedAtVersion` today.
- **`ExecutionRepository`**: `findInForceAt` and `notionalInForceAt` compare `appliedAtOrderVersion` and
  `reversedAtOrderVersion`. This keeps replay correct now that `orderVersion` moves.
- **Pointer rows** still give the message the version of the outbox row, not that of the execution row: a fill can be
  published after its bust was stored, and must then still carry its own version.
- **Renamed classes**: `CheckExpectedVersionTask` → `CheckExpectedOrderVersionTask`. `OrderSearchResult` is removed,
  because it only carried the second copy of the version; the search returns `Page<Order>`. The
  `…WithEventVersion` methods of `QueryOrderDtoMapper` are removed for the same reason.
- **Snapshots**: the JSON field is `version`. `TxNrIsEventVersionStep` is removed, `SnapshotUpcasters.STEPS` is empty
  and `OrderEventSchemaVersion.CURRENT` starts again at 1 (D5).
- **Names outside tables and contracts**: the span attribute `oms.aggregate_id` becomes `oms.message_key`. The outbox
  dead-letter document has `messageKey`, `orderVersion` and `eventId` in place of `key` and `aggregateVersion`.
  `EventLogCoverageCheck.Finding.txNr` becomes `orderVersion`, also in the reconciler's log lines.
- **`aggregateType`** keeps its name; it says what kind of message a row holds.

### Consumers

- **Streaming service**: `OrderDto` and `OrderEvent` have `version` in place of `eventId`; `sequenceNumber` is removed.
  `ExecutionEvent` has `orderVersion` in place of `sequenceNumber`, because a leave event has no execution to read it
  from. A snapshot row and a live message now mean the same by `orderVersion`, so the comments about the difference go.
  The version comparisons stay as they are. `orderVersion` stays out of the stream filters, because the metamodel does
  not offer it; the comment in `FilterFields` gives that reason.
- **Exchange simulator**: `Cause` holds the real `eventId`, sent as `causationId`. `ExchangeEngine.commandId` uses
  `version`, so command ids look as before and stay the same when a message is delivered again.
- **oms-ui**: `rowVersionOf` reads `version` for orders. `useLiveObject` no longer copies `eventId` to `txNr`. The label
  "Transaction Number" becomes "Version". The history joins commands by `orderVersion`. The outbox view shows
  `orderVersion` and `messageKey`.
- **Scripts and request templates**: commands in `oms-core/scripts/*.ps1` and `tools/api-templates/*.http` send
  `apiVersion`, and so do `orderTicket.ts` (oms-ui) and `LoadGenerator.ts` (mission-control). oms-core would ignore the
  old `version` without an error.
- **mission-control**: `EventConsumer` and `OrderTracker` use `version` for orders. `write-cost-db.mjs` names the new
  columns.

### Check for old names (AC-10)

- `tools/okf-check/test/version-names.test.mjs` (new) searches the main sources of all modules. It runs in CI and in
  `spec verify` of oms-knowledge-base without a new command. It skips the changelogs up to 038, generated code and tests.
- It forbids these everywhere, also inside method names and in snake case: `txNr`, `eventVersion`, `sequenceNumber`,
  `aggregateVersion`, `aggregateId`, `expectedVersion`, `causedByVersion`, `bustedAtVersion`.
- It forbids `eventId` in the streaming service and mission-control, where it only ever meant the version.
- `eventId`, `version` and `transaction` are ordinary words elsewhere. `VersionNamesContractTest` (oms-contracts) checks
  them by schema and field. `VersionNamesSchemaIntegrationTest` (oms-core) checks every column of the migrated schema.
  Of `transaction`, the search also forbids the uses as a field: `order_events.transaction`, `{@code transaction}` and
  `getTransaction(`.

## Contract Changes

**BREAKING**, see the exception for P-04. `oms-cmd-api.yml` goes from 3.11.0 to 4.0.0, `oms-query-api.yml` from 4.0.0 to
5.0.0.

### Avro

`CommandHeader`: `version` and `expectedVersion` are replaced, and the doc of `causationId` changes.

```json
{"name": "causationId", "type": ["null", "string"], "default": null,
 "doc": "The eventId of the order event that caused this command."},
{"name": "apiVersion", "type": "string", "default": "1.0.0", "doc": "Command API version."},
{"name": "expectedOrderVersion", "type": ["null", "long"], "default": null,
 "doc": "The order's version the sender acted on (0 for a create); refused if the order is at another version. Null: no check."}
```

`OrderMessage`: `eventId` changes its meaning, `version` is new. Both are always set, so neither is nullable.

```json
{"name": "version", "type": "long",
 "doc": "The order's version after this change: order_events.version. Starts at 1 and rises by 1 with each change of the order."},
{"name": "eventId", "type": "long",
 "doc": "Id of the order_events row that caused this message. All messages caused by one event carry it, so it identifies the event, not the message. Rises in commit order within one order tree, may have gaps, and does not order changes of unrelated orders."}
```

`Execution` and `OrderExecution`: `eventId` is added with the same doc. In `OrderExecution` both are required. In
`Execution` both are nullable, because a venue's `ExecutionCreateCmd` embeds that record (D11).

```json
{"name": "orderVersion", "type": "long",
 "doc": "The order's version (order_events.version) at the change this record publishes; equals version in the OrderMessage of the same event."}
```

`appliedAtOrderVersion` and `reversedAtOrderVersion` are not in the messages (D6).

### OpenAPI, command API

```yaml
Command:
  apiVersion: { type: string, maxLength: 255, description: Command API version }            # was version
  causationId: { type: string, maxLength: 255, description: The eventId of the order event that caused this command }
  expectedOrderVersion: { type: integer, format: int64, minimum: 0 }                        # was expectedVersion
CommandResult:
  orderVersion: { type: integer, format: int64 }                                            # was eventVersion
OutboxRedriveResult:
  required: [outboxId, topic, messageKey, orderVersion, heldBehind]                         # were key, aggregateVersion
```

### OpenAPI, query API

```yaml
OrderDto:
  version: { type: integer, format: int64, description: "The order's version: 0 before its first event" }
  # txNr and eventVersion are removed
OrderEventDto:
  required: [eventId, orderId, version, event]
  eventId: { type: integer, format: int64 }              # new: the id of the event
  command: { type: object }                              # was transaction
  causedByOrderVersion: { type: integer, format: int64 } # was causedByVersion
ExecutionDto:
  orderVersion: { type: integer, format: int64, description: "The order's version at the latest change to this execution" }
  appliedAtOrderVersion: { type: integer, format: int64 }   # new
  reversedAtOrderVersion: { type: integer, format: int64 }  # new, absent while the fill counts
CommandLogEntryDto:
  orderVersion: { type: integer, format: int64 }         # was eventVersion
OutboxMessageDto and OutboxMessageDetailDto:
  messageKey: { type: string }                           # was key
  orderVersion: { type: integer, format: int64 }         # was aggregateVersion
```

- The execution search also filters and sorts by the two new execution fields, as it does by `orderVersion`.
- The Kafka record key of a dead letter keeps the name `key`: it describes a record read from a topic.
- The baselines in `oms-contracts/src/test/resources/compat/` are written again from the new schemas. The compatibility
  tests themselves stay.

## Data & Persistence

New changelog `039-order-version-names.yaml`, included from the master file. All changesets run on the primary and on
the replica.

| Changeset | What it does |
|---|---|
| `039-tag-before-order-version-names` | Tag `before-039-order-version-names` |
| `039-refuse-existing-orders` | Changes nothing. Its precondition stops the migration (`onFail: HALT`) if `orders`, `order_events`, `executions`, `outbox` or `command_log` has a row. The message says to recreate the databases and names the page that explains it |
| `039-rename-order-version-columns` | The renames and new columns below, and new versions of the trigger functions |
| `039-number-events-one-at-a-time` | `ALTER SEQUENCE order_event_seq INCREMENT BY 1` |
| `039-drop-order-events-root-index` | `DROP INDEX idx_order_events_root_order_id`; PostgreSQL drops it on every partition too, and new partitions copy the parent's indexes |

| Table | Columns |
|---|---|
| `orders` | `tx_nr` → `version` |
| `order_events` | `transaction` → `command`, `caused_by_version` → `caused_by_order_version` |
| `order_event_keys` | `version` → `order_version` |
| `executions` | `busted_at_version` → `reversed_at_order_version`, new `applied_at_order_version BIGINT` |
| `outbox` | `aggregate_id` → `message_key`, `aggregate_version` → `order_version`, new `event_id BIGINT NOT NULL` |
| `command_log` | `event_version` → `order_version` |

- `applied_at_order_version` can be null, because `PersistExecutionTask` inserts the row before the event exists. It is
  set in the same transaction, as `order_version` is.
- `order_events_record_key()` and `order_events_forget_key()` name the columns of `order_event_keys`, so they are
  replaced in the same changeset. The constraint names that `OrderEventAppender` maps stay.
- `idx_outbox_topic_aggregate_id` is renamed to `idx_outbox_topic_message_key`. The other indexes follow the renamed
  columns by themselves.
- **Rollback** restores names, functions, sequence and index. It first raises an error if there are orders, because
  the old code cannot read snapshots that say `version`.
- **An older database** first gets changelogs up to 038 and then stops at 039. Those only do what they did before.
- **Replica**: `ReplicaSchema` runs the same changelog, so an old replica also stops at the check. It logs the reason,
  and archiving refuses until the replica is recreated.
- **Recreating**: the existing section *Resetting the database* in `infrastructure/local-docker-stack.md` removes both
  database volumes. Kafka and the Schema Registry have no volume, so topics and schemas go too.
- **Optimistic locking** is unchanged: the unique key `(order_id, order_version)` on `order_event_keys` lets only one
  of two writers append a version (P-08).

## Events & Messaging

- No new event types, topics or messages. The outbox stays the only way to Kafka.
- **`eventId` in commit order**: the id is drawn when the event is inserted, after `TreeLock` locked the root order and
  before the transaction ends. The next writer of the tree waits for that lock, so its id is higher. This needs an
  increment of 1 and a sequence without a cache, which is PostgreSQL's default. A rolled-back command leaves a gap.
- **Messages of one fill**: the messages about the market order all get the `eventId` of its event. The client order's
  `OrderMessage` gets that of the client order's own event.
- **Consumer idempotency**: consumers compare versions per order, or per order and `execId`, as today. `eventId` cannot
  replace that, because a correction publishes two `Execution` messages with the same `eventId`.
- **`causationId`** is the `eventId` as text. It stays a string, since other producers may name causes in their own way.

## Domain, State & Orchestration

- No transition, pipeline step or validation rule changes. The version check keeps its place in the pipelines.
- A wrong `expectedOrderVersion` is refused as today: 400 over REST; over Kafka acknowledged and not retried.
- The new error is at start-up: the migration stops with the message described above and oms-core does not start.

## Alternatives & Decisions

- **D1: Number events one at a time.** It costs one more sequence call per event: two for a fill on a market order below
  a client order. Rejected:
  - *Keep blocks of 50.* The ids would not follow commit order with several instances, which AC-3 asks for.
  - *A second sequence only for `eventId`.* Same cost, and an event would have two ids.
  - *A UUID.* Decided against by the maintainer; it has no order.
- **D2: Store `event_id` in the outbox.** Rejected: the relay reads it from `order_events`. It reads the event for
  pointer rows anyway, but rows with a payload would still need a second source.
- **D3: One changelog that refuses old data.** Rejected:
  - *Edit the old changelogs.* P-07 forbids it, although every database is recreated.
  - *Convert the data.* Out of scope, and it would need changes to stored JSON on primary and replica.
- **D4: `version` and `eventId` are required in Avro.** The baselines start again anyway, and producers always set them.
  Consumers so need no null handling. Rejected: nullable as today.
- **D5: Start the snapshot schema version again at 1.** Rejected: version 3 with a step from `txNr` to `version`. No
  stored row could ever need it, because the migration refuses such rows, and it would keep the old name in the code.
  The mechanism stays and its tests use steps of their own.
- **D6: Leave `appliedAtOrderVersion` and `reversedAtOrderVersion` out of the messages.** Each message publishes one
  change, whose version it carries. Rejected: adding them for completeness; no consumer needs them.
- **D7: Rename `key` to `messageKey` in the outbox parts of the APIs.** The proposal names only the outbox. Without this
  the same value would have two names again.
- **D8: Check for old names in the tests of `tools/okf-check`.** Rejected:
  - *A rule in `specs/policies/rules.json`.* It looks at changed files only.
  - *A test in oms-core.* It would read other modules, and oms-core must build alone (P-18).
- **D9: Older migration tests stop before 039.** About 15 tests insert rows into an old schema and migrate to the newest
  one, which 039 now refuses. They migrate to the tag `before-039-order-version-names` instead, where the changelog
  that they test has already run. The replica tests among them pass an earlier changelog to a constructor of
  `ReplicaSchema`, which is public because those tests are in another package.
- **D10: The two-instance test of SPEC-0188 loses its precondition.** `ClientReplaceTwoInstanceIntegrationTest` first
  makes sure that a later answer has a lower event id. That can no longer happen. The test keeps both instances and
  its outcomes. `TwoInstanceIntegrationTest` had the same precondition and now asserts the opposite: the ids follow the
  versions. Also, `EventOrderArchitectureTest` still forbids decisions by id.
- **D11: `orderVersion` and `eventId` stay nullable in `Execution`.** Changed during implementation: D4 made them
  required everywhere, but `ExecutionCreateCmd` embeds the same record, and a venue knows neither value. oms-core always
  sets them on the executions topic. Rejected: a record of its own for the venue's fill, which is a larger change.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| **A REST client that still sends `expectedVersion` loses its check silently**, because unknown fields are ignored | No client in this repository sends it. The contract gets a new major version, and the log entry says it |
| `orderVersion` on an execution moves with a bust, and a query that needs the applied version still reads it | The only two such queries are named above. AC-12 replays every earlier version, and is run against the old queries first to see it fail |
| MapStruct maps `version` between objects where it means something else | `OrderMapper` keeps ignoring the field. `QueryOrderDtoMapper` does not report unmapped fields, so the API tests of AC-1 and AC-4 check the values. `VersionNamesContractTest` checks that `Command` has no `version` |
| Commands take longer, because the extra sequence call runs while the root order is locked | One short round trip per event. `FillWriteSetIntegrationTest` counts the statements of a fill. The effect under load is not measured in this ticket |
| A fresh primary with an old replica volume | The migration check runs on the replica too and logs the reason. The reset procedure removes both volumes |
| A consumer is missed | The builds of the Java modules fail on the generated classes, the TypeScript type check covers oms-ui and mission-control, and AC-10 searches the rest |
| oms-ui has saved a column `txNr` in a browser | The column disappears from the saved view and can be added again as "Version" |
| All modules change at once, so nothing compiles in between | The plan starts with the contracts and then takes one module at a time. They are deployed together after a reset |

## Test Strategy

Paths are below `org/omslab/core/integration/` in oms-core unless another module is named. Each new test must fail on
the old code first.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `PublishedEventSequenceIntegrationTest#lifecyclePublishesVersionsOneToFour` (renamed) | Versions 1 to 4; the row with id `eventId` has that version |
| AC-2 | integration | `OrderExecutionPublicationIntegrationTest#messagesOfOneFillShareTheEventId` (new) | One `eventId` on the three messages; the client order's message has its own event's id |
| AC-3 | integration | `OrderVersionTwoInstanceIntegrationTest#eventIdsFollowCommitOrder` (new) | Commands on one tree alternate between two instances; ids rise in that order, versions by 1 |
| AC-4 | integration | `ExecutionBustIntegrationTest#bustMovesTheOrderVersionOfTheExecution` (new) | 4, 3 and 4 in the table and the query API; 4 in the message |
| AC-5 | integration | `ExecutionCorrectionIntegrationTest#correctionSetsTheVersionsOfBothExecutions` (new) | Versions of both executions; same `eventId`, different `execId`s |
| AC-6 | integration | `ExpectedVersionIntegrationTest#staleVersionIsRefusedOverRest`, `#staleVersionIsRefusedOverKafka` | Refused, no event, version unchanged |
| AC-7 | integration | `PublishedEventSequenceIntegrationTest#concurrentFillsPublishEachVersionOnce` (extended) | n + 1 and n + 2, different `eventId`s |
| AC-8 | unit, integration | Simulator: `kafka/CommandHeadersTest#answerWithoutItsOwnId_getsAFreshUuidAndTheCause`, `kafka/ExchangeSimulatorKafkaIntegrationTest#answersNameTheEventTheyAnswer` (new). Core: `EventMetadataIntegrationTest#kafkaCommandCarriesHeaderMetadata` | The answer's `causationId` is the `eventId` of the message; the event stores it unchanged |
| AC-9 | unit | Streaming: `service/KafkaEventStreamProviderTest#aLateVersionIsNotEmitted`, `#liveFillAtOrBelowTheSnapshotVersionIsNotEmitted`. oms-ui: `StreamingBlotter.test.tsx` "a repeated older event changes nothing in the grid" and a new test "a live bust replaces its fill's row and an older fill does not bring it back" | Older updates change nothing; a bust replaces the row |
| AC-10 | unit, integration | `tools/okf-check/test/version-names.test.mjs` (new), oms-contracts `VersionNamesContractTest` (new, replaces `SequenceFieldDocContractTest`), `VersionNamesSchemaIntegrationTest#noColumnHasAnOldName` (new) | No old name in main sources, contracts or columns; the check finds a planted one |
| AC-11 | integration | `OrderVersionNamesMigrationIntegrationTest#refusesADatabaseWithOrders`, `#refusesAReplicaWithOrders` (new) | Fails with the message; tables and rows are unchanged |
| AC-12 | integration | `ExecutionCorrectionIntegrationTest#everyEarlierVersionReplaysAsItWas` (new) | After fills, a bust and a correction, order and executions in force at each version equal what was recorded at that version |
| AC-13 | integration | `OrderVersionNamesMigrationIntegrationTest#noIndexOnTheRootOrderId`, `PartitionMaintenanceIntegrationTest#aNewPartitionHasNoRootOrderIdIndex` (new) | No such index on parent or partitions; the column is filled for a new event |

- `OrderVersionNamesMigrationIntegrationTest#rollbackRestoresTheOldNames` covers the rollback, and that it refuses a
  database with orders.
- `PooledSequenceIntegrationTest` covers orders and executions only. A new test there checks that events use one
  sequence call each.
- Tests that are only renamed or read a renamed field are not listed.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | All contract changes are made there |
| P-02 | Specification before code, generated models only | comply | Contracts change first; all models are generated |
| P-03 | Never edit generated code | comply | Regenerated by the build |
| P-04 | Contracts evolve compatibly | exception | Fields are renamed and removed, which the policy forbids. **Why:** keeping the old fields next to the new ones would keep the duplication that this ticket removes. **Limits:** once, for this ticket; all known consumers are in this repository and change with it; topics and schemas are created again; both APIs get a new major version. The rule itself stays, and the new baselines enforce it from here on |
| P-05 | Every state change is recorded in the event log | comply | Same events in the same transaction |
| P-06 | Kafka only through the transactional outbox | comply | The path is unchanged; rows gain `event_id` |
| P-07 | Schema changes through new Liquibase changesets | comply | New changelog 039; 001 to 038 are not edited |
| P-08 | Concurrency and idempotency are explicit | comply | Same unique keys and locks. The policy text names `txNr` and is changed to `version` |
| P-09 | Commands and queries stay separate | comply | No new dependency between them |
| P-10 | State transitions go through the state machine and task pipeline | comply | No transition or step changes |
| P-11 | Layering and conventions | comply | Existing classes and layers; one new record |
| P-12 | Jackson 3 only | comply | Snapshot and command JSON use the existing codecs |
| P-13 | Errors and validation follow the framework specs | comply | The refusal of a stale version keeps its status and problem type |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | See Test Strategy |
| P-15 | Observability | comply | Log lines, one span attribute and the dead-letter document use the new names; metrics keep theirs |
| P-16 | Security | comply | No access rule changes. `oms-cmd-api.yml` is a security path, so the security review runs |
| P-17 | Simplicity and dependencies | comply | No new dependency; one result class, one upcast step and several mapping methods are removed |
| P-18 | Modules build standalone | comply | The check over all modules is in `tools/`, not in a module |
| P-19 | Documentation follows behaviour | comply | See below |

## Knowledge Base Updates

- **New**: `architecture/decisions/ADR-009-order-version-naming.md` with the naming rule, `eventId`, the execution fields
  and the one-time break of P-04. Linked from the folder's `index.md`.
- **Meaning changes**: `domain/model/` pages `glossary.md`, `order.md`, `order-event.md`, `execution.md`,
  `outbox-message.md` and `command-log.md`; `domain/interfaces/` pages `message-api.md`, `command-api.md` and
  `query-api.md`; `architecture/concepts/` pages `event-sourcing.md` (snapshot schema version, numbering),
  `idempotence.md` and `state-store.md`; `framework/event-log.md` (index table, numbering).
- **Names only**: `domain/concepts/order-tree.md`, `architecture/patterns/transaction-handling.md`,
  `architecture/patterns/logging-and-tracing.md`, `framework/` pages `cqrs.md`, `core-architecture.md`,
  `task-orchestrator.md` and `validation-engine.md`, `capabilities/functional-requirements/FR-050-…`,
  `capabilities/non-functional-requirements/` pages `NFR-002-…` and `NFR-023-…`, `delivery/testing.md`,
  `infrastructure/observability.md`, `ui/admin-ui.md`, `tools/mission-control.md`.
- **`log.md`**: an entry that says to reset the databases and names the renamed fields.
- **Outside the knowledge base**: P-08 in `specs/policies/architecture-policies.md`, `specs/project.md`, the READMEs of
  oms-core, the simulator and the streaming service, `tools/agent-evals/oms-kb-agent-evals.yaml`, and the `inputs` of
  oms-knowledge-base in `specs/config.json` (the sources that the new check reads).
