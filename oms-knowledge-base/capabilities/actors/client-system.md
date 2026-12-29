---
type: Actor
title: "Client System"
description: "An upstream system (in-house trading, online banking, portfolio management, another bank) that sends orders to the OMS."
tags: [actor, external, upstream]
status: stable
updated: "2026-12-28T23:02:16Z"
kind: "external"
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/security/OmsRole.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/CommandAuthorizationIntegrationTest.java"
---
# Client System

An upstream system (in-house trading, online banking, portfolio management, another bank) that sends orders to the OMS.

## Responsibilities of the Client System

- Sends orders, cancel requests and replace requests over REST or Kafka.
- Keeps its client order ids unique per session.
- Retries safely: a command with the same `commandId` is applied once.

## Role of the Client System

Over REST it holds `oms-client`: `OrderCreateCmd`, `OrderCancelRequestCmd` and `OrderReplaceRequestCmd`.
Anything else answers `403`. Commands on the Kafka topic `commands` are not role-checked (TD-15). See
[Command API](../../domain/interfaces/command-api.md#roles-per-command-type).
