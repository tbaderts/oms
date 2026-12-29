---
type: Actor
title: "Operations User"
description: "A middle-office or support person who monitors the order flow, investigates and repairs failures, and corrects trades."
tags: [actor, human, support, middle-office]
status: stable
updated: "2026-12-28T23:02:16Z"
kind: "human"
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/security/OmsRole.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/CommandAuthorizationIntegrationTest.java"
---
# Operations User

A middle-office or support person who monitors the order flow, investigates and repairs failures, and corrects trades.

## Responsibilities of the Operations User

- Monitors latency, throughput and the outbox, and responds to alerts.
- Investigates an order through its event log and command log.
- Redrives stuck messages and dead-lettered commands.
- Busts, whacks and corrects executions; expires and closes orders.
- Looks up archived orders.
- Allocates blocks (planned).

## Role of the Operations User

Holds `oms-ops`: `ExecutionBustCmd`, `ExecutionWhackCmd`, `ExecutionCorrectCmd`, `OrderExpireCmd` and
`OrderCloseCmd`, the admin views, the redrives and the operator endpoints. In the UI it sees Orders,
Executions, Outbox and Dead letters, but not Order Entry, which needs `oms-client`. The corrections have no
screen. Identities of the local stack: `ops-1` and `oms-ops-dev`. See [Command API](../../domain/interfaces/command-api.md#roles-per-command-type).
