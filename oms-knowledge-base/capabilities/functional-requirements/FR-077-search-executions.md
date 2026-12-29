---
type: Requirement
title: "Search executions"
description: "Fills can be searched by order, instrument, quantity, time and status, newest first, page by page."
tags: [functional, query, fills, search, paging]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-077"
priority: "must"
implementation: "implemented"
capability: "/capabilities/order-query.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/ExecutionQueryService.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/ExecutionSpecifications.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ExecutionSearchIntegrationTest.java"
---
# Search executions

Fills can be searched by order, instrument, quantity, time and status, newest first, page by page.

- **Given** stored executions,
- **when** a reader filters them by order, symbol, quantity, time or status,
- **then** the matching ones are returned, newest first, in pages.

The filters and paging rules are in [Query Engine](../../framework/query-engine.md).

Capability: [order-query](../order-query.md).
