---
type: system
title: Command Intake and Dispatch
description: How oms-core accepts commands over REST and Kafka and routes them through CommandDispatcher in one transaction. Covers recording every attempt in the command log, refusing duplicates and stale versions, and how each outcome becomes an HTTP status or a Kafka acknowledge, retry or dead letter.
tags: [oms-core, commands, rest, kafka, idempotency, command-log, transactions]
verified:
  - by: openwiki/0.5.1
    at: 2026-11-28T15:24:01.330Z
sources:
  - id: openwiki-source-fc3e80f863835d4d7331dc3b
    resource: repo://oms-contracts/src/main/openapi/oms-cmd-api.yml
  - id: openwiki-source-a1901490b109353e65ba2ccc
    resource: repo://oms-core/src/main/java/org/example/oms/api/CommandController.java
  - id: openwiki-source-514f614403b8b95ee8d68b26
    resource: repo://oms-core/src/main/java/org/example/oms/api/GlobalExceptionHandler.java
  - id: openwiki-source-d940ba12543080c53b1d347c
    resource: repo://oms-core/src/main/java/org/example/oms/config/CommandDecoder.java
  - id: openwiki-source-f75ade6d757a1db684b830ac
    resource: repo://oms-core/src/main/java/org/example/oms/config/CommandListener.java
  - id: openwiki-source-94e9e279476cef3e0d085224
    resource: repo://oms-core/src/main/java/org/example/oms/service/command/CommandContext.java
  - id: openwiki-source-6c1cadce0f1b66a4931d8afd
    resource: repo://oms-core/src/main/java/org/example/oms/service/command/CommandDispatcher.java
  - id: openwiki-source-13db8aa2b135e3233dd1a269
    resource: repo://oms-core/src/main/java/org/example/oms/service/command/CommandOrigin.java
  - id: openwiki-source-ef8ee1867f84b1ea1f9b00b7
    resource: repo://oms-core/src/main/java/org/example/oms/service/command/tasks/CheckExpectedVersionTask.java
  - id: openwiki-source-1cab9ffdd4bb77667abb45f8
    resource: repo://oms-core/src/main/java/org/example/oms/service/command/tasks/PersistOrderTask.java
  - id: openwiki-source-6b274cb4622183aef2014ba8
    resource: repo://oms-core/src/main/java/org/example/oms/service/commandlog/CommandLogWriter.java
  - id: openwiki-source-908912703312ebb7126706e8
    resource: repo://oms-core/src/main/java/org/example/oms/service/execution/ExecutionCommandProcessor.java
  - id: openwiki-source-aa263b067a02a7e8d3baf493
    resource: repo://oms-core/src/main/java/org/example/oms/service/execution/tasks/PersistExecutionTask.java
  - id: openwiki-source-4a5356ba88bad6c3c70b9477
    resource: repo://oms-core/src/main/java/org/example/oms/service/lifecycle/tasks/DeduplicateCommandTask.java
generated: { by: "claude-code", at: "2026-11-28T15:24:01.330Z" }
---

# Command Intake and Dispatch

oms-core has one write path. Every change to an order is a **command**. It arrives through one of
three entry points, and each of them hands it to `CommandDispatcher.dispatch(command, origin)`:

| Entry point | Class | `CommandOrigin` |
|---|---|---|
| REST `POST /api/command/execute` | `api/CommandController` (implements generated `ExecuteApi`) | `REST`, no principal yet |
| Kafka topic `commands` (only when `kafka.enabled=true`) | `config/CommandListener` | `KAFKA`, principal = header `producer` |
| Scheduled jobs (GTD expiry, end of day) | `service/endofday/*` | `SCHEDULER`, principal = job name |

`CommandOrigin` also carries `receivedAt`, which is the order's SLA starting point. For REST it is
taken at the top of the controller, before dispatch. For Kafka it is taken on delivery, so consumer
lag counts against the SLA.

## Command model

Commands are the generated `org.example.common.model.cmd` classes, polymorphic on the `type`
discriminator in `oms-cmd-api.yml`: `OrderCreateCmd`, `OrderAcceptCmd`, `ExecutionCreateCmd`,
`OrderRejectCmd`, `OrderCancelCmd`, `OrderCancelRequestCmd`, `OrderCancelRejectCmd`,
`OrderExpireCmd` and `OrderCloseCmd`. Every command can carry header fields:

- `commandId` (≤ 64 characters): identity of the command, unique per order. Used for duplicate
  detection.
- `correlationId`: the root order. `causationId`: the triggering event as `orderId:eventId`.
- `sentAt`.
- `expectedVersion`: the order version the sender acted on. 0 for a create.

On Kafka, each command is a **bare Avro record**, such as `org.example.common.model.msg.OrderAcceptCmd`.
Its record name is its type and its first field is the shared `CommandHeader`. Subjects use
`TopicRecordNameStrategy`. See [Build and Shared Contracts](../architecture/build-and-contracts.md).

## Kafka intake

`CommandListener.consume` receives `ConsumerRecord<String, byte[]>` and decodes it itself with
`CommandDecoder`, a `KafkaAvroDeserializer` configured from the consumer properties. Decoding in the
listener, rather than in the container, means a record that cannot be handled still has its original
bytes when it is dead-lettered. An empty, undecodable or non-`SpecificRecord` value raises
`UndecodableCommandException`.

`handle` then:

1. Puts `commandId` and `correlationId` from the header into the MDC. They appear in the log
   correlation block.
2. Maps the Avro record to the command-API model explicitly, because Jackson cannot convert Avro
   records. A record type with no mapping, such as `ExecutionBustCmd` or `ExecutionWhackCmd`, which
   exist only as schemas, throws `IllegalArgumentException`. That is non-retryable, so it is
   dead-lettered at once.
3. Dispatches, and counts `oms.commands.consumed{type,outcome}` as `applied`, `refused` or `failed`.

The listener **does not catch exceptions**. An earlier version caught `RuntimeException` and returned,
which committed the offset of a failed command, and the fill was lost. Exceptions now go to the
container's error handler, which retries and dead-letters per
[Kafka Error Policy and Dead Letters](../integrations/kafka-error-policy-and-dead-letters.md). A
*refusal* (an unsuccessful result such as a duplicate or an invalid transition) is acknowledged, not
retried. That acknowledgement is what makes redelivery idempotent instead of an endless retry.

## CommandDispatcher

`dispatch` is `@Transactional`. The processor joins that transaction. Before routing, `dispatch`
binds the `CommandOrigin` in `CommandContext` (a transaction-synchronization resource), so
`OrderEventAppender` can record the event's `source` and `principal`. A nested dispatch, such as a
scheduler job dispatching per order, binds its own origin and restores the outer one afterwards.

Routing:

| Command | Processor | Applied result |
|---|---|---|
| `OrderCreateCmd` | `OrderCreateCommandProcessor` | created (`201`), result id = new orderId |
| `ExecutionCreateCmd` | `ExecutionCommandProcessor` | created (`201`), result id = execId |
| accept / reject / cancel / cancel-request / cancel-reject / expire / close | `OrderLifecycleCommandProcessor` (`supports(command)`) | `200` |
| anything else | none | `Unsupported` |

Processors run [task pipelines](task-pipelines-and-state-machines.md) and report failures as
**results, not exceptions**. They mark the transaction rollback-only when a pipeline fails. The
business flows themselves are described in
[Order Lifecycle and Execution Processing](order-and-execution-flows.md).

### Outcomes and the command log

Every attempt writes a row to `command_log` through `CommandLogWriter` (SPEC-0046):

| Outcome | Transaction behaviour | Command-log row |
|---|---|---|
| **Applied** | Commits | `APPLIED` with the resulting `eventVersion`, written **in** the command's transaction (`Propagation.MANDATORY`), then `entityManager.flush()` so a write failure still surfaces as a failure |
| **Refused** (validation, invalid transition, duplicate, stale version) | Dispatcher also marks its transaction rollback-only, so the commit rolls back quietly | `REFUSED` with reason, in a `REQUIRES_NEW` transaction |
| **Unsupported** | Rolled back | `REFUSED` |
| **Exception** | Propagates | `FAILED` with the most specific cause, in its own transaction; then rethrown |

A refused or failed row is an audit record. If writing it fails, the error is logged and counted in
`oms.command_log.write_failures`, but it never changes the command's answer. Reasons are truncated to
`CommandLogEntry.MAX_REASON_LENGTH`. The log for an order is readable at
`GET /api/query/orders/{orderId}/commands`.

## Idempotency and concurrency

Different checks catch different kinds of repeated or stale commands:

- **Create:** `(session_id, cl_ord_id)` is unique. `PersistOrderTask` checks first as a fast path,
  then uses `saveAndFlush`, so the constraint violation surfaces inside the pipeline as a refusal
  rather than at commit as a 500.
- **Fill:** `(order_id, exec_id)` is unique for executions. `PersistExecutionTask` refuses a
  redelivered fill so `cumQty` is never double-counted.
- **Lifecycle and fill replays:** `DeduplicateCommandTask` (order 75) refuses a command whose
  `commandId` is already in that order's `order_events.command_id`. The event log is the record of
  applied commands. State preconditions alone are not enough: after a cancel request and a cancel
  reject the order is LIVE again, so a replayed cancel request would pass its precondition. A
  command without `commandId` is not checked. `OrderEventAppender` also maps a unique-constraint
  violation on `command_id` to `DuplicateCommandException`.
- **Expected version:** `CheckExpectedVersionTask` runs in the create, lifecycle and fill pipelines,
  after the order is loaded under its row lock and after deduplication. It refuses the command if
  `expectedVersion` ≠ the order's `txNr` (its event version). Resending cannot succeed, so this is a
  refusal, not a conflict.
- **Concurrent writers:** losing a race for an order's next version raises a
  `ConcurrencyFailureException`. Over REST this is a 409 `concurrent-modification` that the client
  may retry. On Kafka it is retried without limit and never dead-lettered.

## HTTP mapping

`CommandController` maps the `CommandDispatch` outcome, and `GlobalExceptionHandler` maps exceptions
to RFC 7807 problem details:

| Situation | Status | Problem type |
|---|---|---|
| Applied, created order/execution | 201 | — (`CommandResult` with `eventVersion` for read-your-writes) |
| Applied, other | 200 | — |
| Refused | 400 | — (`CommandResult` status `FAILED`, message) |
| Duplicate `commandId` | 409 | `urn:oms:error:duplicate-command` |
| Unsupported type | 501 | — |
| Bean validation failure | 400 | `urn:oms:error:validation-failed` |
| `IllegalArgumentException` | 400 | `urn:oms:error:bad-request` |
| `StateTransitionException` | 409 | `urn:oms:error:invalid-state-transition` |
| `DataIntegrityViolationException` | 409 | `urn:oms:error:conflict` |
| `ConcurrencyFailureException` | 409 | `urn:oms:error:concurrent-modification` |
| anything else | 500 | `urn:oms:error:internal` |

## Tests

Relevant tests in `oms-core/src/test/java/org/example/oms`:

- `api/CommandControllerWebMvcTest`, `api/CommandModelValidationTest`: HTTP mapping and validation.
- `config/CommandListenerTest`, `integration/CommandListenerKafkaIntegrationTest`: Kafka intake.
- `integration/CommandHeaderIntegrationTest`.
- `integration/CommandLogIntegrationTest`, `integration/CommandLogKafkaIntegrationTest`: command log.
- `integration/DuplicateCommandIntegrationTest`, `integration/ExpectedVersionIntegrationTest`.
- `integration/CommandDeadLetterIntegrationTest`, `integration/CommandErrorPolicyIntegrationTest`,
  `integration/CommandRetryBudgetIntegrationTest`.
- `integration/TwoInstanceIntegrationTest`: concurrent writers.
