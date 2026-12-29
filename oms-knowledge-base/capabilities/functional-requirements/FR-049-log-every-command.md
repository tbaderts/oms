---
type: Requirement
title: "Log every command and its outcome"
description: "Every command received over REST, Kafka or from the scheduler is recorded with its source and whether it was applied, refused, forbidden or failed, and the log of one order can be read back."
tags: [functional, audit, command-log, who-sent-what]
status: stable
updated: "2026-12-28T23:17:51Z"
id: "FR-049"
priority: "must"
implementation: "implemented"
capability: "/capabilities/event-sourcing-and-replay.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-14T12:00:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/commandlog/CommandLogWriter.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/CommandDispatcher.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/CommandLogIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/CommandLogKafkaIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderCommandQueryIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EndOfDayIntegrationTest.java"
---
# FR-049 Log every command and its outcome

Every command received over REST, Kafka or from the scheduler is recorded with its source and whether it was applied, refused, forbidden or failed, and the log of one order can be read back.

`CommandDispatcher` writes a `command_log` row for every command it handles: `APPLIED` in the command transaction, `REFUSED` after the change is rolled back, `FAILED` per failed attempt. `CommandController` writes `FORBIDDEN` for a caller without the role. A command that never gets that far, such as a REST body that breaks the contract, leaves no row ([What is not logged](../../domain/model/command-log.md#what-is-not-logged)). A row of a command that was not applied keeps the command as its payload. `GET /api/query/orders/{orderId}/commands` returns the log of one order ([Command Log](../../domain/model/command-log.md)).

Capability: [event-sourcing-and-replay](../event-sourcing-and-replay.md).
