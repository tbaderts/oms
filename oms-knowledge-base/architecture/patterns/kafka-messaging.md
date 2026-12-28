---
type: Pattern
title: "Kafka Messaging"
description: "How services consume and produce Kafka messages in the OMS: Avro records from oms-contracts, one error policy for every client (retry what may succeed for a configurable window, dead-letter what cannot), consumers that decode and dispatch in one transaction, and producers that only publish through the transactional outbox."
tags: [pattern, kafka, avro, consumer, producer, outbox, dead-letter, retry]
status: draft
updated: "2026-12-28T08:56:02Z"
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
  - resource: "repo:oms-streaming-service/src/main/java/org/example/streaming/kafka/LivePositions.java"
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
  while every order is its own root), so they share a partition and keep their order. Command
  records are the exception: their key is the order the command addresses, so a child order's
  commands carry the child's id, not the root's.
- **A consumer ignores a version it has passed.** For an order, a consumer ignores a message whose
  version (`eventId`) is at or below the last one it applied for that order (SPEC-0149). Delivery is
  at least once, and a redrive from a dead-letter topic writes an old message behind newer ones.
  oms-streaming-service does so in `LateVersionFilter`: it keeps the last version of the
  `streaming.late-version-filter.max-orders` (100,000) orders used most recently, in memory, and counts
  what it drops in `streaming.order.events.dropped{reason="late-version"}`. After a restart the first
  message of each order passes, and each subscription still judges it against its snapshot.

## Consumer groups: shared or one for each instance

| The consumer | Group | Example |
|---|---|---|
| does work that must happen once for each record | one fixed name, shared by all instances: Kafka shares the partitions out | oms-core (`orders-group`), the exchange simulator |
| keeps or passes on something in its own process, so every instance needs every record | a new name at each start | oms-streaming-service (`streaming-service-<random>`, SPEC-0176) |

A group of the second kind has no use for committed offsets: it starts at the end and keeps its positions in the process
(`LivePositions`). Its names need one prefix, so that alerts and panels can leave out the empty groups of stopped instances.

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
    `AuthorizationException`, SQLState `42501` (permission denied), SQLState class `22` (a data
    exception: a value too long, out of range or of the wrong form, SPEC-0150), and
    (de)serialization, Avro and message-conversion errors.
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
   - **A dead letter holds its order's later commands** ([below](#held-behind-a-dead-letter), SPEC-0149).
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
     oms-exchange-simulator derives the `execId` of a fill from the order and the fill's number, the
     fill's `commandId` from that `execId`, and the `commandId` of every other answer from the event
     it answers (SPEC-0151). The accept of a replayed order event is therefore a repeat and is
     acknowledged. So are its fills when the fill plan repeats; the `random` fill model draws a new
     one ([Exchange Simulator](../context/exchange-simulator.md)).
   - **What counts as a repeat is decided by the id alone.** A fill that reuses a stored `execId`
     with another quantity or price is acknowledged as already applied. A `commandId` must not be
     reused for another order of the same tree: the fact's own order would accept it, the client
     order's event log would not, and the fact would be acknowledged as a duplicate.

### Held behind a dead letter

A command that is dead-lettered was not applied, so the ones after it must not be applied before it:
a cancel that ran ahead of a dead-lettered fill leaves an order no redrive can correct. So every
dead-lettered command record **holds its order's tree** until an operator has redriven it (SPEC-0149).

- **The hold.** Before the error handler writes the dead letter, it writes a row to
  `held_command_keys` (changelog 035): the record's topic, partition, offset and key, the root order
  of the tree the key names, and the cause. If that insert fails the record is delivered again, so
  there is no dead letter without its hold. A record that names no known order (a create, or one that
  cannot be decoded and has another key) holds its key only. A record without a key holds nothing.
- **What is held.** Every command that names an order of the tree, from every entry point.
  `CommandDispatcher` asks `HeldKeys` in the command's transaction, before the processor, and throws
  `KeyHeldException`. The command log gets a `REFUSED` row `Held behind <topic>/<partition>/<offset>`.

  | Entry point | A held command |
  |---|---|
  | Kafka | goes to `commands.oms-core.DLT` too, at once, with the header `dlt-held-behind: <topic>/<partition>/<offset>`, and holds in its turn; counted `oms.commands.consumed{outcome="held"}` |
  | REST | is answered `409` `urn:oms:error:key-held` ([Command API](../../domain/interfaces/command-api.md)); it holds nothing, and the caller sends it again after the release |
  | Expiry and end of day | the order is skipped until the next run, counted in `oms.end-of-day.skipped{step,venue}` |

  Commands of other orders on the same partition are applied as usual. A create names no order, so
  placing a new order is never held, unless its record's key is.
- **Redriving.** The tree's dead letters go back in the order they were held. One whose earlier dead
  letter is still there, or was redriven but is not handled yet, is refused with `422`, and the answer names
  the earlier one. A redriven command carries `oms-redrive-hold: <topic>/<partition>/<offset>`, the
  position of the hold it answers. **The header is reserved for the redrive**: a record that carries it is
  not checked against the holds.
- **The release.** The hold goes when the redriven command has been handled: applied, or refused and
  acknowledged. The tree is free when its last row is gone. If the redriven command is dead-lettered again,
  its new row replaces the old one:
  - after a fault, in the same place, so the commands behind it still wait;
  - as a refused fact of the venue, at the end, because what it waits for (the accept of a fill that
    outran it) may be among the commands behind it.

  A record whose dead letter could not be written is delivered again. If it is applied then, its hold goes too.
- **What does not hold:** an acknowledged repeat, and a concurrency failure, which is retried until it
  clears.
- **Limits.**
  - The hold begins when the command is given up. While it is still retried (`retry-for`), its own
    partition waits, but a REST command, a job or another partition of the tree can overtake it.
  - The tree is found by the record's key. A sender must key a command by the order it addresses; the
    dead letter of one that does not holds the key's tree, not the order's.
  - The hold is checked before duplicates are: a repeat of an applied command is held too while its tree is.
- **The cost.** One statement per command, on a table that is almost always empty. An order tree stops
  until an operator acts; the gauge `oms.commands.held_keys` counts the trees that wait
  ([runbook](../../infrastructure/observability.md#oms-dead-letters)).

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
  redrive. P-06's risk does not arise: the redrive changes no order in the database (it notes the time on the dead letter's hold), and a duplicate
  is refused by the command path's idempotency (FR-010). The record keeps its key, value and
  non-DLT headers; the `kafka_dlt-*`, `dlt-source`, `dlt-service` and `dlt-held-behind` headers are dropped,
  `oms-redrive-of` = `<dlt topic>/<partition>/<offset>` is added, and `oms-redrive-hold` when the dead
  letter [holds its order](#held-behind-a-dead-letter). SPEC-0109's ArchUnit P-06 rule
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
