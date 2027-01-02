---
aliases: [interfaces/kafka-topics, interfaces/avro-messages, domain/model/order-execution-projection]
type: Interface
title: "Message API"
description: "The Kafka topics the OMS consumes and publishes and the Avro schemas on them: keys, ordering, command header, order and execution messages, sequence numbers, decimal precision, subjects and registration."
tags: [kafka, topics, events, avro, schemas, contracts]
status: stable
updated: "2027-01-02T08:23:28Z"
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
  - resource: "repo:oms-core/src/main/java/org/omslab/core/mapper/OrderExecutionMessageMapper.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderExecutionPublicationIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/CommandListenerKafkaIntegrationTest.java"
  - resource: "repo:oms-contracts/src/main/avro/CommandHeader.avsc"
  - resource: "repo:oms-contracts/src/main/avro/OrderMessage.avsc"
  - resource: "repo:oms-contracts/src/main/avro/OrderNotice.avsc"
  - resource: "repo:oms-contracts/src/main/avro/NoticeSeverity.avsc"
  - resource: "repo:oms-contracts/src/registry/java/org/omslab/common/contracts/registry/SchemaRegistrar.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/mapper/AvroMessageMapperTest.java"
relations:
  specifies:
    - /capabilities/event-publication.md
    - /capabilities/order-capture.md
    - /capabilities/client-order-working.md
    - /capabilities/order-acceptance.md
    - /capabilities/order-rejection.md
    - /capabilities/order-cancellation.md
    - /capabilities/order-replace.md
    - /capabilities/order-expiry-and-close.md
    - /capabilities/execution-processing.md
  decidedBy: [ADR-001, ADR-005, ADR-009]
---
# Message API

The OMS's message interface: commands come in on the `commands` topic, and every change to an order
or execution goes out on the event topics, all as Avro records from `oms-contracts`. The synchronous
interfaces are the [Command API](command-api.md), the [Query API](query-api.md) and the
[REST read API](rest-read-api.md).

## Topics

The topic names are settings of oms-core (`kafka.*-topic` in `application.yml`), each with an environment
variable.

| Topic | Direction | Key | Content | Read by |
|---|---|---|---|---|
| `commands` (`COMMAND_TOPIC`) | in | the order the command addresses | one record per command, starting with a `CommandHeader` | oms-core |
| `oms_orders` (`ORDER_TOPIC`) | out | `rootOrderId` | `OrderMessage`: the order after each change | streaming service, exchange simulator |
| `oms_executions` (`EXECUTION_TOPIC`) | out | `rootOrderId` | `Execution`: a fill as the venue reported it; also busts, whacks and corrections | streaming service |
| `oms_order_executions` (`ORDER_EXECUTION_TOPIC`) | out | `rootOrderId` | `OrderExecution`: one fill with the order as of that fill; also busts, whacks and corrections | nobody yet; meant for [booking](../../capabilities/booking-integration.md) |

Commands are produced by the exchange simulator and by an operator's
[redrive](../../architecture/patterns/kafka-messaging.md#redrive-of-dead-letters). Event topics are written
only by the [outbox relay](../../capabilities/event-publication.md). Partitions, consumer groups, retries and
dead-letter topics are on [Kafka Messaging](../../architecture/patterns/kafka-messaging.md).

### Keys and ordering

- **One order tree, one partition.** The key of an event is the id of the tree's root. A client order and its
  market orders share it, so their records arrive in commit order on each topic.
- **No order across topics.** A fill on `oms_executions` can arrive before the order message of the same
  change. A consumer that needs both reads `oms_order_executions`, where each record is complete.
- **Repeats and late messages happen.** What a consumer must do:
  [Idempotence](../../architecture/concepts/idempotence.md#what-a-kafka-consumer-must-do).

## Avro messages

All schemas live in `oms-contracts/src/main/avro/` (namespace `org.omslab.common.model.msg`) and
are compiled into the shared contracts jar. They evolve backward-compatibly (policy P-04).

### Commands

Each command is its own record on the `commands` topic, with no envelope (SPEC-0025). The record
name is the command type, and the first field of every command is `header`, a `CommandHeader`:

| Field | Type | Meaning |
|---|---|---|
| `commandId` | string | Identity of the command, stored in `order_events.command_id`. A command whose id the order already has is refused: as a duplicate, or as a [conflict](../../architecture/concepts/idempotence.md#same-id-other-content) when its content differs |
| `correlationId` | optional string | The root order the command belongs to |
| `causationId` | optional string | The `eventId` of the order event that caused it, as text |
| `sentAt` | `timestamp-micros` | When the producer sent it |
| `producer` | string | Service name, for diagnosis |
| `apiVersion` | string, default `1.0.0` | Command API version |
| `expectedOrderVersion` | optional long, default null | The order version the sender acted on (0 for a create). If set and the order is at another version, the command is refused, not retried (SPEC-0050). Null: no check |

oms-core copies the header onto the command model's base fields (`CommandHeaderMapper`), so the
stored command of every event carries it. Only `producer` is not copied: it is stored as the command's
principal (`CommandOrigin`). oms-core logs each command's `commandId` and `correlationId`
on every line of its processing.

No string of a command may be longer than the command API allows: 255 characters (SPEC-0150). Avro
cannot state it, so oms-core checks it and refuses a longer one
([Command API](command-api.md)). The header's `producer` is only diagnostic: a longer one is cut.
So is the free `text` of a lifecycle command, which never refuses the command.

A producer must not use a `commandId` twice within an order tree: the second command can be taken for a
repeat and lost ([The command id](../../architecture/concepts/idempotence.md#the-command-id)).

### Command types

This table lists the command records and whether oms-core handles them.

| Schema | Fields after `header` | Handled | Capability |
|---|---|---|---|
| OrderCreateCmd | `order` | yes | [Order Capture](../../capabilities/order-capture.md) |
| OrderAcceptCmd | `orderId` | yes | [Order Acceptance](../../capabilities/order-acceptance.md) |
| OrderCancelRequestCmd | `orderId` | yes | [Order Cancellation](../../capabilities/order-cancellation.md) |
| OrderCancelCmd, OrderCancelRejectCmd | `orderId`, optional `text` | yes | [Order Cancellation](../../capabilities/order-cancellation.md) |
| OrderExpireCmd, OrderCloseCmd | `orderId`, optional `text` | yes | [Order Expiry and Close](../../capabilities/order-expiry-and-close.md) |
| OrderRejectCmd | `orderId`, optional `text` | yes | [Order Rejection](../../capabilities/order-rejection.md) |
| OrderPlaceCmd | `orderId` (the client order), `orderQty`, optional `ordType`, `price`, `timeInForce`, `exDestination` | yes | [Order Capture](../../capabilities/order-capture.md#client-orders-and-market-orders) |
| OrderReplaceRequestCmd | `orderId`, optional `orderQty`, `price` | yes | [Order Replace](../../capabilities/order-replace.md) |
| OrderReplaceCmd | `orderId`, optional `text` | yes | [Order Replace](../../capabilities/order-replace.md) |
| ExecutionCreateCmd | `execution` | yes | [Execution Processing](../../capabilities/execution-processing.md) |
| ExecutionBustCmd, ExecutionWhackCmd | `executionId` (the `execId`), optional `orderId` (required by oms-core) | yes | [Execution Processing](../../capabilities/execution-processing.md) |
| ExecutionCorrectCmd | `orderId`, `execRefId`, `execId`, `lastQty`, `lastPx`, optional `transactTime` | yes | [Execution Processing](../../capabilities/execution-processing.md) |
| QuoteCreateCmd, QuoteRequestCreateCmd | `quote` / `quoteRequest` | **no** | [Quotes](../../capabilities/quotes.md) |

The payload fields are required. A command oms-core does not handle, or a record it cannot decode,
goes to `commands.oms-core.DLT` with its original bytes ([Dead-letter topics](../../architecture/patterns/kafka-messaging.md#dead-letter-topics)).

### Subjects and registration

| Topic | Subject strategy | Subjects in the Schema Registry |
|---|---|---|
| `commands` | `TopicRecordNameStrategy` | one per command, e.g. `commands-org.omslab.common.model.msg.OrderAcceptCmd` |
| the event topics | `TopicNameStrategy` | `<topic>-value` |

A new command type adds a subject and changes no existing one.

The services run with `auto.register.schemas=false`: schemas are registered from oms-contracts,
not by whichever service sends first.

```bash
cd oms-contracts && ./gradlew registerSchemas -PregistryUrl=http://<registry>:8081
```

`registerSchemas` checks every command subject and the three event subjects for compatibility
with the registry, and registers them only if all pass; an incompatible subject fails the run, by
name, and nothing is registered. It registers the generated classes' schemas, which are exactly
what the serializers look up. It knows only the default topic names (`SchemaRegistrar`), so the subjects of a
renamed topic are not registered. The check compares only the short record names, so it does not notice a new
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

### Order message

`OrderMessage` is the order as published on `oms_orders` after each change. Its fields follow
[Order](../model/order.md). The ones a consumer often needs:

| Field | Meaning |
|---|---|
| `version` | the version of the order after this change |
| `eventId` | the id of the [order event](../model/order-event.md) that caused the message |
| `rootOrderId`, `parentOrderId`, `leg` | the order's place in its tree; `leg` is `CLI` or `MKT` |
| `state`, `cancelState` | [order state](../model/order-state.md) |
| `cumQty`, `leavesQty`, `placeQty`, `avgPx` | filled, open and placed quantity, and the average price |
| `pendingOrderQty`, `pendingPrice` | what a pending replace asks for (`cancelState` PMOD) |
| `notices` | what the OMS recorded about the order, oldest first, at most 50: `OrderNotice` with `type`, `severity`, `text` and `time` ([Order](../model/order.md#notices-spec-0094)) |

The exchange simulator works only messages with `leg` MKT, and reads a change to PMOD as a replace request.

### Execution messages

`Execution` (`oms_executions`) is the fill as the venue reported it, with `rootOrderId`, `orderVersion`, `eventId`
and the order's `account`. All its fields are optional with a `null` default ([Execution](../model/execution.md)):
a venue sends the same record in its `ExecutionCreateCmd` and leaves out what only the OMS knows. On
`oms_executions`, `orderVersion` and `eventId` are always set.

`OrderExecution` (`oms_order_executions`) is the same execution with its order **as of that change**, so a system
such as booking needs no query and no second message. The OMS only publishes it and keeps no copy; who
needs fills later reads the [execution search](query-api.md#execution-search). `orderVersion` and `eventId` are
required, the other fields optional:

| Group | Fields |
|---|---|
| Identity | `orderId`, `execId`, `execRefId`, `rootOrderId`, `parentOrderId`, `leg` |
| Order | `clOrdId`, `sessionId`, `account`, `side`, `symbol`, `securityId`, `ordType`, `price`, `orderQty`, `settlCurrency`, `exDestination` |
| Execution | `lastQty`, `lastPx`, `execType`, `lastCapacity`, `lastMkt`, `transactTime`, `tradeDate` (UTC date of `transactTime`, or of the processing time if there is none) |
| Order after the change | `cumQty`, `leavesQty`, `avgPx`, `state`, `orderVersion`, `eventId` |

**Busts, whacks and corrections** are published as records too, and `execRefId` tells them apart:

| Record | `execType` | `execRefId` | Counts? |
|---|---|---|---|
| Fill | as reported by the venue | null | yes |
| Execution busted or whacked | H | its own `execId` | no |
| Execution corrected (only on `oms_executions`) | G | its own `execId` | no |
| Correcting execution | G | the corrected execution's id | yes |

A consumer that keys on `(orderId, execId)` sees a bust or correction as an update of the fill's row.

A record of an execution that was taken off has `stored`: the `execType`, `cumQty`, `leavesQty` and `avgPx` its
row in `executions` keeps. The record itself shows the order's quantities after the change. The streaming
service filters by `stored`.

### Other records

- `Order` is the order inside an `OrderCreateCmd`.
- `CommandResult` and `CommandStatus` (`OK`, `FAILED`) exist as Avro records, but no topic carries them.
- `Quote` and `QuoteRequest` are schemas only
  ([Quote and Quote Request](../model/quote-and-quote-request.md)).

### Enumerations

`State`, `CancelState` ([Order State](../model/order-state.md)), `Side`, `OrdType`,
`TimeInForce`, `PriceType`, `ExecInst`, `HandlInst`, `PositionEffect`, `SecurityIDSource` —
FIX value sets used by `Order`.

### Order sequence

Every outbound record carries the order's version: `version` on `OrderMessage`, and
`orderVersion` on `Execution` and `OrderExecution`. It is the `order_events.version` of the change
the record publishes. What a consumer can rely
on (tested in `PublishedEventSequenceIntegrationTest`):

- **Per order, starts at 1 and rises by exactly 1 per change.** Creation is 1. The topics are keyed
  by `rootOrderId`, so one order's records arrive in that order on one partition.
- **One number per change.** The `OrderMessage` of a fill or bust has the same `version` as the
  `orderVersion` on its `Execution` and `OrderExecution` records.
- **No gaps from refusals or races.** A refused command (illegal transition, stale
  `expectedOrderVersion`) or a writer that lost a race for the order appends no event and stages nothing,
  so it uses up no number. Two concurrent fills get consecutive numbers.
- **Repeats are only redeliveries.** The relay can publish a record twice after a failure. Such a
  record is identical, so deduplicating on `(orderId, version)` (or
  `(orderId, execId, orderVersion)`) is safe.

Executions have no sequence of their own: a fill, bust or correction is a change of the order and
is identified by `orderVersion`. The query API returns the same number as `version` of the order.

**`eventId` names the event, `version` orders the changes.** Every record also carries `eventId`, the id of the
`order_events` row that caused it. The query API returns it in the
[order event log](query-api.md#order-event-log), so it leads from a message to its event.

- **All records of one event have the same `eventId`.** A fill of a market order below a client order appends two
  events, one per order, so the client order's `OrderMessage` has its own.
- **Do not deduplicate on it.** A correction publishes two `Execution` records with one `eventId`. Use the
  version, as above.
- **It rises in commit order within one order tree**, may have gaps, and says nothing about the order of changes
  in different trees.

### Precision and versions

Every price and quantity in every record (`Order`, `OrderMessage`, `Execution`,
`OrderExecution`, `Quote`, `QuoteRequest`) is `decimal(18,8)`: 10 integer and 8 decimal digits,
the same precision as the database columns (`NUMERIC(18,8)`) and the OpenAPI contracts.
No `double` is used. The Avro serializer refuses a more precise value, so it cannot be sent; a value
with fewer decimals is rescaled without loss. `DecimalPrecisionContractTest` (oms-contracts) pins
the rule.

**The registry does not notice a changed decimal scale.** Avro schema resolution and the compatibility check
ignore logical types, so a consumer would read such a record without an error and with a wrong value. A
producer must therefore use the shared schemas. A change of scale, or any other incompatible change, needs
drained topics:

1. Stop the producers. Wait until oms-core has consumed `commands`, the `outbox` table is empty and all
   consumers have caught up.
2. Set the registry compatibility of each affected subject to `NONE`.
3. Deploy oms-core, the streaming service and the exchange simulator together.
4. Set the compatibility back to `BACKWARD` when the new versions are registered.
