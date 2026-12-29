# Architecture

How the OMS is put together: its services and their context, the concepts and patterns the code follows, the decisions behind them, measured performance and open technical debt.

Back to the [knowledge base index](../index.md).

## Sections

- [System Context and Components](context/index.md) — The architecture diagrams, and one page per service or library
- [Architecture Concepts](concepts/index.md) — Idempotence, event sourcing, the state store, projections, retention and archive
- [Implementation Patterns](patterns/index.md) — How recurring technical problems are solved in this codebase: Kafka messaging, transactions and locking, contracts, logging
- [Architecture Decision Records](decisions/index.md) — Decisions that shape the system, one per document (ADR-nnn)
- [Technical Debt](technical-debt/index.md) — The open shortcuts and gaps, with their impact and the planned fix

## Documents

- [Performance Measurements](performance-measurements.md) — Measured load baseline, create latency profile and outbox relay throughput of the OMS, the machine and settings behind each number, and how to run the load suite and take a new baseline.
