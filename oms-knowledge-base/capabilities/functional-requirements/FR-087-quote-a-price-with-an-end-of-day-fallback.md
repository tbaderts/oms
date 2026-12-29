---
type: Requirement
title: "Quote a price, with an end-of-day fallback"
description: "A price request answers with a live or recently cached price, or with the last close when no live price is available."
tags: [functional, market-data, price, quote, closing-price]
status: stable
updated: "2026-12-28T23:11:09Z"
id: "FR-087"
priority: "must"
implementation: "implemented"
capability: "/capabilities/market-and-reference-data.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-price-service/src/main/java/org/omslab/price/service/PriceService.java"
  - resource: "repo:oms-price-service/src/main/java/org/omslab/price/eod/EndOfDayStore.java"
  - resource: "repo:oms-price-service/src/test/java/org/omslab/price/service/PriceServiceTest.java"
  - resource: "repo:oms-price-service/src/test/java/org/omslab/price/eod/EndOfDayStoreTest.java"
---
# Quote a price, with an end-of-day fallback

A price request answers with a live or recently cached price, or with the last close when no live price is available.

- **Given** a symbol with a known price,
- **when** its quote is requested,
- **then** the live or cached price is returned, or the last close, with a notice when the provider could not be asked or did not answer.

The close of a symbol that the provider does not list or quote comes without that notice. A symbol that has neither price is `404`. How a quote is answered is in [Price Service](../../architecture/context/price-service.md).

Capability: [market-and-reference-data](../market-and-reference-data.md).
