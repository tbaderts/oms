---
aliases: [functional-requirements/FR-012-expose-reject-reason]
type: Requirement
title: "Expose the reject reason"
description: "The reject reason is published on oms_orders and returned by the query API and the metamodel."
tags: [functional, order-rejection, reject-reason, why-rejected]
status: stable
updated: "2026-12-28T23:23:17Z"
id: "FR-012"
priority: "should"
implementation: "implemented"
capability: "/capabilities/order-rejection.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/mapper/OrderMessageMapper.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/MetamodelService.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/005-order-reject-reason.yaml"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ExchangeWorkflowIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/MetamodelServiceTest.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/service/KafkaEventStreamProvider.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/client/OmsQueryClient.java"
  - resource: "repo:oms-streaming-service/src/test/java/org/omslab/streaming/service/SnapshotFieldsTest.java"
---
# Expose the reject reason

`rejectReason` is stored on the order, published in the `OrderMessage` on `oms_orders`, returned by the
query API and listed in the order metamodel. The trade blotter gets it in the snapshot and in every
live update.

It holds only the latest refusal, and a new cancel or replace request clears it, except a client
order's replace that applies at once. The order's notices also keep the earlier
refusals, up to 50 notices ([FR-079](FR-079-keep-notices-on-an-order.md)).

Capability: [order-rejection](../order-rejection.md).
