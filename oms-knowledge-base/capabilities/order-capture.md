---
type: Capability
title: "Order Capture"
description: "Taking a new order into the OMS: checking its fields, instrument, account and pre-trade limits (fat-finger and credit check), giving it an id and recording it."
tags: [order-capture, new-order, order-validation, pre-trade-limits, fat-finger]
status: stable
updated: "2027-01-02T06:10:00Z"
maturity: "implemented"
commands: ["OrderCreateCmd"]
features: ["openapi:/execute"]
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/OrderCreateCommandProcessor.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/validation/OrderRules.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/CommandController.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/CommandListener.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderLifecycleIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderValidationIntegrationTest.java"
---
# Order Capture

The OMS takes responsibility for an order when it accepts an `OrderCreateCmd`, over REST or from the
`commands` topic.

## How a new order is captured

One transaction does all of this, or nothing:

1. **Check** the order rules, then the pre-trade limits of the account. The first rule that fails refuses
   the order with a reason.
2. **Identify** it: an OMS `orderId`, unless the create brings an unused one, and the root of its order tree.
3. **Set the start values:** the state, `leavesQty` = `orderQty`, and the time at which the order expires.
4. **Record** the order, its first event and the message for Kafka.

The sender gets the `orderId`. A repeated create, with the same session and `clOrdId`, is refused as a
duplicate and does no harm. An order may be sent at any time of day; a day order sent after its
venue's end of day (17:00 in New York, an hour after the market closes) expires at the end of the next session.

### Client orders and market orders

The field `leg` decides what becomes of a new order.

| `leg` | Order | First state | Next |
|---|---|---|---|
| `MKT`, or none | market order | UNACK | published for the venue, which accepts or rejects it |
| `CLI` | client order | LIVE | stays in the OMS until a trader places market orders from it |

Placing, and how fills roll up, is [Working Client Orders](client-order-working.md). A market order cannot be
created directly under a client order: the rule `no-market-order-under-client-order` refuses it.

## Actors and use cases of order capture

- [UC-001 Submit a new order](use-cases/UC-001-submit-order.md): [Trader](actors/trader.md), [Client System](actors/client-system.md)

## Requirements of order capture

- [FR-001 Accept new orders](functional-requirements/FR-001-accept-new-orders.md)
- [FR-002 Validate new orders](functional-requirements/FR-002-validate-new-orders.md)
- [FR-057 Enforce pre-trade limits per account](functional-requirements/FR-057-enforce-pre-trade-limits.md)
- [FR-003 Record order creation as an event](functional-requirements/FR-003-record-order-creation.md)
- [FR-004 Reject duplicate client order ids](functional-requirements/FR-004-reject-duplicate-client-order-id.md)
- [FR-104 Refuse a used order id](functional-requirements/FR-104-refuse-a-used-order-id.md)
- [FR-050 Refuse commands sent against a stale version](functional-requirements/FR-050-refuse-stale-version-commands.md)
- [NFR-001 Idempotent command handling](non-functional-requirements/NFR-001-idempotent-command-handling.md)
- [NFR-015 Waits are bounded](non-functional-requirements/NFR-015-waits-are-bounded.md)
- [NFR-016 A price outage cannot stall commands](non-functional-requirements/NFR-016-a-price-outage-cannot-stall-commands.md)
- [NFR-024 Amounts are exact](non-functional-requirements/NFR-024-amounts-are-exact.md)

## Interfaces and details of order capture

- [Command API](../domain/interfaces/command-api.md)
- [Message API](../domain/interfaces/message-api.md)
- [Order](../domain/model/order.md)
- [Validation Engine](../framework/validation-engine.md): how the order rules are declared
- [Task Orchestrator](../framework/task-orchestrator.md): the pipeline
- [Core Architecture](../framework/core-architecture.md): the path of a command
- [Error Handling](../framework/exception-handling.md)
- [Order Entry](../ui/order-entry.md): the ticket in the UI

## Known gaps of order capture

- No trading-hours check: an order is accepted while its venue is closed.
- Replacing an order does not check the pre-trade limits again (TD-25); see [Order Replace](order-replace.md).
- A create may name a parent order that does not exist; only a client order as parent is refused.
