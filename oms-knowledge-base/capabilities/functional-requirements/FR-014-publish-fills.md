---
aliases: [functional-requirements/FR-014-publish-fills]
type: Requirement
title: "Publish fills with the resulting position"
description: "Each applied fill stages the execution and the updated order for publication, carrying the fill and the resulting cumQty and leavesQty."
tags: [functional, execution-processing, fill, publication, oms_executions]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-014"
priority: "must"
implementation: "implemented"
capability: "/capabilities/execution-processing.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/tasks/PublishExecutionEventTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderEventAppender.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EventSourcingIntegrationTest.java"
---
# Publish fills with the resulting position

A fill is staged in the outbox and published on `oms_executions`, the updated order on `oms_orders`, and
the fill together with the order after it on `oms_order_executions`
([Message API](../../domain/interfaces/message-api.md)).

Capability: [execution-processing](../execution-processing.md).
