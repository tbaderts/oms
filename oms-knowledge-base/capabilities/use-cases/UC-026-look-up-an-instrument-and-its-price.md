---
type: Use Case
title: "Look up an instrument and its price"
description: "A trader finds an instrument by name or symbol, sees its price and whether the OMS accepts orders for it."
tags: [use-case, symbol-search, quote, market-data]
status: stable
updated: "2026-12-28T23:16:14Z"
id: "UC-026"
actors: [/capabilities/actors/trader.md]
capability: "/capabilities/market-and-reference-data.md"
---
# UC-026 Look up an instrument and its price

A trader finds an instrument by name or symbol, sees its price and whether the OMS accepts orders for it.

Capability: [market-and-reference-data](../market-and-reference-data.md). Actors: [Trader](../actors/trader.md).

## Preconditions

- The price service runs.

## Main Flow

1. The trader types a part of the symbol or name.
2. The UI shows matches from the local list and marks those the OMS does not trade.
3. The trader chooses one and sees its price.

## Alternative Flows

- No live price is available: the last close is shown, with a notice when the provider could not be asked.
- Nobody has a price: a MARKET order for the instrument would be refused.

## Postconditions

- The trader knows the symbol and its price.

## Requirements

- [FR-086 Search instruments](../functional-requirements/FR-086-search-instruments.md)
- [FR-087 Quote a price, with an end-of-day fallback](../functional-requirements/FR-087-quote-a-price-with-an-end-of-day-fallback.md)
- [FR-088 Say which instruments can be traded](../functional-requirements/FR-088-say-which-instruments-can-be-traded.md)
- [FR-089 Synchronise tradable instruments with the price service](../functional-requirements/FR-089-synchronise-tradable-instruments-with-the-price-service.md)
- [FR-090 Maintain accounts and limits without a release](../functional-requirements/FR-090-maintain-accounts-and-limits-without-a-release.md)
- [NFR-026 The provider key stays in the price service](../non-functional-requirements/NFR-026-the-provider-key-stays-in-the-price-service.md)
- [NFR-027 Provider requests stay within the budget](../non-functional-requirements/NFR-027-provider-requests-stay-within-the-budget.md)
