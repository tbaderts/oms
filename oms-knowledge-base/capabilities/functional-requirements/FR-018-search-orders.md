---
aliases: [functional-requirements/FR-018-search-orders]
type: Requirement
title: "Search orders with dynamic filters"
description: "The query API returns orders matching field filters (equality, like, ranges, one of) with paging; invalid filter values are ignored rather than failing."
tags: [functional, order-query, search, filter, paging, find-orders]
status: stable
updated: "2026-12-28T23:10:26Z"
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
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/FilterCasesIntegrationTest.java"
---
# Search orders with dynamic filters

`GET /api/query/search` finds orders by conditions on their fields, page by page. An enum field also
takes a list of values, such as `state__in=NEW,UNACK,LIVE`. The operators are in
[Query Engine](../../framework/query-engine.md).

**Partial:** it is built, but no test reads a later page of orders by its number.

**Gap:** a filter with a value that cannot be read is ignored, not refused. A mistyped `state=LIEV` returns every
order the caller may see. In a list, an unknown value matches nothing.

Capability: [order-query](../order-query.md).
