---
type: Requirement
title: "Search instruments"
description: "A user finds an instrument by symbol or name from a local list, without spending a request of the market data provider."
tags: [functional, instruments, symbol-search, ticker]
status: stable
updated: "2026-12-28T23:25:34Z"
id: "FR-086"
priority: "should"
implementation: "implemented"
capability: "/capabilities/market-and-reference-data.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-price-service/src/main/java/org/omslab/price/reference/InstrumentCatalog.java"
  - resource: "repo:oms-price-service/src/main/java/org/omslab/price/reference/ReferenceDataRefresher.java"
  - resource: "repo:oms-price-service/src/test/java/org/omslab/price/reference/InstrumentCatalogTest.java"
  - resource: "repo:oms-price-service/src/test/java/org/omslab/price/api/PriceServiceApiTest.java"
---
# Search instruments

A user finds an instrument by symbol or name from a local list, without spending a request of the market data provider.

- **Given** part of a symbol or name,
- **when** a user searches,
- **then** at most 25 matches come from the local instrument list, the exact symbol first, then symbols that start with the text, and no provider request is spent.

The list is replaced once a day from the provider's US listing. Without a provider key it stays the seed of five symbols.

Capability: [market-and-reference-data](../market-and-reference-data.md).
