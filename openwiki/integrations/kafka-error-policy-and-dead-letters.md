---
type: integration
title: Kafka Error Policy and Dead Letters
description: The single Kafka error policy shared by oms-core, the exchange simulator and the streaming service. Covers which failures are retried and for how long, how dead-letter topics are named and measured, how a dead letter holds its order tree, and how operators inspect and redrive.
tags: [kafka, error-handling, dead-letter, retry, operations, spec-0077]
sources:
  - id: openwiki-source-b79fbbd921df689b4bbdc82f
    resource: repo://docker-compose.yml
  - id: openwiki-source-2f9630bab913c33dd4bda7fb
    resource: repo://mission-control/src/server/config.ts
  - id: openwiki-source-f1635bed3da682a2783fadf6
    resource: repo://oms-contracts/src/main/openapi/oms-query-api.yml
  - id: openwiki-source-6880b887275ddfcf2001aa8f
    resource: repo://oms-core/src/main/java/org/omslab/core/admin/CommandRedriveService.java
  - id: openwiki-source-adf6ff2a84905f416ea8bfaf
    resource: repo://oms-core/src/main/java/org/omslab/core/admin/DeadLetterReader.java
  - id: openwiki-source-db535afa05b5135218d441e8
    resource: repo://oms-core/src/main/java/org/omslab/core/admin/OutboxRedriveService.java
  - id: openwiki-source-5a2c65a6d07670043a5bf67b
    resource: repo://oms-core/src/main/java/org/omslab/core/api/AdminController.java
  - id: openwiki-source-60b3bb8f037203184efb8c22
    resource: repo://oms-core/src/main/java/org/omslab/core/config/CommandBackOffs.java
  - id: openwiki-source-da9155150b360d9080bf9380
    resource: repo://oms-core/src/main/java/org/omslab/core/config/CommandListener.java
  - id: openwiki-source-a34b338238065f4668744aa6
    resource: repo://oms-core/src/main/java/org/omslab/core/config/KafkaConsumerConfig.java
  - id: openwiki-source-26d74e80c1556109b0093770
    resource: repo://oms-core/src/main/java/org/omslab/core/kafka/errors/DeadLetterSender.java
  - id: openwiki-source-0eec3d324bb3e2a68e116b8d
    resource: repo://oms-core/src/main/java/org/omslab/core/kafka/errors/ErrorPolicyConfig.java
  - id: openwiki-source-885445c340bae7408a9987f1
    resource: repo://oms-core/src/main/java/org/omslab/core/service/command/HeldKeys.java
  - id: openwiki-source-53384690e644cd1cda08edfa
    resource: repo://oms-core/src/main/java/org/omslab/core/service/command/RefusalPolicy.java
  - id: openwiki-source-7408f462a8a95729c3758d22
    resource: repo://oms-core/src/main/java/org/omslab/core/service/OutboxDeadLetterPublisher.java
  - id: openwiki-source-d39741f92723b09cca47f09a
    resource: repo://oms-core/src/main/resources/application.yml
  - id: openwiki-source-54c14dd8084d641f0557db65
    resource: repo://oms-exchange-simulator/README.md
  - id: openwiki-source-350c93f9314305377eb3440b
    resource: repo://oms-exchange-simulator/src/main/java/org/omslab/simulator/kafka/OrderMessageListener.java
  - id: openwiki-source-cde645e1b3ca03e65aab196c
    resource: repo://oms-exchange-simulator/src/main/resources/application.yml
  - id: openwiki-source-f6feb61c49358f4bad6984a3
    resource: repo://oms-kafka-errors/build.gradle
  - id: openwiki-source-0b6b0a5100b74c95a2b573d3
    resource: repo://oms-kafka-errors/README.md
  - id: openwiki-source-cd2597acf16d908ebd6075fe
    resource: repo://oms-kafka-errors/src/main/java/org/omslab/kafka/errors/DeadLetterMetrics.java
  - id: openwiki-source-0e774c49142b1e431f062eed
    resource: repo://oms-kafka-errors/src/main/java/org/omslab/kafka/errors/DeadLetters.java
  - id: openwiki-source-61d7910d7fc8b80c2ea9c548
    resource: repo://oms-kafka-errors/src/main/java/org/omslab/kafka/errors/DeadLetterTopicProvisioner.java
  - id: openwiki-source-1b4253d002a75689a354c030
    resource: repo://oms-kafka-errors/src/main/java/org/omslab/kafka/errors/ErrorClassifier.java
  - id: openwiki-source-2db16e796cbd21f44bded653
    resource: repo://oms-kafka-errors/src/main/java/org/omslab/kafka/errors/ErrorPolicyProperties.java
  - id: openwiki-source-d3064a2871777ec857833207
    resource: repo://oms-kafka-errors/src/test/java/org/omslab/kafka/errors/NoServiceCopiesTest.java
  - id: openwiki-source-41648b19a75724bf2893eecc
    resource: repo://oms-streaming-service/README.md
  - id: openwiki-source-ca8f95896fb509afa224e8d2
    resource: repo://oms-streaming-service/src/main/java/org/omslab/streaming/kafka/errors/RecordErrorPolicy.java
  - id: openwiki-source-b15618877503b8f612b512d3
    resource: repo://oms-streaming-service/src/main/resources/application.yml
generated: { by: "openwiki/0.11.0", at: "2026-12-30T17:27:07.520Z" }
verified:
  - by: openwiki/0.11.0
    at: 2026-12-30T17:27:07.520Z
---

# Kafka Error Policy and Dead Letters

Every Kafka consumer and producer in the OMS follows one error policy (SPEC-0077). A failure that
could succeed later is retried with exponential back-off until a time window has passed. A failure
that can never succeed goes to a dead-letter topic immediately. A record is never silently dropped.

## Topics, producers and consumers

oms-core creates its four topics at startup (`KafkaTopicsConfig`, SPEC-0048): `commands`,
`oms_orders`, `oms_executions` and `oms_order_executions`. Each consumer has its own dead-letter
topic next to the source.

```mermaid
flowchart LR
  sim["oms-exchange-simulator"]:::container
  core["oms-core"]:::container

  cmd(["commands"]):::topic
  ord(["oms_orders"]):::topic
  exe(["oms_executions"]):::topic
  oex(["oms_order_executions"]):::topic
  cmdDlt(["commands.oms-core.DLT"]):::topic

  sim -- "Kafka commands / *Cmd (Avro, CommandHeader)" --> cmd
  cmd -- "CommandListener" --> core
  core -. "retries exhausted / not retryable / refused venue fact / held" .-> cmdDlt
  cmdDlt -- "CommandRedriveService: original bytes" --> cmd
  core -- "OutboxRelay: OrderMessage" --> ord
  core -- "OutboxRelay: Execution" --> exe
  core -- "OutboxRelay: OrderExecution" --> oex

  classDef container fill:#438dd5,stroke:#2e6295,color:#fff
  classDef topic fill:#f5a623,stroke:#b87a14,color:#000
```

```mermaid
flowchart LR
  ord(["oms_orders"]):::topic
  exe(["oms_executions"]):::topic
  oex(["oms_order_executions"]):::topic
  sim["oms-exchange-simulator"]:::container
  str["oms-streaming-service"]:::container
  mc["mission-control"]:::container
  book["booking adapter"]:::planned
  core["oms-core OutboxRelay"]:::container

  simOrdDlt(["oms_orders.oms-exchange-simulator.DLT"]):::topic
  strOrdDlt(["oms_orders.oms-streaming-service.DLT"]):::topic
  strExeDlt(["oms_executions.oms-streaming-service.DLT"]):::topic
  outOrdDlt(["oms_orders.oms-core.DLT"]):::topic
  outExeDlt(["oms_executions.oms-core.DLT"]):::topic
  outOexDlt(["oms_order_executions.oms-core.DLT"]):::topic

  ord --"OrderMessage (MKT legs worked)" --> sim
  ord --"OrderMessage" --> str
  exe --"Execution" --> str
  ord --"OrderMessage" --> mc
  oex --"OrderExecution" --> mc
  oex -.-> book
  sim -."poison record" .-> simOrdDlt
  str -."poison record (orders)" .-> strOrdDlt
  str -."poison record (executions)" .-> strExeDlt
  core -."unpublishable row" .-> outOrdDlt
  core -."unpublishable row" .-> outExeDlt
  core -."unpublishable row" .-> outOexDlt

  classDef container fill:#438dd5,stroke:#2e6295,color:#fff
  classDef planned fill:#8a8a8a,stroke:#6b6b6b,color:#fff,stroke-dasharray:5 5
  classDef topic fill:#f5a623,stroke:#b87a14,color:#000
```

The first diagram is the command loop: the venue answers on `commands` and only oms-core consumes
it. The second shows who reads oms-core's output. `oms_order_executions` exists for booking, which
is not built yet; mission-control reads it today. The producer-side DLT is written by oms-core itself
when the outbox cannot publish a row (see below), so it sits next to the topic oms-core failed to
write, not next to a consumer.

## One library, wired per service

The policy lives once, in the module `oms-kafka-errors` (package `org.omslab.kafka.errors`,
SPEC-0107): `ErrorClassifier`, `ErrorPolicyProperties`, `DeadLetters`, `DeadLetterMetrics` and
`DeadLetterTopicProvisioner`. The services keep only their wiring:

| Service | Own classes |
|---|---|
| oms-core | `core.kafka.errors`: `ErrorPolicyConfig`, `DeadLetterSender` |
| oms-exchange-simulator | `simulator.kafka.errors` and its listener configuration |
| oms-streaming-service | `streaming.kafka.errors`: `RecordErrorPolicy` (Reactor Kafka variant), `StreamingDeadLetterPublisher` |

`oms-kafka-errors` is a plain Java library with no Spring Boot auto-configuration and nothing to
run. A service includes it as a composite build and declares it as a dependency, so the service
still builds on its own. oms-core's wiring is the reference: `ErrorPolicyConfig` enables
`ErrorPolicyProperties` and exposes the shared `DeadLetters` and `DeadLetterMetrics` beans;
`DeadLetterSender` is the outbox's own interface so a producer-side dead letter still reaches Kafka
through one component only (policy P-06). The library has no Spring Kafka at runtime, because the
streaming service has none. Never copy its classes into a service: `NoServiceCopiesTest` scans the
sibling modules and fails on a copy. `ErrorClassifierTest` pins the classification table.

### In the compose stack

The same `kafka.error-policy` block, with the same keys and defaults, appears in each service's
`application.yml`; only `service-name` changes (`oms-core`, `oms-exchange-simulator`,
`oms-streaming-service`). In `docker-compose.yml` the three services talk to one broker and one
schema registry — `oms-core`, `exchange-simulator` and `streaming-service` all set
`KAFKA_BROKERS: broker:29092` and a `REGISTRY_URL`/`SCHEMA_REGISTRY_URL` of
`http://schema-registry:8081` — so the one policy runs against the one cluster the stack brings up.

## Configuration

oms-core configures the policy under `kafka.error-policy` in `application.yml`:

| Property | Default | Meaning |
|---|---|---|
| `service-name` | `oms-core` | Middle part of the dead-letter topic name |
| `retry-for` (`KAFKA_RETRY_FOR`) | `PT2M` | Retry window for a retryable failure |
| `initial-interval` (`KAFKA_RETRY_INITIAL`) | `PT0.5S` | First back-off |
| `max-interval` (`KAFKA_RETRY_MAX`) | `PT30S` | Back-off cap |
| `multiplier` | `2.0` | Exponential growth |

`ErrorPolicyProperties.windowBackOff()` turns these into an `ExponentialBackOff` whose max elapsed
time is `retry-for`. For producers, `producerTimeouts()` sets `delivery.timeout.ms` to the window. It
shortens `request.timeout.ms` when the window is short, because Kafka requires
`delivery.timeout.ms >= linger.ms + request.timeout.ms`. Retries are unlimited inside that window.

## Classification: retry or dead-letter now

`ErrorClassifier.isRetryable` walks up to 32 levels of the cause chain. A failure is **not
retryable** if any cause in the chain is one of these:

- **Bad data.** Spring Kafka `DeserializationException`, Kafka `SerializationException`,
  `RecordTooLargeException`, `InvalidTopicException`, message-conversion errors, or an
  `AvroRuntimeException`. The exception is when the error was itself caused by an `IOException`:
  that means the schema registry is unreachable, so it is retryable.
- **A value the database refuses for its form.** A data exception (SQLState class `22`), such as a
  value that is too long or out of range (SPEC-0150).
- **Programming errors.** `NullPointerException`, `ClassCastException`,
  `IllegalArgumentException`, index errors and `UnsupportedOperationException`.
- **Permission errors.** Kafka `AuthorizationException`, `SecurityException`, a denied file,
  PostgreSQL SQLState `42501` (insufficient privilege), and Spring Security access-denied errors.

Everything else is retryable: timeouts, I/O, an unavailable broker or database. That includes
`IllegalStateException`, which is too broad to mean a bug, because transaction and JDBC failures use
it.

## oms-core command consumer

`KafkaConsumerConfig.commandErrorHandler` is a `DefaultErrorHandler` with a
`DeadLetterPublishingRecoverer`. It picks a back-off per failure, in this order:

1. **Concurrency failure** (`ConcurrencyFailureException` anywhere in the chain: a lost race for an
   order's next version, a lock timeout or a deadlock). It retries with exponential back-off capped
   at `kafka.consumer.concurrency-max-interval-ms` (5 s), with **no limit on attempts**, and is never
   dead-lettered. The competing command eventually commits, so this cannot be a poison message. From
   attempt `concurrency-error-after-attempts` (120, about 10 minutes at 5 s) it logs at ERROR instead
   of WARN. See `CommandBackOffs`.
2. **Refused venue fact, held command, or not retryable.** No retry: dead-lettered at once. The
   first two are explained below.
3. **Otherwise** the window back-off, then dead-lettered.

Commands are consumed as raw bytes and decoded by `CommandDecoder`. The dead letter is therefore the
record exactly as it arrived, schema id included. A dedicated `KafkaTemplate<String, byte[]>` writes
it, kept apart from the Avro template the outbox uses so the value is not re-encoded. The listener
container runs one consumer per partition of the command topic. The key is the order the command
addresses, so per-order ordering still holds. See
[Command Intake and Dispatch](../oms-core/command-processing.md).

### Refused facts of the venue

A business refusal is normally the answer: it is logged and acknowledged. That is wrong for a command
that reports something the venue did, such as a fill or a cancel. It happened whether or not the OMS
can apply it, and acknowledging it would lose it. Each command type therefore has a `RefusalPolicy`
(SPEC-0135): `FINAL` for requests, `KEPT` for venue facts. For a refused `KEPT` command the listener
throws `VenueFactRefusedException`, and the record goes to `commands.oms-core.DLT` with its reason.
A repeat of something already applied is acknowledged whatever the type.

### A dead letter holds its order tree

Without protection, a later command could be applied before a dead-lettered earlier one. `HeldKeys`
prevents that (SPEC-0149). Before a record is sent to the DLT, a row in `held_command_keys` stores its
position, its key and the root of the order tree that the key names. While the tree has a row:

- another Kafka command for the tree is dead-lettered too, with the header `dlt-held-behind`;
- a REST command gets `409` with type `urn:oms:error:key-held`;
- the expiry and end-of-day jobs skip the order.

The hold ends when the redriven command has been handled: applied, or refused for good. The gauge
`oms.commands.held_keys` counts held trees and is reported by the scheduler leader.

## Producer side: the outbox

oms-core's outbox relay is a producer. When an outbox message cannot be published,
`OutboxDeadLetterPublisher` writes it to `<topic>.oms-core.DLT` itself. The value is the Avro record
serialized under the source topic's subject. If that serialization is impossible, the value is a JSON
rendering of the row with `content-type: application/json`. The relay dead-letters a message when the
failure is not retryable, when the window has passed, or after `kafka.outbox.max-attempts` (50).
Broker outages cost no attempt. See
[Transactional Outbox and Kafka Publishing](../oms-core/outbox-and-kafka-publishing.md).

## Streaming service variant

The streaming service consumes with Reactor Kafka, so it has no `DefaultErrorHandler`. Instead,
`RecordErrorPolicy.process` wraps each record's handler in a `retryWhen`. A failure is retried with
`backOffBefore(n)` until it is not retryable or `retry-for` has elapsed since the first failure; then
the record goes to `StreamingDeadLetterPublisher`. The offset is acknowledged only after the record
was handled or dead-lettered. If the dead letter itself fails, the error propagates and the receiver
resumes from the last committed offset.

## Dead-letter topics

`DeadLetters.topicFor(source)` returns `<source topic>.<service-name>.DLT`, for example
`commands.oms-core.DLT` or `oms_orders.oms-exchange-simulator.DLT`. Putting the service in the name
keeps apart the dead letters of two services that consume the same topic.

Each dead letter carries:

- Spring Kafka's `kafka_dlt-*` headers: exception class, message, root-cause class, original topic
  and timestamp, and a stack trace. The stack trace is limited to 20 frames per throwable and 8 KiB
  in total. For producer failures these headers are written by hand.
- `dlt-source`: `consumer` or `producer`.
- `dlt-service`: the service name.

`DeadLetterTopicProvisioner` creates each service's DLTs at startup, so they exist and show up on the
dead-letter screen before the first failure. A DLT gets its source topic's partition count, because
the consumer recoverer writes to the same partition number. An existing DLT with fewer partitions is
grown. If a source topic does not exist yet (on a fresh stack, oms-core creates its topics after its
migrations), the provisioner waits briefly and then retries in the background. It never fails
startup.

## Metrics

`DeadLetterMetrics` registers two counters:

- `kafka.dead.letters`, tagged `service`, `topic` (source), `side` (consumer/producer) and
  `exception` (root-cause simple name).
- `kafka.dead.letters.failed`, for dead letters that could not be written.

See [Observability](../operations/observability.md).

## Operator API

All operator endpoints need the role `oms-ops` (SPEC-0098). `AdminController` implements the
read-only Admin tag of `oms-query-api.yml` under `/api/query` (SPEC-0075):

| Endpoint | Returns |
|---|---|
| `GET /api/query/admin/outbox/summary` | Outbox counts by state |
| `GET /api/query/admin/outbox/messages?state=&page=&size=` | Paged waiting outbox messages (default size 50) |
| `GET /api/query/admin/outbox/messages/{id}` | One message, or 404 if it has already been published |
| `GET /api/query/admin/dead-letters` | Every topic ending in `.DLT`, with record counts |
| `GET /api/query/admin/dead-letters/{topic}/records?limit=` | The latest records of one DLT (default 50) |

`DeadLetterReader` reads without side effects. It assigns a short-lived consumer to the partitions,
with **no consumer group**, seeks back from the end offsets and then closes the consumer. It commits
no offsets and joins no group. It decodes values as Avro through the schema registry, falling back to
text and then hex. Every Kafka call has a deadline. An unreachable broker answers 503 through
`DeadLetterUnavailableException`, a non-DLT topic name answers 400, and an unknown id answers 404.
All errors come back as problem details. The UI's dead-letter monitor uses these endpoints.

## Redriving

Once the cause is fixed, an operator redrives from the UI's Admin views or through two endpoints of
the command API (SPEC-0099):

| Endpoint | Effect |
|---|---|
| `POST /api/command/admin/dead-letters/{topic}/records/{partition}/{offset}/redrive` | `CommandRedriveService` writes the command back to `commands` with its original key, value and headers, plus `oms-redrive-of` |
| `POST /api/command/admin/outbox/messages/{id}/redrive` | `OutboxRedriveService` un-parks an outbox row; the relay then publishes it and the rows held behind it, in order |

- **Only command dead letters.** Records of `commands.oms-core.DLT` can be redriven, no other DLT.
- **In order.** When a tree has several dead letters, the earliest must be redriven and handled
  first. Otherwise the call is refused and names the record to redrive.
- **Safe to repeat.** The write is synchronous. If its acknowledgement is lost the answer is `503`,
  and a retry is safe because a duplicate `commandId` is refused.
- **Direct write.** This is the one approved exception to the rule that Kafka is reached only through
  the outbox (policy P-06).

`RedriveAudit` logs every call, counts it in `oms.admin.redrive{kind,outcome}` and writes a `REDRIVE`
row to the command log (SPEC-0146).
