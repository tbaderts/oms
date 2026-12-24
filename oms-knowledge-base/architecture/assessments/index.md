# Architecture Assessments

Dated reviews and measurements of the architecture. Point-in-time records: they cite the code and paths of their day.

Part of [Architecture](../index.md). Back to the [knowledge base index](../../index.md).

## Documents

- [OMS Architecture Convergence Assessment](architecture-convergence-assessment.md) — Whether and how two teams building similar OMS cores on different architectures should converge.
- [OMS Core Architecture Review (2026-10-30)](architecture-review-2026-10-30.md) — Review of oms-core, its contracts, consumers and knowledge base as built on 2026-10-30: assessment against the stated goals, projections, order trees, wire format and a recommended roadmap.
- [OMS Core Architecture Review (2026-12-16)](architecture-review-2026-12-16.md) — Review of the oms-core code as on main at 02bcdc8 against ten architecture priorities (transactional safety, idempotence, ordering by key, audit trail, tracing, KPIs, exception handling, concurrency, throughput, business logging), with findings R-1 to R-23 and a suggested order of work.
- [OMS Event Sourcing and CQRS Review (2026-11-07)](event-sourcing-cqrs-review-2026-11-07.md) — Review of the write path, event log, outbox, projections and query path as on main at 09bd78e, with findings F-1 to F-n and the decisions taken in discussion.
- [Create Path Profile (2026-12-09)](create-path-profile-2026-12-09.md) — Where one order create spends its time, from Tempo spans at concurrency 8 and 1 on committed main ad2308a: the wait for the account limit-row lock is 78% of the create at concurrency 8 and grows with concurrency; at concurrency 1 most of the create is spent at request intake, before the controller (SPEC-0116).
- [Load Baseline (2026-11-08)](load-baseline-2026-11-08.md) — Measured throughput and latency of the order flow before the projection and order-tree rework, produced by LoadSuiteRunnerTest, and how to compare a new run against it. Superseded by the 2026-12-08 baseline.
- [Load Baseline (2026-12-08)](load-baseline-2026-12-08.md) — The current load baseline, on committed main 40f1007: three runs each at 500 and 5000 orders after a warm-up, per-hop figures of the asynchronous leg, and the finding that no hop of that leg limits throughput (SPEC-0101).
- [Relay Throughput (2026-12)](relay-throughput-2026-12.md) — Published messages per second of the outbox relay on a backlog of 20,900 rows, before and after it reads and deletes in batches (SPEC-0142): at least twice as fast at the same batch size of 100, and fastest at 500, the new default.
- [Market Data Providers (2026-11)](market-data-providers-2026-11.md) — Free market data APIs compared for the OMS's development and demo use: limits, data delay, licence, and why the price service keeps Alpha Vantage behind a provider interface.
