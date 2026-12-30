---
aliases: [domain/order-quantities, domain/concepts/order-quantity-calculations, oms-concepts/order-quantity-calculations]
type: Domain Concept
title: "Order Quantities"
description: "How orderQty, cumQty, leavesQty, placeQty, notional and avgPx are calculated and how each event changes them: create, fill, cancel, reject, expiry, replace, bust and correction."
tags: [quantities, fills, average-price]
status: stable
updated: "2026-12-28T22:59:45Z"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/tasks/SetOrderStateTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/tasks/CalculateOrderQuantitiesTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/tasks/ApplyExecutionLifecycleTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/Notional.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/tasks/ApplyLifecycleActionTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/tree/ParentEffects.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/command/tasks/SetOrderStateTaskTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/execution/tasks/CalculateOrderQuantitiesTaskTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/execution/NotionalTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/tree/ParentEffectsTest.java"
relations:
  specifies: [/capabilities/execution-processing.md, /capabilities/client-order-working.md]
---
# Order Quantities

The quantity fields say how much of an order is asked for, executed, open and placed. The OMS computes all of them
itself and never takes them from a venue.

## Quantity fields: orderQty, cumQty, leavesQty

| Field | FIX tag | Meaning |
|---|---|---|
| `orderQty` | 38 | Quantity ordered. Only a replace changes it |
| `cumQty` | 14 | Quantity executed so far |
| `leavesQty` | 151 | Quantity still open: `orderQty` − `cumQty` while the order works, 0 when it is finished |
| `placeQty` | none | Client order only: quantity given to its market orders |
| `notional` | none | Sum of `lastQty` × `lastPx` over the applied fills. Not in any message or API model |
| `avgPx` | 6 | `notional` / `cumQty`; null while nothing is executed |
| `pendingOrderQty` | none | Quantity that a pending replace asks for |
| `allocQty` | none | Not maintained: nothing sets it |

## Changes per event: fill, cancel, replace, bust

These rules apply to one market order.

| Event | `cumQty` | `leavesQty` | Other |
|---|---|---|---|
| Created | 0 | `orderQty`: the whole quantity is open | |
| Fill applied | + `lastQty` | `orderQty` − `cumQty` | `notional` + `lastQty` × `lastPx` |
| Cancel, reject, expiry, close | unchanged: what traded stays traded | 0 | |
| Replace requested | unchanged | unchanged | `pendingOrderQty` set |
| Replace confirmed | unchanged | new `orderQty` − `cumQty` | `orderQty` = `pendingOrderQty` |
| Bust or whack | − `lastQty` of the fill | recomputed; stays 0 in CXL, REJ, EXP and CLOSED | `notional` − the fill's part |
| Correction | − old + new `lastQty` | recomputed; stays 0 in CXL, REJ, EXP and CLOSED | `notional` − old + new part |

- **A fill that would make `cumQty` exceed `orderQty` is refused.** So is such a correction.
- **A replace below `cumQty` is refused.** At exactly `cumQty`, a LIVE order becomes FILLED.

## Quantities of a client order

A client order starts with `placeQty` 0. Its `cumQty`, `notional` and `avgPx` are the totals of its market orders,
and `placeQty` follows placements, returned quantity and replaces. The rules and an example are on
[Order Tree Handling](../concepts/order-tree.md#quantities-across-the-tree).

## Precision and rounding

- Quantities and prices are `BigDecimal`, `NUMERIC(18,8)` in the database and `decimal(18,8)` on the wire: at most
  10 integer and 8 decimal digits.
- `cumQty` and `leavesQty` are never rounded. `CalculateOrderQuantitiesTask` uses `RoundingMode.UNNECESSARY`, so a
  rounding error fails instead of changing a quantity.
- `notional` is exact, `NUMERIC(38,16)`. It is a running sum: no stored execution is read again.
- `avgPx` is rounded to 8 decimals with HALF_EVEN (`Notional`).

## Worked example of an average price

An order buys 1,000.

| Fill | `cumQty` | `leavesQty` | `notional` | `avgPx` |
|---|---|---|---|---|
| 300 @ 100.00 | 300 | 700 | 30,000 | 100.00 |
| 150 @ 100.50 | 450 | 550 | 45,075 | 100.16666667 |
| 50 @ 101.00 | 500 | 500 | 50,125 | 100.25 |

## Related

[Order](order.md), [Execution](execution.md), [Order State](order-state.md),
[Execution Reporting](../concepts/execution-reporting.md)
