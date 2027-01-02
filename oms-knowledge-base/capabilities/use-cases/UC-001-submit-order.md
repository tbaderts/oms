---
type: Use Case
title: "Submit a new order"
description: "A trader or client system sends a new order to the OMS, which checks it, gives it an id and sends it towards the market."
tags: [use-case, new-order, create, order-entry]
status: stable
updated: "2027-01-02T06:10:00Z"
id: "UC-001"
actors: [/capabilities/actors/trader.md, /capabilities/actors/client-system.md]
capability: "/capabilities/order-capture.md"
---
# UC-001 Submit a new order

A trader or client system sends a new order to the OMS, which checks it, gives it an id and sends it towards the market.

Capability: [order-capture](../order-capture.md). Actors: [Trader](../actors/trader.md), [Client System](../actors/client-system.md).

## Preconditions

- The sender is signed in with the role `oms-client`, or sends over Kafka.
- The sender has a session and a client order id that is unique in it.

## Main Flow

1. The sender sends an `OrderCreateCmd` to `POST /api/command/execute` or to the `commands` topic.
2. The OMS checks the order: its fields, the instrument, the account and the account's pre-trade limits.
3. The OMS gives it an `orderId` and sets its state to UNACK.
4. The order, its first event and the outgoing message are stored in one transaction, and the command is logged as applied.
5. The relay publishes the order on `oms_orders` for the venue.

## Alternative Flows

- The order breaks a rule or a limit: it is refused with the reason (`400` over REST) and no order is stored. The command log keeps the refusal.
- The REST request breaks the contract, for example it has no `order`: `400`, and the command log has no row.
- A MARKET order cannot be priced: it is refused.
- The client order id is already used in the session: the order is refused as a duplicate. This also catches a command that is delivered twice.
- The order brings an `orderId` that a current or archived order has: the order is refused.
- The order is a client order (`leg` CLI): it becomes LIVE and stays in the OMS (UC-025).
- Processing fails for a technical reason: Kafka retries, then dead-letters the command.

## Postconditions

- The order is UNACK, its event has version 1, and it is on its way to the venue.

## Requirements

- [FR-001 Accept new orders](../functional-requirements/FR-001-accept-new-orders.md)
- [FR-002 Validate new orders](../functional-requirements/FR-002-validate-new-orders.md)
- [FR-003 Record order creation as an event](../functional-requirements/FR-003-record-order-creation.md)
- [FR-004 Reject duplicate client order ids](../functional-requirements/FR-004-reject-duplicate-client-order-id.md)
- [FR-104 Refuse a used order id](../functional-requirements/FR-104-refuse-a-used-order-id.md)
- [FR-050 Refuse commands sent against a stale version](../functional-requirements/FR-050-refuse-stale-version-commands.md)
- [FR-057 Enforce pre-trade limits per account](../functional-requirements/FR-057-enforce-pre-trade-limits.md)
- [NFR-001 Idempotent command handling](../non-functional-requirements/NFR-001-idempotent-command-handling.md)
- [NFR-015 Waits are bounded](../non-functional-requirements/NFR-015-waits-are-bounded.md)
- [NFR-016 A price outage cannot stall commands](../non-functional-requirements/NFR-016-a-price-outage-cannot-stall-commands.md)
- [NFR-024 Amounts are exact](../non-functional-requirements/NFR-024-amounts-are-exact.md)
