---
type: Actor
title: "Client System"
description: "An upstream system (in-house trading, online banking, asset or portfolio management, another bank) that sends orders to the OMS."
tags: [actor, external]
status: draft
updated: "2026-12-06T14:00:00Z"
kind: "external"
---
# Client System

An upstream system (in-house trading, online banking, asset or portfolio management, another bank) that sends orders to the OMS.

## Responsibilities

- Sends order and cancel commands over REST or Kafka.
- Keeps its client order ids unique per session.
- Retries safely: commands are idempotent per commandId.

## Role

Over REST it holds `oms-client` (SPEC-0098): `OrderCreateCmd`, `OrderCancelRequestCmd` and
`OrderReplaceRequestCmd`; anything else answers `403`. Commands on the Kafka `commands` topic are not
role-checked (a residual risk until Kafka is authenticated). See
[Command API](../../domain/interfaces/command-api.md#roles-per-command-type).
