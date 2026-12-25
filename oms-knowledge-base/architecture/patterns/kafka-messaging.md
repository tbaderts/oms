---
type: Pattern
title: "Kafka Messaging"
description: "How services consume and produce Kafka messages in the OMS: Avro records from oms-contracts, one error policy for every client (retry what may succeed for a configurable window, dead-letter what cannot), consumers that decode and dispatch in one transaction, and producers that only publish through the transactional outbox."
tags: [pattern, kafka, avro, consumer, producer, outbox, dead-letter, retry]
status: draft
updated: "2026-12-25T10:00:00Z"
sources:
  - resource: "repo:oms-core/src/main/java/org/example/oms/config/CommandListener.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/config/KafkaConsumerConfig.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/config/CommandBackOffs.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/config/VenueFactRefusedException.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/command/RefusalPolicy.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/VenueFactRefusalIntegrationTest.java"
  - resource: "repo:oms-kafka-errors/src/main/java/org/example/kafka/errors/ErrorClassifier.java"
  - resource: "repo:oms-kafka-errors/src/main/java/org/example/kafka/errors/ErrorPolicyProperties.java"
  - resource: "repo:oms-kafka-errors/src/main/java/org/example/kafka/errors/DeadLetters.java"
  - resource: "repo:oms-kafka-errors/src/main/java/org/example/kafka/errors/DeadLetterTopicProvisioner.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/OutboxDeadLetterPublisher.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/example/simulator/kafka/errors/KafkaErrorHandlingConfig.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/example/simulator/kafka/CommandGateway.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/example/streaming/kafka/errors/RecordErrorPolicy.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/kafka/errors/KafkaClientCoverageTest.java"
  - resource: "repo:oms-kafka-errors/src/test/java/org/example/kafka/errors/NoServiceCopiesTest.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/config/KafkaTopicProvisioner.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/command/CommandRegistrations.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/command/CommandRegistry.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/OutboxRelay.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/MessagePublisher.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/example/streaming/config/KafkaConfig.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/CommandRetryBudgetIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/CommandDeadLetterIntegrationTest.java"
---
# Kafka Messaging

**Use this pattern for any new topic, consumer or producer.** Topics, keys and schemas are
documented on the [Message API](../../domain/interfaces/message-api.md); the reasons are in
[ADR-005 Transactional Outbox](../decisions/ADR-005-transactional-outbox.md).

## Messages

- Every record is an Avro class generated from `oms-contracts/src/main/avro`
  ([Contract-first Code Generation](contract-first-codegen.md)). No JSON payloads, no hand-written
  message classes.
- Subjects are registered ahead of deployment (`registerSchemas`); services run with
  `auto.register.schemas=false`.
- **Key = the aggregate.** Records of one order tree are keyed by `rootOrderId` (the order's own id
  while every order is its own root), so they share a partition and keep their order.

## Error policy (every consumer and producer)

Every Kafka client in every service follows one policy (SPEC-0077). The policy exists once, in the
plain library `oms-kafka-errors` (package `org.example.kafka.errors`, SPEC-0107): `ErrorClassifier`,
`ErrorPolicyProperties`, `DeadLetters`, `DeadLetterMetrics` and `DeadLetterTopicProvisioner`, with
their unit tests.

- oms-core, oms-streaming-service and oms-exchange-simulator pull it in like oms-contracts
  (`includeBuild('../oms-kafka-errors')` in their own `settings.gradle`, so each still builds
  standalone). Each keeps only its wiring: error handlers, dead-letter senders and bean configuration.
- The library's `NoServiceCopiesTest` fails its `check`, naming the file, if a service module carries
  one of the five classes again.
- The library has no Spring Kafka, so `DeadLetters.DltHeaders` spells out Spring's `kafka_dlt-*`
  header names; tests pin them to Spring's `KafkaHeaders.DLT_*`. A service without Spring Kafka
  (oms-streaming-service) uses these constants.

- **Retryable or not.** `ErrorClassifier` looks at the whole cause chain.
  - **Not retryable**, dead-lettered at once: `NullPointerException`, `ClassCastException`,
    `IllegalArgumentException`, `IndexOutOfBoundsException`, `UnsupportedOperationException`,
    `SecurityException`, `AccessDeniedException` (file and Spring Security), Kafka
    `AuthorizationException`, SQLState `42501` (permission denied), and (de)serialization, Avro and
    message-conversion errors.
  - **Except** a (de)serialization error caused by an `IOException`: that is the schema registry
    being unreachable, not bad data, so it is retried.
  - **Everything else is retryable**, including `IllegalStateException` and broker timeouts.
- **The retry window.** A retryable failure is retried with exponential back-off until
  `retry-for` has passed since the record first failed; then it is dead-lettered.
  ```yaml
  kafka.error-policy:
    service-name: oms-core      # names the dead-letter topics and tags the metrics
    retry-for: PT2M             # how long a retryable failure is retried
    initial-interval: PT0.5S
    max-interval: PT30S         # <= retry-for, and below max.poll.interval.ms (5 minutes)
    multiplier: 2.0
  ```
- **Dead-letter topics.** `<source topic>.<service-name>.DLT`, e.g. `commands.oms-core.DLT` or
  `oms_orders.oms-streaming-service.DLT`: one per source topic and service, so two services never
  write to the same one. `DeadLetterTopicProvisioner` creates them at startup with the source
  topic's partition count, and grows one that has fewer. A dead letter goes to the partition its
  record came from. A source topic that does not exist yet at startup (on a fresh stack oms-core
  creates its topics after its migrations) is retried in the background every 10 s until it does.
- **What a dead letter carries.**
  - The value exactly as it arrived (for a producer, as it was to be sent), with the original key
    and headers.
  - Spring's `kafka_dlt-*` headers: exception class, message, stack trace (bounded to 8 KB), and the
    original topic, partition, offset and time.
  - `dlt-source` (`consumer` or `producer`) and `dlt-service`.
- **Metrics.** `kafka.dead.letters{service,topic,side,exception}` counts dead letters;
  `kafka.dead.letters.failed{service,topic}` counts dead letters that could not be written. A
  consumed record whose dead letter fails is not acknowledged, so it is read again.
- **Producers.** The Kafka client's own retries are the window: `delivery.timeout.ms = retry-for`,
  `request.timeout.ms` between 1 s and 30 s, `retries` unbounded. A send that still fails is
  dead-lettered.
- **Coverage.** Each service has a `KafkaClientCoverageTest`. It finds every class holding a Kafka
  client and fails unless the class is listed with how it follows the policy, or why it is exempt.
  Add every new consumer or producer there.

### Where each service applies it

| Service | Consumers | Producers |
|---|---|---|
| oms-core | `commands`: `commandErrorHandler` (Spring `DefaultErrorHandler`) | the outbox relay, see [Producing](#producing) |
| oms-exchange-simulator | `oms_orders`: `orderErrorHandler`, applied by Boot to the listener factory | `CommandGateway`: asynchronous sends, dead-lettered by `CommandDeadLetterPublisher` |
| oms-streaming-service | both Reactor receivers: `RecordErrorPolicy.process` per record | only the dead-letter sender |

## Consuming (oms-core `commands`)

1. **Decode yourself.** `CommandListener` receives the value as bytes and decodes it with
   `CommandDecoder`. The `CommandRegistry` then maps the record to its command-API model (the
   listener copies the header in). A record that cannot be decoded, or a type with no registry entry,
   goes to `commands.oms-core.DLT` exactly as it arrived, without retries. Every consumer reads
   bytes and decodes in code for this reason: a deserializer that throws inside the client never
   reaches the error policy.
2. **The ids are in the log context.** The dispatcher puts the command's type and ids into the MDC
   for every line logged while the command is processed, and logs its one outcome line ([Logging and Tracing](logging-and-tracing.md)).
3. **Dispatch in one transaction.** The command goes to `CommandDispatcher.dispatch`, which runs
   the processor its type's registry entry names in one database transaction: the change, the
   outgoing messages staged in the outbox and an `APPLIED` command-log row commit together. A
   `REFUSED` or `FAILED` row is written after that transaction has rolled back, on its own
   (SPEC-0137; [Transaction Handling](transaction-handling.md#outcomes)).
4. **Refusals are answers, not failures.** A command refused by the business rules (illegal state,
   duplicate `commandId`, `expectedVersion` mismatch) is logged as `REFUSED` and acknowledged.
   Only a business rule refuses. A pipeline task that fails with an exception is a fault: the
   processor throws `PipelineFaultException`, the command is logged as `FAILED`, and rule 5
   applies to the task's exception, which is the wrapper's cause (SPEC-0134;
   [Task Orchestrator](../../framework/task-orchestrator.md#error-handling)).
   - **A refused fact of the venue is kept, not acknowledged** (SPEC-0135). A fill, accept, reject,
     cancel, cancel reject or replace happened at the venue whether or not the OMS can apply it.
     Each command type states its `RefusalPolicy` in `CommandRegistrations`:

     | Command types | Sent by | A refusal over Kafka is |
     |---|---|---|
     | `ExecutionCreateCmd`, `OrderAcceptCmd`, `OrderRejectCmd`, `OrderCancelCmd`, `OrderCancelRejectCmd`, `OrderReplaceCmd` | the venue | `KEPT` |
     | the other nine | clients, traders, operations, the schedulers | `FINAL`: acknowledged |

     For a `KEPT` type the listener still counts `refused` and the command log still gets its
     `REFUSED` row. Then it throws `VenueFactRefusedException`, and the error handler writes the
     record to `commands.oms-core.DLT` at once, without a retry: the same rules would refuse it
     again. The dead letter has the original bytes and the reason
     (`<type> refused: <reason>`); `kafka.dead.letters` counts it with
     `exception="VenueFactRefusedException"`; one WARN line names the type, the order, the reason
     and the topic. An operator redrives it once the cause is gone, for example after the missing
     accept was applied, or books it outside the OMS
     ([runbook](../../infrastructure/observability.md#oms-dead-letters)).
   - **A repeat is acknowledged whatever its type**: a `commandId` the order already applied, and a
     fill whose `(orderId, execId)` is stored (`DeduplicateExecutionTask`, the second step of the
     fill pipeline, so it is recognised whatever the order's state is by now). A fact that was
     refused is not a repeat when it comes again: it is refused and dead-lettered again.
   - Over REST nothing is dead-lettered: the caller has the refusal and keeps the fact.
5. **Failures follow the [error policy](#error-policy-every-consumer-and-producer).**
   `KafkaConsumerConfig.commandErrorHandler` retries a retryable failure for the window. It sends the
   record to `commands.oms-core.DLT` once the window has passed, or at once if the failure cannot
   succeed.
   - **Where operators see it.** oms-ui's **Dead letters** tab lists every `.DLT` topic and shows its
     latest records, with those details and the value decoded through the schema registry. It
     reads without consuming: no consumer group, no commit (SPEC-0075; [Query API](../../domain/interfaces/query-api.md#operations-outbox-and-dead-letters)).
   - **Resending** is the Redrive button there, or the redrive endpoint (SPEC-0099;
     [below](#producing)).
   Concurrency failures (a lost version race, lock timeout, deadlock) take precedence. They are
   retried with their own back-off, capped at `kafka.consumer.concurrency-max-interval-ms`, and are
   never dead-lettered; after `kafka.consumer.concurrency-error-after-attempts` each retry is logged
   as an error (`CommandBackOffs`).
   - **A lock timeout is the common case** (SPEC-0136). A command waits at most
     `oms.database.lock-timeout-ms` (3 s) for the order's row or the account's limit row, then
     fails and is redelivered until the holder is done; it is applied once. The command log has a
     `FAILED` row per attempt
     ([Transaction Handling](transaction-handling.md#bounded-waits)).
   - **A cancelled statement and an empty connection pool are not concurrency failures.** They
     are retried for the window and then dead-lettered, like any other retryable failure.
6. **Be idempotent.** Delivery is at least once. oms-core de-duplicates commands on
   `(orderId, commandId)`, and fills on `(orderId, execId)` too. The same holds over REST, where every
   command but a create must carry a `commandId` and a repeat is answered 409
   ([Command API](../../domain/interfaces/command-api.md), SPEC-0145). A consumer of the event topics
   de-duplicates on the record's natural key (for fills `(orderId, execId, orderVersion)`).
   - **A venue adapter sends stable ids.** A resent answer must carry the `commandId` of the first
     send, and a resent fill its `execId`. Resent under a new id, an accept or a cancel is refused
     by the order's state, not as a repeat, and is dead-lettered (rule 4).
     oms-exchange-simulator derives the `commandId` of a reject, cancel, cancel reject and
     replace from the event it answers, and the `execId` of a fill from the order and the fill's
     number. Its accepts and fills carry a fresh `commandId`: a replayed order event yields a
     repeated fill, which is acknowledged, and a second accept, which is dead-lettered
     (SPEC-0151 gives the accept a derived id).
   - **What counts as a repeat is decided by the id alone.** A fill that reuses a stored `execId`
     with another quantity or price is acknowledged as already applied. A `commandId` must not be
     reused for another order of the same tree: the fact's own order would accept it, the client
     order's event log would not, and the fact would be acknowledged as a duplicate.

### Adding a command type

Every command type oms-core handles is declared once, as a `CommandType` entry in
`CommandRegistrations` (SPEC-0106). The entry holds:

- the command-API model, the Avro record and how the record maps to the model;
- the order the command names, for the command log;
- the processor, with the adapter that turns its result into a `CommandDispatch`;
- the problem type of a REST refusal, when it has one;
- the roles that may send it over REST (SPEC-0098);
- whether a refusal over Kafka is `FINAL` or `KEPT` (SPEC-0135, rule 4 above). The builder requires
  it, so a type cannot be added without the decision.

`CommandListener`, `CommandDispatcher` and `CommandController` ask the `CommandRegistry` and list no
types themselves. To add a type:

1. Add the schema to `oms-cmd-api.yml` (discriminator mapping) and the record to
   `oms-contracts/src/main/avro`, then rebuild oms-contracts.
2. Add one `CommandType` entry to `CommandRegistrations`.

`CommandRegistryCompletenessTest` fails, naming the type, until the entry exists. Two entries for
one type stop the application from starting. The quote commands have no entry yet and dead-letter.

Listener concurrency equals the topic's partition count; `KafkaTopicProvisioner` creates missing
topics at startup and never resizes an existing one.

Reactive consumers (the streaming service) use Reactor Kafka with one `ReceiverOptions` per topic
and observation enabled, so each record's span continues the producer's trace. Records are handled
one at a time (`concatMap`) through `RecordErrorPolicy`. An offset is acknowledged only once its
record was handled or dead-lettered.

## Producing

- **Never call `KafkaTemplate` from a command path.** Stage the message in the `outbox` table in the
  command's transaction (`OrderEventAppender` does this for order and execution changes).
- `OutboxRelay` (one leader per database) drains the outbox after commit, in commit order per
  aggregate, through `MessagePublisher`. A failing aggregate holds only its own later messages.
- **Outbox failures follow the error policy.**
  - A retryable failure waits out its back-off (`next_attempt_at`). It is retried until `retry-for`
    has passed since it first failed (`first_failed_at`).
  - Then, or at once for a failure that cannot succeed, the message is sent to
    `<topic>.oms-core.DLT` and parked (`parked_at`, `dead_letter_topic`). A parked message keeps
    holding its aggregate's later messages until an operator redrives it (SPEC-0099): its retry
    state is reset and the relay, not the operator's request, publishes it
    ([Event Publication](../../capabilities/event-publication.md)).
  - **An unreachable broker is not the message's fault.** While Kafka is down, rows are retried
    without counting against the window, and nothing is dead-lettered; a failure after the outage
    starts a fresh window.
  - **The dead letter's value** is the Avro record as it would have been sent, serialized under the
    source topic's subject (the dead-letter topics have no registered subject of their own). If the record cannot
    be built or serialized, it is a JSON document of the row (`content-type: application/json`).
    If the dead-letter topic refuses it, the row is parked without a dead letter and
    `kafka.dead.letters.failed` counts it. If the broker is unreachable, the row stays pending and
    is tried again.
  - `outbox.max-attempts` (default 50) is only a backstop.
- Services that are not the system of record (the exchange simulator) produce commands directly
  to `commands`; they own no state that the message must agree with.
- **The one exception in oms-core: command redrive (SPEC-0099, an approved P-06 exception).**
  `CommandRedriveService` writes a dead-lettered command from `commands.oms-core.DLT` back to
  `commands` synchronously, through `CommandRedriveSender` (implemented by `MessagePublisher` with
  the existing dead-letter producer). Why not the outbox: the operator's answer needs the partition
  and offset written, and a Kafka outage must answer `503` with nothing written rather than queue the
  redrive. P-06's risk does not arise: the redrive writes nothing to the database, and a duplicate
  is refused by the command path's idempotency (FR-010). The record keeps its key, value and
  non-DLT headers; the `kafka_dlt-*`, `dlt-source` and `dlt-service` headers are dropped and
  `oms-redrive-of` = `<dlt topic>/<partition>/<offset>` is added. SPEC-0109's ArchUnit P-06 rule
  lists `CommandRedriveService` as its one allowed class for this (the entry allows the class, not
  only the sender), and refuses `CommandRedriveSender` in any other class. No other class may
  publish this way.

## Testing

Integration tests extend `AbstractKafkaPostgresIntegrationTest` (Testcontainers Kafka and
PostgreSQL). Examples: `CommandRetryBudgetIntegrationTest`, `CommandDeadLetterIntegrationTest`,
`CommandErrorPolicyIntegrationTest`, `OutboxDeadLetterIntegrationTest`,
`OrderExecutionPublicationIntegrationTest` (ordering on a three-partition topic).

The simulator (`OrderListenerErrorPolicyIntegrationTest`, `CommandGatewayIntegrationTest`) and the
streaming service (`StreamErrorPolicyIntegrationTest`) prove the policy against a Testcontainers
broker. Tests shorten the window to `retry-for: PT3S`.
