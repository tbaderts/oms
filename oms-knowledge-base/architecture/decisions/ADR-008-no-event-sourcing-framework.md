---
type: Decision
id: "ADR-008"
title: "Decision: No Event-Sourcing Framework"
description: "The event log, replay, projections and command dispatch stay hand-built on Spring Boot. Axon Framework 5, KurrentDB and Pekko were compared in December 2026 and rejected: why, and when to look again."
decision: hand-built-event-sourcing-core
tags: [decision, event-sourcing, axon, build-or-adopt]
status: stable
updated: "2026-12-28T22:51:32Z"
generated: { by: claude-code/claude-fable-5-2, at: "2026-12-16T12:00:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderEventAppender.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderReplayService.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/reconciliation/EventLogReconciler.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/projection/ProjectionRebuilder.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OutboxRelay.java"
  - resource: "repo:specs/policies/architecture-policies.md"
---
# Decision: No Event-Sourcing Framework

## Context

- The OMS core is built on Spring Boot with no event-sourcing framework. The question keeps coming
  back whether Axon or a similar product would give more for less code.
- Two questions are easily mixed up. Where the truth is was decided in
  [ADR-002](ADR-002-event-sourcing.md): the `orders` and `executions` tables, with an event and a full
  snapshot for every change. This record decides who provides the event log, replay, projections and
  command handling: our code or a product.
- A framework replaces little of the code. Of oms-core's 21,000 lines of main code, about 2,300 are
  what Axon would take over: the appender, replay, upcasting, the reconciler, projections, command
  dispatch and the command log. The outbox relay, the task pipeline, the state machines and the
  order-tree logic have no counterpart in it and would stay.

## Decision

Keep the hand-built core. Borrow patterns from the frameworks, not their runtimes. A new framework
or infrastructure component for the core still needs its own decision (policy P-17).

## Why

### Most of what a framework offers is built

| Capability | In the OMS | Where |
|---|---|---|
| Version per aggregate as the optimistic lock | built | `OrderEventAppender` |
| Event metadata: correlation, causation, principal, source | built | `OrderEventAppender`, `order_events` |
| Expected version on a command | built | [Command API](../../domain/interfaces/command-api.md) |
| Upcasting of stored events | built | `SnapshotUpcastChain` |
| State at any version | built, one lookup | `OrderReplayService` |
| Projection in the command transaction, rebuild from the log | built | `Projection`, `ProjectionRebuilder` |
| Dead letters and redrive | built | `CommandRedriveService`, `OutboxRedriveService` |
| Record of refused commands | built | `command_log` |
| Check that state and log agree | built: versions of every changed order, full state by sampling | `EventLogReconciler` |

### The one difference that is not a matter of taste

In an event-sourced system the state is derived from the log, so the two cannot disagree. Here they
can: a code path could change an order without appending an event. Three things guard against it:
one appender (policy P-05), the architecture tests, and `EventLogReconciler`. Every five minutes it checks
the versions of every order that changed, compares a sample of 50 recent and 10 random orders with their
log in full, and reports what it finds without repairing it.

That risk is accepted for what it buys: replay is a lookup, state is readable in SQL, the query API
reads the tables and their replica directly ([ADR-003](ADR-003-shared-table-cqrs.md)), and a fill
changes the market order and its client order in one transaction.

### What Axon would add needs a paid licence

Facts as of 2026-12-16, from AxonIQ's own pages (links below). Check them again before relying on
them.

- Axon Framework 4 reached end of support on 2026-06-30. A new adoption means Axon 5.
- Axon 5 comes as two products: **Axon Framework**, open source under Apache 2.0, and **Axoniq
  Framework**, commercial and source-available. Without a subscription the commercial modules stop
  the application after a 15-minute evaluation window.

| Capability | The OMS need it would meet | Axon 5 |
|---|---|---|
| Consistency across several entities (Dynamic Consistency Boundary) | order trees, today a row lock on the root | the PostgreSQL store is commercial; on JPA it is not decided |
| Workflows, which replace sagas | quote requests, allocation | commercial only |
| Dead-letter queue | built | commercial only |
| Distributed tracing | built on OpenTelemetry | commercial only |
| Kafka integration | built: outbox and relay | commercial, not decided |
| Deadline manager | quote expiry | not decided; the Axon 4 one returned as a legacy module in 5.4 |
| Upcasting, snapshots | built | partial in open source, complete in commercial |
| Entities on a JPA event store, event processors, test fixtures | built, except the fixtures | open source |

The open-source part duplicates what exists. The parts that would be new need a subscription.

## Alternatives rejected

- **Axon Framework 5, open source.** It would replace about 2,300 lines that work and are tested.
  State-stored entities are not decided in Axon 5, so it would also make the event store the truth,
  and every query the API serves from `orders` today would need a projection.
- **Axoniq Framework, commercial.** It has the features that fit, but a trading system would then
  depend on a subscription and, on most tiers, on a licence check against the vendor's platform.
- **KurrentDB (formerly EventStoreDB).** A second database. State, log and outbox would no longer
  commit in one PostgreSQL transaction. Not evaluated in detail.
- **Pekko Persistence.** An actor per order, which is a different programming model and a rewrite.
  Not evaluated in detail.

## Consequences

- The team owns the infrastructure code and its bugs. The integration tests and the replay harness
  are what stand in for a framework's wider use.
- The log is complete by discipline, not by construction. A new path that changes an order must go
  through `OrderEventAppender`.
- Three gaps that a framework would have covered are in the
  [technical debt register](../technical-debt/technical-debt-register.md#open-debt): rebuilding a
  projection (TD-19), a test fixture for commands (TD-20) and publishing again from the log (TD-23).
- [Quotes](../../capabilities/quotes.md) will need two more: a second kind of aggregate in the event log,
  and deadlines of seconds.

## Revisit when

- A process has to span aggregates that cannot share a transaction: quote request and quotes, or
  allocation. A workflow engine starts to earn its cost there.
- One relay leader becomes the limit of publication. The next step is then change data capture on
  the outbox (Debezium), which leaves the command path as it is.

## External sources

Read on 2026-12-16:

- [Axon Framework and Axoniq Framework, feature comparison](https://docs.axoniq.io/axon-framework-reference/5.1/framework-comparison/)
- [Axon and Axoniq Framework, release 5.1.0](https://discuss.axoniq.io/t/axon-and-axoniq-framework-release-5-1-0/6684)
- [Axon Framework turns 15](https://www.axoniq.io/blog/axon-framework-turns-15)
- [Axon Framework 4 end of life and long-term support](https://www.axoniq.io/long-term-support)
- [Axon Framework 5.4 release notes](https://docs.axoniq.io/axon-framework-reference/5.4/release-notes/major-releases/)

Capability: [Event Sourcing and Replay](../../capabilities/event-sourcing-and-replay.md).

Context: [C4 Model](../context/c4-model.md).
