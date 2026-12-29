---
type: Requirement
title: "Keep market orders within the client order's limit"
description: "A placement, or a price replace of a placed market order, is refused when its price is worse for the client than the client order's limit, or when a placement's order type carries no limit."
tags: [functional, client-order, limit-price, placement, replace]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-059"
priority: "must"
implementation: "implemented"
capability: "/capabilities/client-order-working.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T10:16:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/tree/ClientLimit.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/place/tasks/ValidatePlacementTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/tasks/ValidateLifecycleActionTask.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/PlacementLimitIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/MarketOrderReplaceIntegrationTest.java"
---
# Keep market orders within the client order's limit

A client order of type LIMIT or STOP_LIMIT may not be worked at a price that is worse for the client
than its limit.

| Client order's side | Allowed price |
|---|---|
| BUY, SUBSCRIBE | at most the limit |
| SELL, SELL_SHORT, REDEEM | at least the limit |

- **Placement** (`OrderPlaceCmd`): refused with `urn:oms:error:placement-refused` for a price beyond the
  limit, and for the types MARKET, MARKET_ON_CLOSE and STOP, which carry no limit.
- **Replace** (`OrderReplaceRequestCmd` on a placed market order): refused when it moves the price to one
  beyond the limit.
- **The reason** names the price, the limit and the client order. On Kafka the refusal is final.
- **The limit in force** counts: the client's price after its last completed replace.
- **Not compared:** prices of type YIELD, DISCOUNT and SPREAD. The rule on order types holds for them too.
- **Not covered:** what the venue reports. A fill beyond the limit is a fact and is booked.

Capabilities: [client-order-working](../client-order-working.md), [order-replace](../order-replace.md).
