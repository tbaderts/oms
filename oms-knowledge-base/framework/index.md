# Core OMS Framework

How oms-core is built: the path of a command, the split between commands and queries, and the framework parts
that every order flow uses.

Back to the [knowledge base index](../index.md).

## Architecture

- [Core Architecture](core-architecture.md) — How oms-core is built and how one command travels through it, with a worked example and the failure modes.
- [CQRS](cqrs.md) — Commands and queries as two code paths on shared tables, how fresh a read is, and the read-only query service.
- [Event Log](event-log.md) — The `order_events` table: appending, unique versions, partitions, append-only rules and the checks against the orders.

## Framework parts

- [Task Orchestrator and Pipelines](task-orchestrator.md) — The pipeline framework and the five command pipelines, task by task.
- [State Machines](state-machine.md) — The order, cancel and execution status machines and who asks them.
- [Validation](validation-engine.md) — The validation layers, the create rules with the pre-trade limits, and the rules of the other commands.
- [Query Engine](query-engine.md) — How searches, filters, paging and account entitlements work.
- [Error Handling](exception-handling.md) — Refusals and faults, HTTP status codes and problem types.

## See also

- [Command API](../domain/interfaces/command-api.md) and [Query API](../domain/interfaces/query-api.md) — The contracts.
- [Kafka Messaging](../architecture/patterns/kafka-messaging.md) — Consumers, producers, retries and dead letters.
- [Transaction Handling](../architecture/patterns/transaction-handling.md) — Transaction boundary, locks and time limits.
