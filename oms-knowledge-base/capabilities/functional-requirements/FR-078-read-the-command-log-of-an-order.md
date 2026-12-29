---
type: Requirement
title: "Read the command log of an order"
description: "A reader can list every command sent for an order, in the order received, refused and forbidden ones included."
tags: [functional, audit, command-log, who-sent-what]
status: stable
updated: "2026-12-28T23:20:29Z"
id: "FR-078"
priority: "should"
implementation: "implemented"
capability: "/capabilities/order-query.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/CommandLogReadService.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderCommandQueryIntegrationTest.java"
---
# Read the command log of an order

A reader can list every command sent for an order, in the order received, refused and forbidden ones included.

- **Given** commands sent for an order,
- **when** a reader asks for them,
- **then** all are returned in the order received, with sender and outcome, refused and forbidden ones included.

The content is returned only for a command that was not applied. An applied one is in the `transaction` of its event.

Writing the log is [FR-049](FR-049-log-every-command.md).

Capability: [order-query](../order-query.md).
