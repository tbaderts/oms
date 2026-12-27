---
aliases: [functional-requirements/FR-012-expose-reject-reason]
type: Requirement
title: "Expose the reject reason"
description: "The reject reason is published on oms_orders and returned by the query API and the metamodel."
tags: [functional, order-rejection]
status: draft
updated: "2026-12-27T15:04:00Z"
id: "FR-012"
priority: "should"
implementation: "implemented"
capability: "/capabilities/order-rejection.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/example/oms/mapper/OrderMessageMapper.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/MetamodelService.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/005-order-reject-reason.yaml"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/ExchangeWorkflowIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/service/MetamodelServiceTest.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/example/streaming/service/KafkaEventStreamProvider.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/example/streaming/client/OmsQueryClient.java"
---
# Expose the reject reason

Introduced by SPEC-0003: `rejectReason` is stored on the order, mapped onto `OrderMessage` and
listed in the order metamodel so the UI can show it.

The trade blotter stream carries it on every order, from the Query API snapshot as well as from
live `oms_orders` messages. Snapshot orders have had it since SPEC-0172; SPEC-0114 only prepared the way, because the
service did not read the field from the search response.

`rejectReason` holds only the latest refusal and a new cancel or replace request clears it. Since
SPEC-0094 every refusal is also appended to the order's `notices` (`VENUE_REJECT`, `CANCEL_REJECT`,
`REPLACE_REJECT`), which are never cleared, so the order keeps the whole history. See
[Order](../../domain/model/order.md#notices-spec-0094).

Capability: [order-rejection](../order-rejection.md).
