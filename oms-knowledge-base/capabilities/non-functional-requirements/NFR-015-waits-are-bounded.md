---
type: Requirement
title: "Waits are bounded"
description: "No command waits without limit for a database lock, a statement, an idle transaction or a connection."
tags: [non-functional, reliability, timeouts, database]
status: stable
updated: "2026-12-28T23:11:09Z"
id: "NFR-015"
priority: "must"
implementation: "implemented"
capability: "/capabilities/order-capture.md"
category: "reliability"
metric: "Longest wait for a lock, a statement, an idle transaction and a connection"
target: "3 s, 30 s, 60 s and 5 s (configured defaults)"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T22:47:40Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/DatabaseTimeoutGuard.java"
  - resource: "repo:oms-core/src/main/resources/application.yml"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/DatabaseTimeoutDefaultsIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/LockTimeoutIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/PoolAndStatementTimeoutIntegrationTest.java"
---
# NFR-015 Waits are bounded

No command waits without limit for a database lock, a statement, an idle transaction or a connection.

| Category | Metric | Target |
|---|---|---|
| reliability | Longest wait for a lock, a statement, an idle transaction and a connection | 3 s, 30 s, 60 s and 5 s (configured defaults) |

## How it is met

| Setting | Variable | Default |
|---|---|---|
| `oms.database.lock-timeout-ms` | `DB_LOCK_TIMEOUT_MS` | 3000 |
| `oms.database.statement-timeout-ms` | `DB_STATEMENT_TIMEOUT_MS` | 30000 |
| `oms.database.idle-in-transaction-timeout-ms` | `DB_IDLE_IN_TRANSACTION_TIMEOUT_MS` | 60000 |
| `oms.database.connection-timeout-ms` | `DB_CONNECTION_TIMEOUT_MS` | 5000 |

`DatabaseTimeoutGuard` refuses to start oms-core with limits that contradict each other. A command that hits a limit
fails, changes no order, and can be retried. What each limit leads to:
[Transactions and Locking](../../architecture/patterns/transaction-handling.md#bounded-waits).

## How it is verified

- `DatabaseTimeoutDefaultsIntegrationTest`: every pooled session carries the defaults.
- `LockTimeoutIntegrationTest`: a fill behind a held lock is applied once after its release; an idle session is ended.
- `PoolAndStatementTimeoutIntegrationTest`: a long statement is cancelled; without a free connection a command fails at
  the limit and is applied once later.

## Known gaps

- A value of 0 switches a limit off. That is logged as a warning, not refused.
- The defaults are engineering choices. No product target is behind them.

Capability: [Order Capture](../order-capture.md).
