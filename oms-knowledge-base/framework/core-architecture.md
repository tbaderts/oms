---
aliases: [architecture/concepts/target-architecture, oms-core/docs/target-architecture]
type: Architecture
title: "Core Architecture"
description: "How oms-core is built and how one command travels through it: entry points, dispatcher, transaction, task pipeline, event log, transactional outbox and relay, with a worked order example and the failure modes."
tags: [architecture, command-processing, event-sourcing, cqrs, outbox, dispatcher]
status: stable
updated: "2026-12-28T23:53:09Z"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T22:52:13Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/CommandController.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/CommandListener.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/CommandDispatcher.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/CommandRegistrations.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderEventAppender.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OutboxRelay.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/leadership/Role.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/command/CommandDispatcherTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/command/CommandRegistryCompletenessTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EventSourcingIntegrationTest.java"
relations:
  decidedBy: [ADR-002, ADR-003, ADR-004, ADR-005]
---
# Core Architecture

oms-core keeps each order as a row in `orders` and appends one row to `order_events` for every change. The
order, its event, the messages to publish and the read-model rows commit in one database transaction. A
relay publishes the messages to Kafka after the commit.

## Building blocks

These are the parts of oms-core that every command passes through or relies on.

| Part | What it does | Page |
|---|---|---|
| Command dispatcher | The one path every command takes, whatever its entry point | this page |
| Command registry | Names the handler, role and refusal policy of each command type | [Command API](../domain/interfaces/command-api.md) |
| Task pipelines | The steps of a command, in order | [Task Orchestrator and Pipelines](task-orchestrator.md) |
| State machines | Which state changes are allowed | [State Machines](state-machine.md) |
| Validation | What a command must satisfy | [Validation](validation-engine.md) |
| Event log | Every change with a full snapshot | [Event Log](event-log.md) |
| Outbox and relay | Reliable publication to Kafka | [Kafka Messaging](../architecture/patterns/kafka-messaging.md) |
| Projections | Read models written with the change | [Projections](../architecture/concepts/projections.md) |
| Query services | The read side, on the same tables | [CQRS](cqrs.md), [Query Engine](query-engine.md) |

```mermaid
flowchart LR
  REST["REST<br/>CommandController"] --> D
  KIN["Kafka topic commands<br/>CommandListener"] --> D
  JOB["Expiry and end-of-day jobs"] --> D
  D["CommandDispatcher"] --> P["Command processor<br/>and task pipeline"]
  P --> DB[("PostgreSQL<br/>orders, executions, order_events,<br/>projections, outbox, command_log")]
  DB --> R["OutboxRelay"]
  R --> KOUT["Kafka topics<br/>oms_orders, oms_executions,<br/>oms_order_executions"]
  DB --> Q["Query services"]
  Q --> QA["Query API"]
```

## Path of one command

A command from REST, Kafka or a scheduled job takes these steps.

1. **Entry.** `CommandController` checks the body and the caller's role. `CommandListener` decodes the Kafka
   record. The jobs in `core/service/endofday` build commands themselves.
2. **Before the transaction.** `CommandDispatcher.dispatch(command, origin)` puts the ids in the log context
   and checks the string lengths. For a MARKET or MARKET_ON_CLOSE create it fetches the reference price now, so
   that no database connection waits for the price service.
3. **Hold check.** The transaction begins. A command whose order tree is held behind a dead-lettered
   command stops here with `KeyHeldException`.
4. **Processing.** `CommandRegistry` finds the handler by the command's class. The processor locks the
   order's tree and runs its pipeline. `OrderEventAppender` appends the event and stages the outbox rows.
5. **Outcome.** The outcome is recorded in `command_log`.
6. **After the commit.** `OutboxNudge` wakes `OutboxRelay`. The relay also polls every 200 ms
   (`kafka.outbox.poll-interval-ms`).

The lock order and the transaction limits are on
[Transaction Handling](../architecture/patterns/transaction-handling.md).

## Outcomes of a dispatch

The dispatcher returns a `CommandDispatch` (applied, refused or unsupported) or throws.

| Outcome | Transaction | Command log |
|---|---|---|
| Applied | commits | `APPLIED`, in the same transaction |
| Refused: a rule says no, or the command is a repeat | rolls back | `REFUSED`, in a transaction of its own |
| Held behind a dead-lettered command | rolls back | `REFUSED`, in a transaction of its own; `KeyHeldException` goes on |
| Failed: any other exception | rolls back | `FAILED`, in a transaction of its own; the exception goes on |

Each command also writes one log line with its outcome. How the entry points answer a refusal or a failure
is on [Error Handling](exception-handling.md).

## Example: one market order

One market order for 100 shares, filled twice and closed at end of day, leaves these versions.

| Version | Command | Event | Order after it |
|---|---|---|---|
| 1 | `OrderCreateCmd` | `NEW_ORDER` | UNACK, leaves 100 |
| 2 | `OrderAcceptCmd` | `ACK` | LIVE, leaves 100 |
| 3 | `ExecutionCreateCmd`, 40 at 171.95 | `PARTIAL_FILL` | LIVE, filled 40, leaves 60 |
| 4 | `ExecutionCreateCmd`, 60 at 172.00 | `FILL` | FILLED, filled 100, average 171.98 |
| 5 | `OrderCloseCmd` from the end-of-day job | `CLOSE` | CLOSED |

Each version is one row in `order_events` and one `oms_orders` message whose `eventId` is the version. A fill
also adds a row to `executions` and to `order_execution_projection`, and stages three messages: the order, the
execution and the order-execution.

```mermaid
sequenceDiagram
  participant C as Client
  participant O as oms-core
  participant DB as PostgreSQL
  participant K as Kafka
  participant V as Venue
  C->>O: OrderCreateCmd (REST)
  O->>DB: order, event 1, outbox row, command log
  O-->>C: 201, eventVersion 1
  O->>K: oms_orders, eventId 1
  K->>V: new order
  V->>K: OrderAcceptCmd, then fills
  K->>O: commands
  O->>DB: events 2, 3 and 4 with their rows, one transaction each
  O->>K: order, execution and order-execution messages
```

## Failure modes

What is left behind when a part fails, and how it recovers.

| Failure | Effect | Recovery |
|---|---|---|
| Crash before the commit | Nothing is stored | Kafka delivers the command again; a REST client sends it again with the same `commandId` |
| Crash after the commit, before the Kafka offset is stored | The change is stored | The command comes again and is refused as a repeat |
| Two commands on one order at once | The second waits for the row lock. It fails if the wait takes too long; the unique event key is the safety net | Kafka retries it; REST answers 409 with `retryable: true` |
| Kafka down | Outbox rows wait; no attempt is counted | The relay goes on when Kafka is back |
| Relay stops between sending and deleting | The message is sent again | Consumers drop repeats by order id and version |
| Relay leader stops | Another instance takes the `OUTBOX_RELAY` lock | Automatic |
| Command that no retry can cure, or a refused fact of the venue | It goes to `commands.oms-core.DLT` and holds its order tree | An operator redrives it |
| Bug in a projection | Wrong rows in the read model | Fix it, then rebuild the projection |
| Replica behind | The query service gives older answers and reports DOWN | Automatic, once the replica has caught up |

See [Idempotence](../architecture/concepts/idempotence.md) for the repeat checks and
[Failure Recovery](../capabilities/failure-recovery.md) for the operator's side.

## Running several instances

Several oms-core instances can run at once. Any of them handles commands and queries. Work that only one
may do is guarded by a PostgreSQL advisory lock per `Role`:

| Role | Work |
|---|---|
| `OUTBOX_RELAY` | Draining the outbox, so that the messages of an order stay in order |
| `SCHEDULER` | Expiry, end of day, retention, partition maintenance, event-log reconciliation, instrument sync |

## Related

- [CQRS](cqrs.md) and [State Store](../architecture/concepts/state-store.md)
- [Event Sourcing](../architecture/concepts/event-sourcing.md) and [Order Tree Handling](../domain/concepts/order-tree.md)
- Decisions: [Event sourcing](../architecture/decisions/ADR-002-event-sourcing.md),
  [CQRS on shared tables](../architecture/decisions/ADR-003-shared-table-cqrs.md),
  [Transactional outbox](../architecture/decisions/ADR-005-transactional-outbox.md)
