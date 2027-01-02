---
type: Pattern
title: "Kafka Messaging"
description: "Kafka consumer and producer setup in every OMS service, with the shared error policy: which exceptions are retried and for how long, dead-letter topics and their headers, order trees held behind a dead letter, and how an operator redrives a message."
tags: [pattern, kafka, consumer, producer, retry, error-handling, dead-letter, dlt, redrive, held-keys, outbox]
status: stable
updated: "2027-01-02T08:08:37Z"
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/CommandListener.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/KafkaConsumerConfig.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/KafkaProducerConfig.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/CommandBackOffs.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/KafkaTopicProvisioner.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/CommandRegistrations.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/HeldKeys.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OutboxRelay.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OutboxDeadLetterPublisher.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/admin/CommandRedriveService.java"
  - resource: "repo:oms-kafka-errors/src/main/java/org/omslab/kafka/errors/ErrorClassifier.java"
  - resource: "repo:oms-kafka-errors/src/main/java/org/omslab/kafka/errors/ErrorPolicyProperties.java"
  - resource: "repo:oms-kafka-errors/src/main/java/org/omslab/kafka/errors/DeadLetters.java"
  - resource: "repo:oms-kafka-errors/src/main/java/org/omslab/kafka/errors/DeadLetterTopicProvisioner.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/kafka/errors/KafkaErrorHandlingConfig.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/kafka/CommandGateway.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/config/KafkaConfig.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/kafka/errors/RecordErrorPolicy.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/CommandErrorPolicyIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/HeldKeyIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/kafka/errors/KafkaClientCoverageTest.java"
relations:
  specifies: [/capabilities/event-publication.md, /capabilities/failure-recovery.md]
  decidedBy: [ADR-005]
---
# Kafka Messaging

This page covers how the services consume and produce Kafka messages, and what happens to a message
that fails. Topics, keys and message fields are on the
[Message API](../../domain/interfaces/message-api.md). oms-core, the exchange simulator and the streaming
service use Kafka; the price service and oms-ui do not.

## Messages

These rules hold for every record on every topic.

- **Avro only.** A record is a class generated from `oms-contracts/src/main/avro`
  ([Contract-first Code Generation](contract-first-codegen.md)). The key is a string.
- **The key is the order tree** on the event topics (`rootOrderId`), so all records of a tree share a
  partition and keep their order. A command's key is the id of the order it addresses.
- **Schemas are registered ahead of deployment**; services run with `auto.register.schemas=false`
  ([registration](../../domain/interfaces/message-api.md#subjects-and-registration)).
- **Delivery is at least once.** What a consumer must do about repeats and late messages:
  [Idempotence](../concepts/idempotence.md#what-a-kafka-consumer-must-do).

## Topic setup

oms-core creates the four topics that are missing when it starts (`KafkaTopicProvisioner`), with
`kafka.topics.partitions` (6) and `kafka.topics.replication-factor` (1).

**It never resizes a topic.** More partitions would move keys, and new records of an order could overtake
older ones. A topic with fewer partitions than configured gets a warning. To resize one: stop the
producers, let the consumers drain it, resize it, restart.

oms-core uses Kafka only with `kafka.enabled=true` (`KAFKA_ENABLED`); the default is false.

## Consumer setup

Every consumer reads the value as bytes and decodes it in its own code. A deserializer that throws inside
the client would never reach the error policy.

| | oms-core | Exchange simulator | Streaming service |
|---|---|---|---|
| Class | `CommandListener` | `OrderMessageListener` | receivers in `KafkaConfig` |
| Topics | `commands` | `oms_orders` | `oms_orders`, `oms_executions` |
| Library | Spring Kafka | Spring Kafka | Reactor Kafka |
| Group | `orders-group` | `exchange-simulator` | `streaming-service-<random>`, new at each start |
| Starts at | earliest | latest | the end, then its own positions (`LivePositions`) |
| Decoder | `CommandDecoder` | `OrderMessageDecoder` | `AvroRecordDecoder` |
| Parallelism | one thread per partition of `commands` | one thread | one record at a time per topic |
| Error handling | `KafkaConsumerConfig.commandErrorHandler` | `KafkaErrorHandlingConfig.orderErrorHandler` | `RecordErrorPolicy` |

An offset is committed only after the record was handled or dead-lettered. If the streaming service's
receiver itself fails, it reconnects after 1 second to 5 minutes.

**Which group to choose.** Work that must happen once per record needs one fixed group shared by all
instances. A service that passes every record on from its own process needs a new group per start. Give
those groups a common prefix, so alerts can leave out the empty groups of stopped instances.

## Producer setup

All producers use `acks=all` and idempotence, and take their time limits from the error policy
(`ErrorPolicyProperties.producerTimeouts`). With the default window of 2 minutes:

| Client setting | Value | Comes from |
|---|---|---|
| `delivery.timeout.ms` | 120000 | `retry-for` |
| `request.timeout.ms` | 30000 | `retry-for`, held between 1 s and 30 s |
| `retries` | unlimited | the delivery timeout ends them; a value in `application.yml` is overridden |

| Producer | Writes | Class |
|---|---|---|
| oms-core, events | the event topics, Avro | `MessagePublisher`, called only by `OutboxRelay` |
| oms-core, bytes | the outbox's dead letters and redriven commands | the same class, with a byte template |
| oms-core, bytes | the command consumer's dead letters | Spring's `DeadLetterPublishingRecoverer` (`KafkaConsumerConfig`) |
| Exchange simulator | `commands`, asynchronously, with `TopicRecordNameStrategy` | `CommandGateway` |
| Exchange simulator, bytes | dead letters | `DeadLetterProducer` |
| Streaming service | dead letters only | `StreamingDeadLetterPublisher` |

oms-core also sets `max.in.flight.requests.per.connection` 5, `max.block.ms` 10000 and
`retry.backoff.ms` 250.

## Producing

**In oms-core a message leaves only through the outbox** (policy P-06). Never call a `KafkaTemplate` from a
command path; `OrderEventAppender` stages the message in the command's transaction, and `OutboxRelay`
sends it after the commit. How the relay claims, orders and sends:
[Event Publication](../../capabilities/event-publication.md); the row:
[Outbox Message](../../domain/model/outbox-message.md).

There are two exceptions:

- **The command redrive** writes to `commands` directly (`CommandRedriveService`, an approved exception to
  P-06). The operator needs to know at once whether it was written, and it changes no order.
- **The exchange simulator** sends commands directly. It owns no state that a message must agree with.

## Error policy (every consumer and producer)

Every Kafka client follows one policy: retry what may succeed, for a limited time; dead-letter the rest.
It lives in the library `oms-kafka-errors` (`org.omslab.kafka.errors`), which each service includes as a
composite build. A service holds only its wiring, never a copy of the classes (`NoServiceCopiesTest`).

| Setting (`kafka.error-policy.*`) | Variable | Default | Meaning |
|---|---|---|---|
| `retry-for` | `KAFKA_RETRY_FOR` | `PT2M` | how long a retryable failure is retried |
| `initial-interval` | `KAFKA_RETRY_INITIAL` | `PT0.5S` | first wait |
| `multiplier` | | 2.0 | growth of the wait |
| `max-interval` | `KAFKA_RETRY_MAX` | `PT30S` | longest wait; at most `retry-for` and below 5 minutes |
| `service-name` | | the service | names the dead-letter topics and tags the metrics |

**A new client must be listed** in its service's `KafkaClientCoverageTest`, with how it follows the policy or
why it is exempt. The test finds every class with a Kafka client and fails on an unlisted one.

### Which errors are retried, and the backoff

`ErrorClassifier` looks at the whole cause chain.

| Result | Exceptions |
|---|---|
| Not retryable: dead-lettered at once | `NullPointerException`, `ClassCastException`, `IllegalArgumentException`, `IndexOutOfBoundsException`, `UnsupportedOperationException`, `SecurityException`, access denied (file, Spring Security, Kafka authorization) |
| Not retryable | serialization, deserialization, Avro and message-conversion errors, `RecordTooLargeException`, `InvalidTopicException` |
| Not retryable | SQL state 42501 (permission denied) and class 22 (a value too long, out of range or of the wrong form) |
| Retryable | everything else, `IllegalStateException` and broker timeouts included |

A serialization or Avro error caused by an `IOException` is retryable: the schema registry could not be
reached, and the data may be fine. Reading a cut-off record raises an `IOException` too, so a service that
decodes with the plain deserializer retries such a record before it is dead-lettered. oms-core tells the two apart
([below](#consuming-oms-core-commands)).

### Order of the rules in oms-core

`KafkaConsumerConfig.commandErrorHandler` applies the first rule that fits:

1. A refused fact of the venue or a held command: dead letter at once.
2. A concurrency failure (version race, lock timeout, deadlock): retried **without end**, first after 0.5 s,
   at most 5 s apart (`KAFKA_CONCURRENCY_MAX_INTERVAL_MS`). It is never dead-lettered. From attempt 120
   each one is logged as an ERROR.
3. A retryable failure: retried for `retry-for`, then dead-lettered.
4. Anything else: dead letter at once.

A cancelled statement and an empty connection pool fall under rule 3
([Bounded waits](transaction-handling.md#bounded-waits)).

## Consuming (oms-core `commands`)

1. **Decode.** `CommandListener` decodes the bytes, and `CommandRegistry` maps the record to its
   command model. A record that is no Avro, is damaged or names an unknown schema id, or a type without a
   registry entry, is dead-lettered as it arrived. When the schema registry cannot be reached and the schema is not
   cached yet, the record is retried under rule 3 and its partition waits (`CommandDecoder`).
2. **Dispatch.** `CommandDispatcher.dispatch` runs the command in
   [one transaction](transaction-handling.md#the-command-path) and logs
   [one line](logging-and-tracing.md#one-line-per-command-spec-0141).
3. **Repeats are acknowledged**, whatever their type ([Idempotence](../concepts/idempotence.md)).
4. **Refusals depend on the type.** Each type states its `RefusalPolicy` in `CommandRegistrations`:

   | Types | Policy | A refusal is |
   |---|---|---|
   | `ExecutionCreateCmd`, `OrderAcceptCmd`, `OrderRejectCmd`, `OrderCancelCmd`, `OrderCancelRejectCmd`, `OrderReplaceCmd` | `KEPT` | dead-lettered at once |
   | the other nine | `FINAL` | acknowledged |

   A `KEPT` type reports a fact of the venue. It happened, whether the OMS can apply it or not, so an
   operator must see it (`VenueFactRefusedException`). One that reuses an id with
   [other content](../concepts/idempotence.md#same-id-other-content) is such a fact too. It is redriven when the cause is gone.
5. **Failures follow the [error policy](#error-policy-every-consumer-and-producer).** A fill for an unknown
   order is a failure that cannot succeed, so it is dead-lettered at once.

Over REST nothing is dead-lettered: the caller has the answer and keeps the command.

### Adding a command type

Every command type is declared once, as a `CommandType` entry in `CommandRegistrations`. It holds the
model, the Avro record and the mapping between them, the order that the command names, the processor, the
REST problem type, the roles that may send it, and its refusal policy.

1. Add the schema to `oms-cmd-api.yml` (discriminator mapping) and the record to
   `oms-contracts/src/main/avro`, then build oms-contracts.
2. Add the entry to `CommandRegistrations`. The builder requires the refusal policy.

`CommandRegistryCompletenessTest` fails and names the type until the entry exists. Two entries for one type
stop the start-up. The quote commands have no entry, so they are dead-lettered.

## Dead-letter topics

A dead-letter topic is named `<source topic>.<service>.DLT`, so two services never share one.

| Service | Topics | Written by |
|---|---|---|
| oms-core | `commands.oms-core.DLT` | the consumer |
| oms-core | `oms_orders.oms-core.DLT`, `oms_executions.oms-core.DLT`, `oms_order_executions.oms-core.DLT` | the outbox relay |
| Exchange simulator | `oms_orders.oms-exchange-simulator.DLT` | the consumer |
| Exchange simulator | `commands.oms-exchange-simulator.DLT` | the producer |
| Streaming service | `oms_orders.oms-streaming-service.DLT`, `oms_executions.oms-streaming-service.DLT` | the consumers |

`DeadLetterTopicProvisioner` creates them with the partition count of the source topic, and adds partitions
when the source has more. If the source does not exist yet, it tries again every 10 seconds. A consumer's
dead letter goes to the partition its record came from.

**If the dead letter cannot be written**, a consumed record is not acknowledged and is read again. The relay
keeps its row. The simulator's producer logs and counts the loss.

oms-core writes the hold of a command's key before its dead letter. While the database is away that fails, so
the command is delivered again until the database is back, however long that takes. Nothing is on the
dead-letter topic in the meantime.

### Contents and headers of a dead letter

A consumer's dead letter has the original bytes as its value, with the original key and headers. Added headers:

| Header | Content |
|---|---|
| `kafka_dlt-exception-fqcn`, `kafka_dlt-exception-cause-fqcn`, `kafka_dlt-exception-message`, `kafka_dlt-exception-stacktrace` | the failure |
| `kafka_dlt-original-topic`, `kafka_dlt-original-partition`, `kafka_dlt-original-offset`, `kafka_dlt-original-timestamp` | where the record was |
| `dlt-source`, `dlt-service` | `consumer` or `producer`; the service |
| `dlt-held-behind` | oms-core: the earlier dead letter this command waits for |

A producer's dead letter holds the bytes that were to be sent. If the record cannot be serialized, the
value is JSON (`content-type: application/json`). It has no original partition or offset, and
`kafka_dlt-original-timestamp` is the time of the dead-lettering.

## Failures of the outbox relay

A failing message holds only the later messages of its own topic and key.

- **The broker or the schema registry cannot be reached:** the row stays pending. No attempt is counted and there
  is no time limit.
- **A retryable failure:** retried for `retry-for`, or at most 50 attempts (`OUTBOX_MAX_ATTEMPTS`).
- **After that, or at once if it cannot succeed:** the message is dead-lettered and its row *parked*. It
  holds the later messages of its key until an operator redrives it.
- **The dead-letter topic refuses it:** the row is parked without a dead letter.

## Held behind a dead letter

**A dead-lettered command holds its order tree in oms-core until an operator has redriven it.** Otherwise a
cancel could be applied before the fill that failed, and no redrive could correct the order.

The error handler writes a row to `held_command_keys` before it writes the dead letter (`HeldKeys`). The
row names the record's position and key, and the root of the tree that the key names. `CommandDispatcher`
checks the table inside each command's transaction.

| Command arrives through | While its tree is held |
|---|---|
| Kafka | dead-lettered at once with `dlt-held-behind`, and holds in its turn |
| REST | 409 `urn:oms:error:key-held`; the caller sends it again later |
| Expiry and end of day | the order is skipped until the next run (`oms.end-of-day.skipped{step,venue}`) |

Other orders on the partition go on. A create names no order, so it is held only if its key is.

**The hold ends** when the redriven command was handled: applied, or refused and acknowledged. If it is
dead-lettered again, a fault keeps its place in the queue, and a refused venue fact goes to the end, because
the accept it waits for may be behind it.

### Limits of the hold

- It begins when the command is given up. While the command is still being retried, a REST command or a job
  can overtake it.
- The tree is found by the record's key. A sender must key a command by the order it addresses. A record
  without a key holds nothing.
- The hold is checked before duplicates, so a repeat is held too.
- A tree can be released without a redrive only by deleting its rows in `held_command_keys` by hand
  ([TD-30](../technical-debt/technical-debt-register.md)).

## Redrive of dead letters

An operator with the role `oms-ops` sends a message again from the admin UI or the
[Command API](../../domain/interfaces/command-api.md).

| Kind | Request | Effect |
|---|---|---|
| Command | `POST /api/command/admin/dead-letters/{topic}/records/{partition}/{offset}/redrive` | writes the record back to `commands` with its key and value |
| Outbox message | `POST /api/command/admin/outbox/messages/{id}/redrive` | un-parks the row; the relay sends it, then those behind it |

- **Only `commands.oms-core.DLT` can be redriven as a command.** Any other topic is answered 422.
- **A tree's dead letters go back in the order they were held.** One that is not next is answered 422 with
  the position of the earlier one.
- The answer is 503 if Kafka did not confirm the write. The record may still have been written; a second
  redrive is safe, because a repeated command is refused as a duplicate.
- A redriven record drops the dead-letter headers and gets `oms-redrive-of` and, for a held tree,
  `oms-redrive-hold`. That header lets it pass the hold; no other sender may set it.
- Each redrive is audited: a `[redrive]` log line, a
  [command log row](../../domain/model/command-log.md#redrive-rows) and `oms.admin.redrive{kind,outcome}`.

What to do when the alert fires: [runbook](../../infrastructure/observability.md#oms-dead-letters).

## Metrics and alerts

| Metric | Counts |
|---|---|
| `oms.commands.consumed{type,outcome}` | commands by `applied`, `refused`, `held` or `failed` (per attempt); type `undecodable` for one that could not be read |
| `kafka.dead.letters{service,topic,side,exception}` | dead letters |
| `kafka.dead.letters.failed{service,topic}` | dead letters that could not be written |
| `oms.commands.held_keys` | order trees that wait for a redrive |
| `oms.outbox.pending`, `oms.outbox.stuck`, `oms.outbox.oldest.age` | the outbox |

The alerts are in `oms-core/grafana/provisioning/alerting/oms-rules.yml`: `oms-dead-letters`,
`oms-dead-letter-failures`, `oms-venue-fact-refused`, `oms-commands-failed`, `oms-commands-refused`,
`oms-kafka-consumer-lag`, `oms-streaming-not-reading`, `oms-outbox-stuck`, `oms-outbox-backlog-age` and
`oms-outbox-backlog-size`.

## Known gaps

- `kafka.dead.letters.failed` does not count a failed dead letter of the Spring listeners in oms-core and the
  simulator. The record is read again, but `oms-dead-letter-failures` does not fire.
- The dead letters of the simulator and the streaming service, and those of the event topics, have no
  redrive endpoint. An outbox message is redriven through its row.
- No alert watches `oms.commands.held_keys`. The dead letter that caused the hold does raise one.

## Tests

- oms-core: `CommandErrorPolicyIntegrationTest`, `CommandRetryBudgetIntegrationTest`,
  `CommandDeadLetterIntegrationTest`, `VenueFactRefusalIntegrationTest`, `HeldKeyIntegrationTest`,
  `OutboxDeadLetterIntegrationTest`, `DeadLetterTopicsIntegrationTest`.
- Simulator: `OrderListenerErrorPolicyIntegrationTest`, `CommandGatewayIntegrationTest`.
- Streaming service: `StreamErrorPolicyIntegrationTest`.

New tests in oms-core extend `AbstractKafkaPostgresIntegrationTest` (Testcontainers) which shortens the
window to `retry-for: PT3S`.
