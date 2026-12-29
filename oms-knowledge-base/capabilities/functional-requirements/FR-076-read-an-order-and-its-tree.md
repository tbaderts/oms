---
type: Requirement
title: "Read an order and its tree"
description: "A reader can fetch one order by its id, or a whole order tree by the id of its root."
tags: [functional, query, order-tree, lookup]
status: stable
updated: "2026-12-28T23:20:29Z"
id: "FR-076"
priority: "must"
implementation: "implemented"
capability: "/capabilities/order-query.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/OrderQueryController.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderTreeQueryIntegrationTest.java"
---
# Read an order and its tree

A reader can fetch one order by its id, or a whole order tree by the id of its root.

- **Given** an order id, or the id of a root order,
- **when** a reader asks for the order or for its tree,
- **then** they get the order with its event version, or the root order with its descendants; an unknown id is `404`.

The tree of an order that is not a root holds only that order: use its `rootOrderId` for the whole tree. An order of an account the reader may not see also answers `404`, and is left out of a tree.

Capability: [order-query](../order-query.md).
