---
type: Use Case
title: "Request and provide quotes (planned)"
description: "A client asks for a price and the desk answers with a quote. Not built."
tags: [use-case, rfq, price-request, planned]
status: draft
updated: "2026-12-28T23:02:13Z"
id: "UC-018"
actors: [/capabilities/actors/client-system.md, /capabilities/actors/trader.md]
capability: "/capabilities/quotes.md"
---
# UC-018 Request and provide quotes (planned)

A client asks for a price and the desk answers with a quote. Not built.

Capability: [quotes](../quotes.md). Actors: [Client System](../actors/client-system.md), [Trader](../actors/trader.md).

## Preconditions

- The client may trade the instrument.

## Main Flow

1. The client sends a quote request for a quantity of an instrument.
2. The trader answers with a price that is valid for a limited time.
3. The client acts on the quote.

## Alternative Flows

- The quote runs out before the client acts on it.

## Postconditions

- The client has a price, or knows that there is none.

## Requirements

- [FR-037 Request quotes](../functional-requirements/FR-037-request-quotes.md)
- [FR-038 Provide quotes](../functional-requirements/FR-038-provide-quotes.md)
