# Architecture Decision Records

Decisions that shape the system, one per document (ADR-nnn): context, decision, consequences.

Part of [Architecture](../index.md). Back to the [knowledge base index](../../index.md).

## Documents

- [Decision: One Contracts Module](ADR-001-contracts-module.md) — All OpenAPI and Avro contracts live in oms-contracts and nowhere else.
- [Decision: Event Sourcing with Snapshots](ADR-002-event-sourcing.md) — The current order stays in a table, and every change is also appended as an event with a full snapshot of the order, in the same transaction.
- [Decision: Shared-table CQRS](ADR-003-shared-table-cqrs.md) — Commands and queries have separate APIs and models but use the same tables; a read-only query service runs on a replica of them. No separate read store.
- [Decision: Task Pipelines and State Machines](ADR-004-task-pipeline-and-state-machine.md) — Every command runs as an ordered pipeline of small tasks, and every change of order, cancel and execution state is checked by a declared state machine.
- [Decision: Transactional Outbox](ADR-005-transactional-outbox.md) — Kafka messages are staged in the database in the transaction of the change and published by one relay; dead letters and redrives are the only direct writes to Kafka.
- [Decision: Compose and a Lightweight Local Kubernetes Coexist; No Local Cozystack](ADR-006-local-kubernetes-platform.md) — Docker Compose stays the everyday local stack; scaling tests may use a disposable k3d cluster with upstream operators, one at a time. Cozystack is too large for a laptop and only a candidate for a shared environment.
- [Decision: Keycloak as the Development Identity Provider; oms-core Validates JWTs Locally](ADR-007-development-identity-provider.md) — The compose stack runs Keycloak with a committed realm export to issue tokens; oms-core and the streaming service validate each JWT locally against cached keys, configured only by issuer, key URI and audience.
- [Decision: No Event-Sourcing Framework](ADR-008-no-event-sourcing-framework.md) — The event log, replay and command dispatch stay hand-built on Spring Boot. Axon Framework 5, KurrentDB and Pekko were compared in December 2026 and rejected: why, and when to look again.
- [Decision: One Name for the Order Version](ADR-009-order-version-naming.md) — An order and its events call the version `version`, everything that refers to an order's version calls it `orderVersion`, and `eventId` is the id of the event.
