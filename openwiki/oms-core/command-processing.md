---
type: system
title: Command Intake and Dispatch
description: How oms-core accepts commands over REST and Kafka and routes them through CommandDispatcher in one transaction. Covers recording every attempt in the command log, refusing duplicates and stale versions, and how each outcome becomes an HTTP status or a Kafka acknowledge, retry or dead letter.
tags: [oms-core, commands, rest, kafka, idempotency, command-log, transactions]
sources:
  - id: openwiki-source-fc3e80f863835d4d7331dc3b
    resource: repo://oms-contracts/src/main/openapi/oms-cmd-api.yml
  - id: openwiki-source-6880b887275ddfcf2001aa8f
    resource: repo://oms-core/src/main/java/org/omslab/core/admin/CommandRedriveService.java
  - id: openwiki-source-7cc62a2500ed1c109347b84a
    resource: repo://oms-core/src/main/java/org/omslab/core/admin/NotRedrivableException.java
  - id: openwiki-source-559142d697eecef039eb2fc4
    resource: repo://oms-core/src/main/java/org/omslab/core/api/CommandController.java
  - id: openwiki-source-4bd6a5be2d19d53005a21d5b
    resource: repo://oms-core/src/main/java/org/omslab/core/api/GlobalExceptionHandler.java
  - id: openwiki-source-c7a8b33f897543db671ca629
    resource: repo://oms-core/src/main/java/org/omslab/core/api/RedriveController.java
  - id: openwiki-source-5fdeeec2c361d0bea97425e7
    resource: repo://oms-core/src/main/java/org/omslab/core/config/CommandDecoder.java
  - id: openwiki-source-da9155150b360d9080bf9380
    resource: repo://oms-core/src/main/java/org/omslab/core/config/CommandListener.java
  - id: openwiki-source-be9c97bb946a85fb014850ec
    resource: repo://oms-core/src/main/java/org/omslab/core/config/DatabaseTimeoutGuard.java
  - id: openwiki-source-5345a53de273acb270203877
    resource: repo://oms-core/src/main/java/org/omslab/core/kafka/CommandRedriveSender.java
  - id: openwiki-source-204e539a2b45d946eed69d67
    resource: repo://oms-core/src/main/java/org/omslab/core/model/CommandOutcome.java
  - id: openwiki-source-c235e27c86cfd836e2d81d85
    resource: repo://oms-core/src/main/java/org/omslab/core/service/command/CommandDispatcher.java
  - id: openwiki-source-5e5cae1b109e776becef1fb9
    resource: repo://oms-core/src/main/java/org/omslab/core/service/command/CommandOrigin.java
  - id: openwiki-source-44af455f79a66321d85cc656
    resource: repo://oms-core/src/main/java/org/omslab/core/service/command/CommandRegistrations.java
  - id: openwiki-source-a67d1f9c055b60609c0566a1
    resource: repo://oms-core/src/main/java/org/omslab/core/service/command/CommandType.java
  - id: openwiki-source-885445c340bae7408a9987f1
    resource: repo://oms-core/src/main/java/org/omslab/core/service/command/HeldKeys.java
  - id: openwiki-source-ca683493d30712e7860111b7
    resource: repo://oms-core/src/main/java/org/omslab/core/service/command/OrderCreateCommandProcessor.java
  - id: openwiki-source-d6eb7afc2e5203c11953688e
    resource: repo://oms-core/src/main/java/org/omslab/core/service/command/tasks/CheckExpectedVersionTask.java
  - id: openwiki-source-ac1b8312275f5274ed452f91
    resource: repo://oms-core/src/main/java/org/omslab/core/service/command/tasks/PersistOrderTask.java
  - id: openwiki-source-a62df3f89ab641191eb5b072
    resource: repo://oms-core/src/main/java/org/omslab/core/service/commandlog/CommandLogWriter.java
  - id: openwiki-source-d4dabec570a638103e98a27a
    resource: repo://oms-core/src/main/java/org/omslab/core/service/execution/ExecutionCommandProcessor.java
  - id: openwiki-source-495046133dd998b5ee85a443
    resource: repo://oms-core/src/main/java/org/omslab/core/service/execution/ExecutionLifecycleCommandProcessor.java
  - id: openwiki-source-0b58c7b281549ef6bb6748bf
    resource: repo://oms-core/src/main/java/org/omslab/core/service/execution/tasks/DeduplicateExecutionTask.java
  - id: openwiki-source-d44c480a6ec2c9728b2361ac
    resource: repo://oms-core/src/main/java/org/omslab/core/service/lifecycle/tasks/DeduplicateCommandTask.java
  - id: openwiki-source-54b6e181fed2063793d13762
    resource: repo://oms-core/src/main/java/org/omslab/core/service/PipelineResults.java
  - id: openwiki-source-5d9413fe471502adb2f51b2f
    resource: repo://oms-core/src/main/java/org/omslab/core/service/place/OrderPlaceCommandProcessor.java
  - id: openwiki-source-d39741f92723b09cca47f09a
    resource: repo://oms-core/src/main/resources/application.yml
generated: { by: "openwiki/0.11.0", at: "2026-12-30T17:27:07.520Z" }
verified:
  - by: openwiki/0.11.0
    at: 2026-12-30T17:27:07.520Z
---

# Command Intake and Dispatch

oms-core has one write path. Every change to an order is a **command**. It arrives through one of
three entry points, and each of them hands it to `CommandDispatcher.dispatch(command, origin)`:

| Entry point | Class | `CommandOrigin` |
|---|---|---|
| REST `POST /api/command/execute` | `api/CommandController` (implements generated `ExecuteApi`) | `REST`, principal from the bearer token |
| Kafka topic `commands` (only when `kafka.enabled=true`) | `config/CommandListener` | `KAFKA`, principal = header `producer` |
| Scheduled jobs (GTD expiry, end of day) | `service/endofday/*` | `SCHEDULER`, principal = job name |

`CommandOrigin` also carries `receivedAt`, which is the order's SLA starting point. For REST it is
taken at the top of the controller, before dispatch. For Kafka it is taken on delivery, so consumer
lag counts against the SLA. A Kafka origin also carries the record's position, which the hold on
dead-lettered order trees needs.

Before dispatch, `CommandController` asks `CommandAuthorizer` whether the caller's roles allow the
command type (SPEC-0098). See [Security, Roles and Entitlements](security-and-entitlements.md).
Kafka and scheduler commands are not checked for roles.

## Command model

Commands are the generated `org.omslab.common.model.cmd` classes, polymorphic on the `type`
discriminator in `oms-cmd-api.yml`: `OrderCreateCmd`, `OrderAcceptCmd`, `ExecutionCreateCmd`,
`OrderRejectCmd`, `OrderCancelCmd`, `OrderCancelRequestCmd`, `OrderCancelRejectCmd`,
`OrderExpireCmd`, `OrderCloseCmd`, `OrderPlaceCmd` (SPEC-0022), `OrderReplaceRequestCmd` and
`OrderReplaceCmd` (SPEC-0023), and `ExecutionBustCmd`, `ExecutionWhackCmd` and `ExecutionCorrectCmd`
(SPEC-0030). Every command can carry header fields:

- `commandId` (≤ 255 characters): identity of the command, unique per order. Used for duplicate
  detection. Over REST it is required on every command except `OrderCreateCmd`; without it the answer
  is 400 (SPEC-0145).
- `correlationId`: the root order. `causationId`: the triggering event as `orderId:eventId`.
- `sentAt`.
- `expectedVersion`: the order version the sender acted on. 0 for a create.

On Kafka, each command is a **bare Avro record**, such as `org.omslab.common.model.msg.OrderAcceptCmd`.
Its record name is its type and its first field is the shared `CommandHeader`. Subjects use
`TopicRecordNameStrategy`. See [Build and Shared Contracts](../architecture/build-and-contracts.md).

### One declaration per command type

`CommandRegistrations` declares each command type once (SPEC-0106). An entry names the API model, its
Avro record and the mapping between them, the order the command names, the processor, the problem type
of a REST refusal, the roles that may send it, and its `RefusalPolicy`. To add a type, change the
contracts and add one entry; `CommandRegistryCompletenessTest` fails until the entry exists.

## Kafka intake

`CommandListener.consume` receives `ConsumerRecord<String, byte[]>` and decodes it itself with
`CommandDecoder`, a `KafkaAvroDeserializer` configured from the consumer properties. Decoding in the
listener, rather than in the container, means a record that cannot be handled still has its original
bytes when it is dead-lettered. An empty, undecodable or non-`SpecificRecord` value raises
`UndecodableCommandException`.

`handle` then:

1. Maps the Avro record to the command-API model with the mapping of its registry entry, because
   Jackson cannot convert Avro records. A record type without an entry, such as `QuoteCreateCmd`,
   which exists only as a schema, throws. That is non-retryable, so it is dead-lettered at once.
2. Dispatches, and counts `oms.commands.consumed{type,outcome}` as `applied`, `refused`, `held` or
   `failed`.
3. Releases the hold on the order's tree when the record was a redriven dead letter (SPEC-0149).

The listener **does not catch exceptions**. An earlier version caught `RuntimeException` and returned,
which committed the offset of a failed command, and the fill was lost. Exceptions now go to the
container's error handler, which retries and dead-letters per
[Kafka Error Policy and Dead Letters](../integrations/kafka-error-policy-and-dead-letters.md). A
*refusal* (an unsuccessful result such as a duplicate or an invalid transition) is acknowledged, not
retried. That acknowledgement is what makes redelivery idempotent instead of an endless retry.

There is one exception (SPEC-0135). The six types that report a fact of the venue (`OrderAcceptCmd`,
`OrderRejectCmd`, `OrderCancelCmd`, `OrderCancelRejectCmd`, `OrderReplaceCmd`, `ExecutionCreateCmd`)
have the policy `KEPT`. When the rules refuse one that is not a repeat, the listener throws
`VenueFactRefusedException` and the record goes to the dead-letter topic for an operator, because the
venue's fact happened anyway.

### Redrive intake

A dead-lettered command is not lost, only parked. An operator with the `oms-ops` role redrives one
dead letter back to the command topic at
`POST /api/command/dead-letters/{topic}/records/{partition}/{offset}/redrive` (SPEC-0099), handled by
`api/RedriveController` -> `CommandRedriveService`. The service reads the dead letter raw, checks it
originated from the command topic, and writes it back with its original key, value and non-DLT
headers plus `oms-redrive-of = <topic>/<partition>/<offset>`. oms-core then consumes it like any
command, and a repeated redrive is refused there as a duplicate (FR-010).

The write is the one sanctioned direct Kafka write outside `OutboxRelay` — an approved P-06
exception — through `kafka/CommandRedriveSender`, because a redrive stages nothing in the database and
the operator needs the partition and offset in the answer. Every refusal happens before the write, so
a call answered 4xx has written nothing; a send whose acknowledgement was lost answers 503 and is safe
to retry. The call is itself an audit row in the command log (source `REDRIVE`, SPEC-0146).

Ordering against held trees is preserved (SPEC-0149). A dead letter that holds its order's tree is
redriven only when no earlier dead letter of that tree is still parked or in flight: redrive of one
that has a predecessor answers `422 not-redrivable`. When the redriven record carries its hold's
position, the listener passes it through the hold (`HeldKeys.REDRIVE_HOLD_HEADER`), and
`heldKeys.handled` releases the hold once it has been applied or acknowledged. The re-consumed record
is refused as a repeat if it had already applied, so the redrive is idempotent.

## CommandDispatcher

`dispatch` begins and ends the command's transaction itself, with a `TransactionTemplate`, and the
processor joins it. The steps are:

1. **Lengths.** A command with a string longer than its column is refused (SPEC-0150). REST has
   already answered 400 by then, so this catches Kafka commands. The free `text` of a lifecycle
   command is cut instead.
2. **Origin.** The `CommandOrigin` is bound in `CommandContext`, so `OrderEventAppender` can record
   the event's `source` and `principal`. A nested dispatch restores the outer origin afterwards.
3. **Outside calls.** `BeforeTransaction` prepares what must not hold a database connection: the
   reference price of a MARKET create (SPEC-0138).
4. **Transaction.** If the order's tree is held behind a dead letter, `KeyHeldException` ends the
   attempt (SPEC-0149). Otherwise the registry routes the command to its processor.
5. **Log row and log line.** A refused or failed command's row is written after the transaction has
   ended, so the order's lock is free and the command never holds two connections (SPEC-0137). Then
   one line says what became of the command (SPEC-0141).

The registry's routing:

| Command | Processor | Applied result |
|---|---|---|
| `OrderCreateCmd` | `OrderCreateCommandProcessor` | created (`201`), result id = new orderId |
| `ExecutionCreateCmd` | `ExecutionCommandProcessor` | created (`201`), result id = execId |
| `OrderPlaceCmd` | `place/OrderPlaceCommandProcessor` | created (`201`), logged under the client order, result id = the new market order |
| bust / whack / correct | `execution/ExecutionLifecycleCommandProcessor` | `200`, result id = execId |
| accept / reject / cancel / cancel-request / cancel-reject / expire / close / replace-request / replace | `lifecycle/OrderLifecycleCommandProcessor` | `200` |
| a type without an entry | none | `Unsupported` |

```mermaid
sequenceDiagram
  participant C as REST client
  participant Sim as Venue (simulator)
  participant CC as CommandController
  participant CL as CommandListener
  participant D as CommandDispatcher
  participant P as Processor pipeline
  participant DB as PostgreSQL
  participant Log as CommandLogWriter

  alt REST
    C->>CC: POST /api/command/execute (Command JSON)
    CC->>CC: CommandAuthorizer: role for this type, else 403
    CC->>D: dispatch(cmd, CommandOrigin.rest)
  else Kafka
    Sim->>CL: Kafka commands / Avro *Cmd
    CL->>CL: CommandDecoder.decode, CommandRegistry.fromAvro
    CL->>D: dispatch(cmd, CommandOrigin.kafka)
  end
  D->>D: string lengths, BeforeTransaction (reference price)
  Note over D,DB: TransactionTemplate: one transaction from here
  D->>DB: HeldKeys: is the order's tree held?
  D->>P: handle(cmd)
  P->>DB: TreeLock: root row, then order row (SELECT ... FOR UPDATE)
  P->>DB: validate, apply, OrderEventAppender: order_events + outbox
  alt applied
    D->>Log: applied (same tx, MANDATORY), flush
    D-->>CC: Applied, then commit
  else refused
    D->>DB: roll back, transaction ends
    D->>Log: refused (own transaction)
  else exception
    D->>DB: roll back, transaction ends
    D->>Log: failed (own transaction), rethrow
  end
```

REST and Kafka intake through CommandDispatcher, the task pipeline, and the single transaction.

The change, its events, its outbox rows and the `APPLIED` log row commit or roll back together. Only
the refused and failed log rows are written outside the command's transaction, so they survive its
rollback.

Processors run [task pipelines](task-pipelines-and-state-machines.md) and mark the transaction
rollback-only when a pipeline fails. A **refusal** (a business rule said no) comes back as a result. A
**fault** (a task failed with an exception) is thrown on as `PipelineFaultException`, so REST answers
500 and Kafka retries or dead-letters (SPEC-0134). The business flows themselves are described in
[Order Lifecycle and Execution Processing](order-and-execution-flows.md).

### Redrive: a dead letter back to the command topic

```mermaid
sequenceDiagram
  participant Op as Operator (oms-ops)
  participant RC as RedriveController
  participant CRS as CommandRedriveService
  participant S as CommandRedriveSender
  participant DLT as Command DLT topic
  participant Cmd as Command topic
  participant CL as CommandListener
  participant D as CommandDispatcher
  participant HK as HeldKeys
  participant Log as CommandLogWriter

  Op->>RC: POST /api/command/dead-letters/.../redrive
  RC->>CRS: redrive(topic, partition, offset, principal)
  CRS->>DLT: read raw dead letter (original topic header)
  CRS->>HK: earlierHold? an earlier dead letter of this tree still first?
  alt earlier hold exists
    CRS-->>RC: 422 not-redrivable
  else clear to redrive
    CRS->>S: send(record with oms-redrive-of + REDRIVE_HOLD_HEADER)
    S->>Cmd: write original bytes back to command topic
    CRS->>HK: markRedriven(hold)
    CRS->>Log: REDRIVE row (audit, own tx)
    CRS-->>RC: 200 where it landed
    Cmd->>CL: re-deliver the redriven record
    CL->>HK: heldBehind? redriveOf set, so pass the hold
    CL->>D: dispatch(cmd, origin with redriveOf)
    alt applied
      CL->>HK: handled -> release(redriveOf) and release(position)
    else refused as repeat
      CL->>HK: handled -> release holds
    end
  end
```

A dead-lettered command redriven to the command topic, re-consumed past its hold, and released.

An operator redrives a dead-lettered command back to its original command topic through the
`POST /api/command/dead-letters/{topic}/records/{partition}/{offset}/redrive` endpoint (SPEC-0099),
handled by `api/RedriveController` -> `admin/CommandRedriveService`. The redrive reads the dead
letter's raw bytes, verifies its `kafka_dlt-original-topic` header names the command topic, and writes
the original key, value and non-DLT headers back through `kafka/CommandRedriveSender` — the one
sanctioned direct Kafka write outside `OutboxRelay` (an approved P-06 exception), because the redrive
stages nothing in the database and the answer must carry where the record landed. A repeated redrive
is then refused downstream as a duplicate (FR-010). The call is recorded in the command log as its own
row with source `REDRIVE`.

Ordering of a held tree is preserved. A dead letter that holds its order's tree is redriven only when
no earlier dead letter of that tree is still first: `CommandRedriveService` asks `HeldKeys` for an
`earlierHold` and answers 422 `not-redrivable` if one is pending or only on its way back. The redriven
record carries the `oms-redrive-hold` header, so when `CommandListener` redelivers it,
`HeldKeys.heldBehind` sees the `redriveOf` position and lets it pass the hold; once the redriven
command is applied or refused as a repeat, `CommandListener.heldKeys.handled(...)` releases both the
redrive-of hold and the record's own position, freeing the commands behind it. A redrive whose send
cannot be confirmed answers 503 `kafka-unavailable` (the write may have happened, and a retry is safe
because a duplicate is refused).

### Outcomes and the command log

Every attempt writes a row to `command_log` through `CommandLogWriter` (SPEC-0046):

| Outcome | Transaction behaviour | Command-log row |
|---|---|---|
| **Applied** | Commits | `APPLIED` with the resulting `eventVersion`, written **in** the command's transaction (`Propagation.MANDATORY`), then `entityManager.flush()` so a write failure still surfaces as a failure |
| **Refused** (validation, invalid transition, duplicate, stale version, held tree) | Rolled back | `REFUSED` with reason, in its own transaction |
| **Unsupported** | Rolled back | `REFUSED` |
| **Exception** | Rolled back | `FAILED` with the cause, in its own transaction; then rethrown |
| **Forbidden** (REST only) | Never dispatched | `FORBIDDEN` (SPEC-0146) |

A row of a command that was not applied keeps the command itself as its payload, up to 32,768
characters of JSON, because no event holds it (SPEC-0146). An operator's redrive is a row too, with
source `REDRIVE`.

Such a row is an audit record. If writing it fails, the error is logged and counted in
`oms.command_log.write_failures`, but it never changes the command's answer. Reasons are truncated to
`CommandLogEntry.MAX_REASON_LENGTH`. The log for an order is readable at
`GET /api/query/orders/{orderId}/commands`.

## Idempotency and concurrency

Different checks catch different kinds of repeated or stale commands:

- **Create:** `(session_id, cl_ord_id)` is unique. `PersistOrderTask` checks first as a fast path,
  then uses `saveAndFlush`, so the constraint violation surfaces inside the pipeline as a refusal
  rather than at commit as a 500.
- **Fill:** `(order_id, exec_id)` is unique for executions. `DeduplicateExecutionTask` refuses a fill
  whose `execId` the order already has, before it is validated, so `cumQty` is never double-counted.
  Over REST the answer is the same 409 as for a repeated `commandId` (SPEC-0145).
- **Lifecycle and fill replays:** `DeduplicateCommandTask` refuses a command whose
  `commandId` is already in that order's `order_events.command_id`. The event log is the record of
  applied commands. State preconditions alone are not enough: after a cancel request and a cancel
  reject the order is LIVE again, so a replayed cancel request would pass its precondition. A
  command without `commandId` is not checked. `OrderEventAppender` also maps a unique-constraint
  violation on `command_id` to `DuplicateCommandException`.
- **Placement, bust, whack and correction** reuse `DeduplicateCommandTask` and
  `CheckExpectedVersionTask`, so a redelivered placement is a 409 duplicate even after the client
  order changed.
- **Expected version:** `CheckExpectedVersionTask` runs in the create, lifecycle, fill, place and
  execution-lifecycle pipelines,
  after the order is loaded under its row lock and after deduplication. It refuses the command if
  `expectedVersion` ≠ the order's `txNr` (its event version). Resending cannot succeed, so this is a
  refusal, not a conflict.
- **Concurrent writers:** losing a race for an order's next version raises a
  `ConcurrencyFailureException`. Over REST this is a 409 `concurrent-modification` that the client
  may retry. On Kafka it is retried without limit and never dead-lettered.
- **Bounded waits:** no command waits for the database without a limit (SPEC-0136). The defaults are
  3 s for a lock, 30 s for a statement, 60 s idle in a transaction and 5 s for a connection. A lock
  timeout counts as a concurrency failure. `DatabaseTimeoutGuard` refuses to start with limits that
  do not fit together.

## HTTP mapping

`CommandController` maps the `CommandDispatch` outcome, and `GlobalExceptionHandler` maps exceptions
to RFC 7807 problem details:

| Situation | Status | Problem type |
|---|---|---|
| Applied, created order/execution | 201 | — (`CommandResult` with `eventVersion` for read-your-writes) |
| Applied, other | 200 | — |
| Refused | 400 | — (`CommandResult` status `FAILED`, message) |
| Placement refused, client order not found | 404 | `urn:oms:error:not-found` |
| Placement refused, other reason | 400 | `urn:oms:error:placement-refused` |
| Bust, whack or correction refused | 400 | `urn:oms:error:execution-refused` |
| Duplicate `commandId`, or a fill the order already has | 409 | `urn:oms:error:duplicate-command` |
| Order tree held behind a dead letter | 409 | `urn:oms:error:key-held` |
| No valid bearer token | 401 | — |
| Role may not send this type | 403 | `urn:oms:error:forbidden` |
| Unsupported type | 501 | — |
| Bean validation failure | 400 | `urn:oms:error:validation-failed` |
| `IllegalArgumentException` | 400 | `urn:oms:error:bad-request` |
| `StateTransitionException` | 409 | `urn:oms:error:invalid-state-transition` |
| `DataIntegrityViolationException` | 409 | `urn:oms:error:conflict` |
| `ConcurrencyFailureException` | 409 | `urn:oms:error:concurrent-modification` |
| Redrive: not the command DLT, wrong original topic, no value, or an earlier hold still first | 422 | `urn:oms:error:not-redrivable` |
| Redrive: no dead letter at that position | 404 | `urn:oms:error:not-found` |
| Redrive: Kafka disabled or send unconfirmed | 503 | `urn:oms:error:kafka-unavailable` |
| anything else | 500 | `urn:oms:error:internal` |

## Tests

Relevant tests in `oms-core/src/test/java/org/omslab/core`:

- `api/CommandControllerWebMvcTest`, `api/CommandModelValidationTest`: HTTP mapping and validation.
- `config/CommandListenerTest`, `integration/CommandListenerKafkaIntegrationTest`: Kafka intake.
- `integration/CommandHeaderIntegrationTest`.
- `integration/CommandLogIntegrationTest`, `integration/CommandLogKafkaIntegrationTest`: command log.
- `integration/DuplicateCommandIntegrationTest`, `integration/ExpectedVersionIntegrationTest`.
- `integration/CommandDeadLetterIntegrationTest`, `integration/CommandErrorPolicyIntegrationTest`,
  `integration/CommandRetryBudgetIntegrationTest`.
- `integration/TwoInstanceIntegrationTest`, `integration/LockTimeoutIntegrationTest`: concurrent
  writers and bounded waits.
- `integration/HeldKeyIntegrationTest`, `integration/VenueFactRefusalIntegrationTest`: held trees and
  kept refusals.
- `integration/CommandRedriveIntegrationTest`: dead-letter redrive back to the command topic and the
  held-tree ordering it preserves.
- `integration/CommandAuthorizationIntegrationTest`, `integration/CommandIdRequiredIntegrationTest`.
- `integration/OrderPlaceIntegrationTest`, `integration/ExecutionLifecycleKafkaIntegrationTest`: the
  newer commands over REST and Kafka.
- `integration/PipelineTracingIntegrationTest`: processor, pipeline and task spans under the entry
  span (SPEC-0082).
