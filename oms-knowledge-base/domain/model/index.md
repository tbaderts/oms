# Domain Model

The business objects of the OMS, their fields and value sets, and the glossary.

Part of [Domain](../index.md). Back to the [knowledge base index](../../index.md).

## Orders and executions

- [Order](order.md) — Fields of the Order entity with FIX tags, version, database ids, notices and mapping
- [Order State](order-state.md) — Meaning of the order states and cancel states, lifecycle actions, and the state machine of a client order
- [Order Quantities](order-quantities.md) — How orderQty, cumQty, leavesQty, placeQty, notional and avgPx are calculated and how each event changes them
- [Execution](execution.md) — Fields of a fill with FIX tags, its identity and its status

## Records and messages

- [Order Event](order-event.md) — The append-only log entry of each order change, with version, command, resulting state and snapshot
- [Command Log](command-log.md) — Every command the OMS received and what became of it, and every operator redrive
- [Order-Execution Projection](order-execution-projection.md) — One row per fill with the order as of that fill: the read model behind the executions query
- [Outbox Message](outbox-message.md) — A message for Kafka, stored in the transaction of the change

## Reference data and terms

- [Reference Data](reference-data.md) — Tradable instruments, accounts and pre-trade limits, kept up to date by the instrument sync and by Liquibase changesets
- [Quote and Quote Request](quote-and-quote-request.md) — Schemas and commands only, not built
- [Glossary](glossary.md) — The terms of the OMS with their everyday and industry synonyms
