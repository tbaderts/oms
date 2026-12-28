---
aliases: [functional-requirements/FR-018-search-orders]
type: Requirement
title: "Search orders with dynamic filters"
description: "The query API returns orders matching field filters (equality, like, ranges, one of) with paging; invalid filter values are ignored rather than failing."
tags: [functional, order-query]
status: draft
updated: "2026-12-28T11:47:37Z"
id: "FR-018"
priority: "must"
implementation: "partial"
capability: "/capabilities/order-query.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/QueryController.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderQueryService.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderSpecifications.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderSpecificationsIntegrationTest.java"
---
# Search orders with dynamic filters

Served by `GET /api/query/search` ([Query API](../../domain/interfaces/query-api.md)).

An enum field also takes a list of values, `state__in=NEW,UNACK,LIVE` (SPEC-0175). Every kind of condition is tested on
PostgreSQL with the cases that the live filter is tested with (`FilterCasesIntegrationTest`).

**Partial**: built, but going to a later page by its number is untested for orders.

Capability: [order-query](../order-query.md).
