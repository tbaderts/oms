# Architecture Concepts

The cross-cutting ideas the code follows: how commands take effect once, how changes become events, and how state is stored, projected and archived.

Part of [Architecture](../index.md). Back to the [knowledge base index](../../index.md).

## Documents

- [Idempotence](idempotence.md) — How the OMS makes sure that a command, fill or message that arrives twice takes effect once: the identity and unique key at each layer, what the sender of a duplicate is told, and what a Kafka consumer must do.
- [Event Sourcing and Aggregates](event-sourcing.md) — How the OMS applies event sourcing: current state and an append-only event log written together, a full snapshot in every event, the order as the aggregate with its executions inside it, the order tree as the consistency boundary, replay, reconciliation, and schema versions with upcasting.
- [State Store](state-store.md) — Which PostgreSQL tables oms-core keeps its state in (orders, executions, order_events, command_log, outbox, projections), what one command writes, and how the read-only query service runs on the replica.
- [Projections](projections.md) — Read models that oms-core writes in the same transaction as the order change: the Projection interface, when projections run, the order_execution projection, how to write one, and how to rebuild one from the event log.
- [Retention and Archive](retention-and-archive.md) — How oms-core keeps its database to a retention window: order_events partitioned by month, closed orders archived after verifying a logical replica holds them, and emptied partitions dropped. The replica keeps the full history.
