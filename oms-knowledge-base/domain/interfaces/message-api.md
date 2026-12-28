---
aliases: [interfaces/kafka-topics, interfaces/avro-messages]
type: Interface
title: "Message API"
description: "The asynchronous interface of the OMS: the Kafka topics it consumes and publishes, and the catalogue of Avro schemas on them, with keys, ordering, registration and evolution rules."
tags: [kafka, topics, events, avro, schemas, contracts]
status: draft
updated: "2026-12-28T11:47:37Z"
covers: ["kafka:oms_orders", "kafka:oms_executions", "kafka:oms_order_executions", "kafka:commands", "avro:CommandHeader", "avro:CommandResult", "avro:CommandStatus", "avro:OrderCreateCmd", "avro:OrderAcceptCmd", "avro:OrderRejectCmd", "avro:OrderCancelCmd", "avro:OrderCancelRequestCmd", "avro:OrderCancelRejectCmd", "avro:OrderExpireCmd", "avro:OrderCloseCmd", "avro:OrderPlaceCmd", "avro:OrderReplaceRequestCmd", "avro:OrderReplaceCmd", "avro:ExecutionCreateCmd", "avro:ExecutionBustCmd", "avro:ExecutionWhackCmd", "avro:ExecutionCorrectCmd", "avro:QuoteCreateCmd", "avro:QuoteRequestCreateCmd", "avro:Order", "avro:OrderMessage", "avro:OrderNotice", "avro:NoticeSeverity", "avro:Execution", "avro:OrderExecution", "avro:Quote", "avro:QuoteRequest", "avro:State", "avro:CancelState", "avro:Side", "avro:OrdType", "avro:TimeInForce", "avro:PriceType", "avro:ExecInst", "avro:HandlInst", "avro:PositionEffect", "avro:SecurityIDSource"]
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-14T10:00:00Z" }
sources:
  - resource: "repo:oms-core/src/main/resources/application.yml"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/CommandListener.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/KafkaConsumerConfig.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/CommandDecoder.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OutboxRelay.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderEventAppender.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/MessagePublisher.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/CommandListenerKafkaIntegrationTest.java"
  - resource: "repo:oms-contracts/src/main/avro/CommandHeader.avsc"
  - resource: "repo:oms-contracts/src/main/avro/OrderMessage.avsc"
  - resource: "repo:oms-contracts/src/main/avro/OrderNotice.avsc"
  - resource: "repo:oms-contracts/src/main/avro/NoticeSeverity.avsc"
  - resource: "repo:oms-contracts/src/registry/java/org/omslab/common/contracts/registry/SchemaRegistrar.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/mapper/AvroMessageMapperTest.java"
---
# Message API

The OMS's message interface: commands come in on the `commands` topic, and every change to an order
or execution goes out on the event topics, all as Avro records from `oms-contracts`. The synchronous
interfaces are the [Command API](command-api.md), the [Query API](query-api.md) and the
[REST read API](rest-read-api.md).

## Topics

Topic names are configured in oms-core `application.yml` (`kafka.*-topic`, overridable by
environment variables). Messages are Avro, registered in the Schema Registry by oms-contracts'
`registerSchemas`; the services run with `auto.register.schemas=false`, except in the docker-compose
setup ([Avro Messages](#subjects-and-registration)).

| Topic | Subject strategy | Subjects |
|---|---|---|
| `commands` | `TopicRecordNameStrategy` | one per command record, e.g. `commands-org.omslab.common.model.msg.OrderAcceptCmd` |
| `oms_orders`, `oms_executions`, `oms_order_executions` | `TopicNameStrategy` | `<topic>-value` |

| Topic (default) | Direction | Key | Content | Consumers / producers |
|---|---|---|---|---|
| `commands` (`COMMAND_TOPIC`) | in | the producer's `orderId` | each command as its own record, starting with a `CommandHeader`; subject `commands-<record full name>` | `CommandListener`; produced by the exchange simulator and other clients |
| `oms_orders` (`ORDER_TOPIC`) | out | `rootOrderId` | `OrderMessage`, the order after each change; `eventId` is the order's event-log version | streaming service, exchange simulator |
| `oms_executions` (`EXECUTION_TOPIC`) | out | `rootOrderId` | `Execution`, the fill as the venue reported it, with its instrument, `rootOrderId` and `orderVersion`; also a bust or whack (ExecType H), and for a correction the execution corrected (G, `execRefId` = itself) and the correcting execution (G, `execRefId` = the corrected one) (SPEC-0030) | streaming service (since SPEC-0071) |
| `oms_order_executions` (`ORDER_EXECUTION_TOPIC`) | out | `rootOrderId` | `OrderExecution`: one fill with the order as of that fill, `orderVersion` and `tradeDate`; busts, whacks (H) and corrections (G) likewise (SPEC-0030) | booking (planned); no longer the streaming service (SPEC-0071) |

- Outbound messages are published only by the [outbox relay](../../capabilities/event-publication.md),
  in commit order. The outbox `aggregateId` is the record key: the order's `rootOrderId`, or its
  own `orderId` when it has none (every order today, until order trees exist). Every record of one
  order tree therefore lands on one partition of each topic and is consumed in commit order
  (since SPEC-0019; `OrderExecutionPublicationIntegrationTest` proves it on a 3-partition topic).
- There is no ordering **across** topics: a fill on `oms_executions` can reach a consumer before
  the order message of the same change. A consumer that needs both reads `oms_order_executions`,
  where each record is self-contained, and deduplicates on `(orderId, execId, orderVersion)`: the relay
  publishes at least once.
- **A late order message is ignored** (SPEC-0149): for an order, a consumer ignores a message whose
  `eventId` is at or below the last one it applied. A repeat or a redriven dead letter can arrive behind
  newer messages ([Kafka Messaging](../../architecture/patterns/kafka-messaging.md#messages)).
- Records published to `oms_executions` before SPEC-0018 were keyed by `execId`; they stay on the
  partitions they were written to. No consumer reads the key (the streaming service takes `orderId`
  from the payload).
- A command that keeps failing is retried with exponential back-off and then sent to
  `<topic>.<service>.DLT`; refused commands are acknowledged, not retried, except a
  refused fact of the venue, which is sent there at once (SPEC-0135). Later commands of its order tree
  follow it there until it has been redriven (SPEC-0149)
  ([NFR-005](../../capabilities/non-functional-requirements/NFR-005-dead-letter-failed-commands.md)). A record
  that cannot be decoded, or a command type oms-core has no handler for, goes to `commands.oms-core.DLT`
  without retries. oms-core reads command values as bytes and decodes them itself, so every dead
  letter is the record exactly as it arrived, schema id included, and can be replayed as is
  (SPEC-0025). Each command is counted in `oms.commands.consumed` by record `type` and `outcome`
  (`applied`, `refused`, `held`, `failed`, per attempt; type `undecodable` when it could not be read).

### Partitions and consumers (SPEC-0048)

- **oms-core declares the four topics at startup.** `KafkaTopicProvisioner` creates any that are
  missing with `kafka.topics.partitions` (default 6) and `kafka.topics.replication-factor`
  (default 1).
- **An existing topic is never resized.** Adding partitions moves keys to other partitions, and
  records of one order already on the topic could then be consumed out of order with new ones. A
  topic with fewer partitions than configured is left as it is and logged as a warning. To resize:
  drain the topic, resize it, restart.
- **Listener concurrency** equals the command topic's actual partition count. This is safe for
  per-order ordering: a command's key is the order it addresses, so one order's commands share a
  partition and hence a consumer. Across instances and paths, the order's row lock serialises the
  same order.
- **Conflicts are retried, not dead-lettered.** A command that fails with a concurrency failure
  (a lost race for the order's version, a lock timeout, a deadlock) is retried with back-off capped
  at `kafka.consumer.concurrency-max-interval-ms` (5 s) for as long as it takes. It never uses the
  retry budget that sends other failures to `<topic>.<service>.DLT`. Each attempt is one WARN line of the dispatcher, and the retry
  listener logs an ERROR from `kafka.consumer.concurrency-error-after-attempts` (120, about 10 minutes).

## Avro messages

All schemas live in `oms-contracts/src/main/avro/` (namespace `org.omslab.common.model.msg`) and
are compiled into the shared contracts jar. They evolve backward-compatibly (policy P-04).

### Commands

Each command is its own record on the `commands` topic, with no envelope (SPEC-0025). The record
name is the command type, and the first field of every command is `header`, a `CommandHeader`:

| Field | Type | Meaning |
|---|---|---|
| `commandId` | string | Identity of the command, unique per order. Stored in `order_events.command_id` for every command; a lifecycle command or fill whose id was already applied is refused as a duplicate |
| `correlationId` | optional string | The root order the command belongs to |
| `causationId` | optional string | The event that caused it, as `orderId:eventId` |
| `sentAt` | `timestamp-micros` | When the producer sent it |
| `producer` | string | Service name, for diagnosis |
| `version` | string, default `1.0.0` | Command API version |
| `expectedVersion` | optional long, default null | The order version the sender acted on (0 for a create). If set and the order is at another version, the command is refused, not retried (SPEC-0050). Null: no check |

oms-core copies the header onto the command model's base fields (`CommandHeaderMapper`), so the
stored command of every event carries it, and logs each command's `commandId` and `correlationId`
on every line of its processing.

No string of a command may be longer than the command API allows: 255 characters (SPEC-0150). Avro
cannot state it, so oms-core checks it and refuses a longer one
([Command API](command-api.md)). The header's `producer` is only diagnostic: a longer one is cut.
So is the free `text` of a lifecycle command, which never refuses the command.

A producer must keep `commandId` unique per order. Two points follow from storing it for
every command:
- A lifecycle command or fill sent again under the same id is refused as a duplicate, and its record is
  acknowledged, not dead-lettered.
- A lifecycle command or fill reusing the id of another command already applied to the same order is
  refused in the same way, and so is lost.

| Schema | Fields after `header` | Handled | Capability |
|---|---|---|---|
| OrderCreateCmd | `order` | yes | [Order Capture](../../capabilities/order-capture.md) |
| OrderAcceptCmd | `orderId` | yes | [Order Acceptance](../../capabilities/order-acceptance.md) |
| OrderCancelRequestCmd | `orderId` | yes | [Order Cancellation](../../capabilities/order-cancellation.md) |
| OrderCancelCmd, OrderCancelRejectCmd | `orderId`, optional `text` | yes | [Order Cancellation](../../capabilities/order-cancellation.md) |
| OrderExpireCmd, OrderCloseCmd | `orderId`, optional `text` | yes | [Order Expiry and Close](../../capabilities/order-expiry-and-close.md) |
| OrderRejectCmd | `orderId`, optional `text` | yes | [Order Rejection](../../capabilities/order-rejection.md) |
| OrderPlaceCmd (SPEC-0022) | `orderId` (the client order), `orderQty`, optional `ordType`, `price`, `timeInForce`, `exDestination` | yes | [Order Capture](../../capabilities/order-capture.md#client-orders-and-market-orders) |
| OrderReplaceRequestCmd (SPEC-0023) | `orderId`, optional `orderQty`, `price` | yes | [Order Replace](../../capabilities/order-replace.md) |
| OrderReplaceCmd (SPEC-0023) | `orderId`, optional `text` | yes | [Order Replace](../../capabilities/order-replace.md) |
| ExecutionCreateCmd | `execution` | yes | [Execution Processing](../../capabilities/execution-processing.md) |
| ExecutionBustCmd, ExecutionWhackCmd | `executionId` (the `execId`), optional `orderId` (required by oms-core, SPEC-0030) | yes | [Execution Processing](../../capabilities/execution-processing.md) |
| ExecutionCorrectCmd (SPEC-0030) | `orderId`, `execRefId`, `execId`, `lastQty`, `lastPx`, optional `transactTime` | yes | [Execution Processing](../../capabilities/execution-processing.md) |
| QuoteCreateCmd, QuoteRequestCreateCmd | `quote` / `quoteRequest` | **no** | [Quotes](../../capabilities/quotes.md) |

The payload fields are required. A command oms-core does not handle, or a record it cannot decode,
goes to `commands.oms-core.DLT` with its original bytes ([Kafka Topics](message-api.md)).

### Results

- `CommandResult` (`id`, `status`, `message`) with `CommandStatus` OK / FAILED: the API response.

### Subjects and registration

Producers of commands use `TopicRecordNameStrategy`: each command record has its own Schema
Registry subject, `commands-<record full name>`, for example
`commands-org.omslab.common.model.msg.OrderAcceptCmd`. Adding a command type adds a subject and
changes no existing one. The event topics keep `TopicNameStrategy` (`oms_orders-value`,
`oms_executions-value`, `oms_order_executions-value`).

The services run with `auto.register.schemas=false`: schemas are registered from oms-contracts,
not by whichever service sends first.

```bash
cd oms-contracts && ./gradlew registerSchemas -PregistryUrl=http://<registry>:8081
```

`registerSchemas` checks every command subject and the three event subjects for compatibility
with the registry, and registers them only if all pass; an incompatible subject fails the run, by
name, and nothing is registered. It registers the generated classes' schemas, which are exactly
what the serializers look up. The check compares only the short record names, so it does not notice a new
namespace, although consumers find their class by the full name (SPEC-0180). Local runs need no
registration step:
- the docker-compose setup sets `KAFKA_AUTO_REGISTER_SCHEMAS=true` for oms-core and the exchange
  simulator;
- `oms-core/.env` sets it for a host-native `bootRun`;
- the simulator's README shows it for a standalone run.

Without the variable, a service writing to a fresh registry fails with "subject not found": the
outbox stops publishing and the simulator cannot send.

`CommandCompatibilityTest` checks each command record against its own baseline in
`compat/commands/`, the first release of the bare records.

### Entities and messages

- `Order`, `Execution`: the domain records ([Order](../model/order.md), [Execution](../model/execution.md)).
- `OrderMessage`: the order as published on `oms_orders`, including state, cancel state and quantities.
  Since SPEC-0022 also `leg` (CLI or MKT), `placeQty` (a client order's placed quantity) and `avgPx`
  (the order's fill-weighted average price; a client order's over its market orders' fills), all
  optional with a `null` default. Since SPEC-0023 also `pendingOrderQty` and `pendingPrice`, the
  values a pending replace (cancelState PMOD) asks for, optional with a `null` default; the venue reads
  a change into PMOD as a replace request. A client order and its market orders are all published, keyed by
  the client order's id (the tree's root), so they arrive in commit order on one partition. The
  exchange simulator works only messages with `leg` MKT. Since SPEC-0094 also `notices`: what the
  OMS recorded about the order (expiry, refusals), oldest first, at most 50, as a list of
  `OrderNotice` (`type`, a free code such as `EXPIRY` or `VENUE_REJECT`; `severity`, a
  `NoticeSeverity` of `INFO`, `WARNING` or `ERROR`; `text`; `time`). Optional with a `null` default:
  empty when there is nothing, null from producers before SPEC-0094
  ([Order](../model/order.md#notices-spec-0094)).
- `Order` (inside `OrderCreateCmd`) gains an optional `leg` (SPEC-0022).
- `Execution` as published on `oms_executions` also carries `rootOrderId` (the record key) and
  `orderVersion` (the event-log version the fill produced), both optional (SPEC-0019), and the
  order's `account` as of the fill, optional (SPEC-0105): the streaming service filters live fills
  by it. Records written before SPEC-0105 have none.
- `Execution` and `OrderExecution` carry an optional `execRefId` (FIX ExecRefID 19, SPEC-0030). On a bust
  or whack (ExecType H) it names the execution taken off, which is also the record's `execId`; on a
  correction (G) two records are published on `oms_executions`: the execution corrected, naming itself,
  and the correcting execution, naming the corrected one (on `oms_order_executions` only the correcting
  one). The rule: `execRefId` equal to the record's own `execId` marks an execution taken off (H busted,
  G corrected); `execRefId` naming another execution marks the correcting execution, which counts. A
  consumer that keys on `(orderId, execId)` sees a bust or correction as an update of the fill's row.
- `Execution` carries an optional `stored` (SPEC-0170) on the record of an execution **taken off**: the `execType`,
  `cumQty`, `leavesQty` and `avgPx` its row in the `executions` table keeps, because the record itself shows ExecType
  H or G and the order's quantities after the change. A value the row does not have is null. Every other record, and one
  written before SPEC-0170, has no `stored`. The streaming service filters by it.
- `OrderExecution`: one fill with the order as of that fill, published on `oms_order_executions`
  (SPEC-0019). The fill (`execId`, `lastQty`, `lastPx`, `execType`, `lastCapacity`, `lastMkt`,
  `transactTime`); the order's identity (`orderId`, `rootOrderId`, `parentOrderId`, `leg`,
  `clOrdId`, `sessionId`, `account`) and economics (`side`, `symbol`, `securityId`, `ordType`,
  `price`, `orderQty`, `settlCurrency`, `exDestination`); the resulting position (`cumQty`,
  `leavesQty`, `avgPx`, `state`); `orderVersion`, equal to the `eventId` of the `OrderMessage` of
  the same change; and `tradeDate`, the UTC date of `transactTime` (of the fill's processing time
  when it has none). `avgPx` is the order's volume-weighted average price after the fill (SPEC-0041;
  also on `Execution`), null for fills stored before then. Every field is optional with a `null` default. Consumers deduplicate on
  `(orderId, execId, orderVersion)`.
- `Quote`, `QuoteRequest`: schema-only ([Quote and Quote Request](../model/quote-and-quote-request.md)).

### Enumerations

`State`, `CancelState` ([Order State](../model/order-state.md)), `Side`, `OrdType`,
`TimeInForce`, `PriceType`, `ExecInst`, `HandlInst`, `PositionEffect`, `SecurityIDSource` —
FIX value sets used by `Order`.

### Order sequence

Every outbound record carries the order's transaction sequence: `eventId` on `OrderMessage`, and
`orderVersion` on `Execution` and `OrderExecution`. It is the `order_events.version` of the change
the record publishes, and the order's `txNr` after that change (SPEC-0027). What a consumer can rely
on (SPEC-0088, tested in `PublishedEventSequenceIntegrationTest`):

- **Per order, starts at 1 and rises by exactly 1 per change.** Creation is 1. The topics are keyed
  by `rootOrderId`, so one order's records arrive in that order on one partition.
- **One number per change.** The `OrderMessage` of a fill or bust has the same `eventId` as the
  `orderVersion` on its `Execution` and `OrderExecution` records.
- **No gaps from refusals or races.** A refused command (illegal transition, stale
  `expectedVersion`) or a writer that lost a race for the order appends no event and stages nothing,
  so it uses up no number. Two concurrent fills get consecutive numbers.
- **Repeats are only redeliveries.** The relay can publish a record twice after a failure. Such a
  record is identical, so deduplicating on `(orderId, eventId)` (or
  `(orderId, execId, orderVersion)`) is safe.

Executions have no sequence of their own: a fill, bust or correction is a change of the order and
is identified by `orderVersion`. The query API returns the same number as `eventVersion` (and
`txNr`).

### Precision and versions

Every price and quantity in every record (`Order`, `OrderMessage`, `Execution`,
`OrderExecution`, `Quote`, `QuoteRequest`) is `decimal(18,8)`: 10 integer and 8 decimal digits,
the same precision as the database columns (`NUMERIC(18,8)`) and the OpenAPI contracts (SPEC-0039).
No `double` is used. The Avro serializer refuses a more precise value, so it cannot be sent; a value
with fewer decimals is rescaled without loss. `DecimalPrecisionContractTest` (oms-contracts) pins
the rule; the compatibility baselines in `compat/` are the version released with SPEC-0039.

The SPEC-0039 schemas are a breaking change against the earlier ones (`double` and scale 2/4).
`Order`, `Quote` and `QuoteRequest` changed type (`double` to bytes), so old records fail to
resolve. `OrderMessage`, `Execution` and `OrderExecution` changed only the decimal scale: Avro
schema resolution and the Schema Registry's compatibility check ignore logical types, so an old
record is read without error but with the wrong scale (off by 10^4 or 10^6). That is why the topics
must be drained first. For the same reason, a producer must use the shared schemas: one that
registered its own decimal scale would pass the registry and be misread. Deploying such a change:

1. Stop the command producers (exchange simulator, clients) and wait until oms-core has consumed
   `commands`, the outbox is empty (`select count(*) from outbox`), and the streaming service and
   other consumers have caught up on `oms_orders`, `oms_executions`, `oms_order_executions`.
2. For each affected subject, set the Schema Registry compatibility to `NONE`:
   `curl -X PUT -H 'Content-Type: application/vnd.schemaregistry.v1+json' -d '{"compatibility":"NONE"}' http://localhost:8081/config/<topic>-value`.
3. Deploy oms-core, oms-streaming-service and oms-exchange-simulator together.
4. Set the compatibility back to `BACKWARD` once the new versions are registered.

### Cutting over to bare command records

The removal of the command envelope, a union of every command record (SPEC-0025), is breaking on `commands`: oms-core
cannot read an envelope any more, and the simulator writes only bare records. It can share the
drain above when both changes ship together.

1. Run `registerSchemas` against the registry.
2. Stop the exchange simulator (the only producer of commands) and wait until the `commands`
   consumer lag of oms-core is zero.
3. Deploy oms-core, then the simulator.
4. Once the topic's retention has passed, soft-delete the old `commands-value` subject.

An envelope left on the topic is not lost: oms-core cannot decode it and dead-letters it with its
original bytes.
