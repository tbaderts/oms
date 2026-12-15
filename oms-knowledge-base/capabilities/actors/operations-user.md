---
type: Actor
title: "Operations User"
description: "A middle-office or support person who monitors the order flow, investigates problems and corrects data."
tags: [actor, human]
status: draft
updated: "2026-12-15T12:00:00Z"
kind: "human"
---
# Operations User

A middle-office or support person who monitors the order flow, investigates problems and corrects data.

## Responsibilities

- Monitors latency, throughput and the outbox.
- Investigates an order through its event and command log.
- Corrects executions (planned) and allocates blocks (planned).

## Role

Holds `oms-ops` (SPEC-0098): busts, whacks and corrections (`ExecutionBustCmd`,
`ExecutionWhackCmd`, `ExecutionCorrectCmd`), `OrderExpireCmd` and `OrderCloseCmd`, the Admin views
(`/api/query/admin/**`, oms-ui's Outbox and Dead letters tabs) and the actuator's operator endpoints
(`/actuator/prometheus`, `/actuator/metrics`, `/actuator/projections`). Dev user: `ops-1`; dev client
`oms-ops-dev`. See [Command API](../../domain/interfaces/command-api.md#roles-per-command-type).
In oms-ui it sees Orders, Executions, Outbox and Dead letters, but not Order Entry: oms-core's
`GET /api/query/me` reports it `admin` without `OrderCreateCmd`, which needs `oms-client`
(SPEC-0129, SPEC-0130).
