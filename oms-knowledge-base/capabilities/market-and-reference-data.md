---
type: Capability
title: "Market and Reference Data"
description: "Finding an instrument and its price, and knowing which instruments, accounts and limits the OMS checks orders against."
tags: [instruments, symbol-search, ticker, price, quote, market-data, accounts, reference-data, tradable]
status: stable
updated: "2026-12-28T23:52:58Z"
maturity: "partial"
commands: []
features: ["openapi:/api/market-data/instruments", "openapi:/api/market-data/instruments/listing", "openapi:/api/market-data/quotes/{symbol}", "openapi:/instruments", "job:PriceSchedule", "job:InstrumentSync"]
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:15Z" }
sources:
  - resource: "repo:oms-price-service/src/main/java/org/omslab/price/service/PriceService.java"
  - resource: "repo:oms-price-service/src/main/java/org/omslab/price/reference/InstrumentCatalog.java"
  - resource: "repo:oms-price-service/src/main/java/org/omslab/price/config/PriceSchedule.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/InstrumentQueryController.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/ReferenceDataService.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/instrument/InstrumentSync.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/InstrumentSyncIntegrationTest.java"
  - resource: "repo:oms-price-service/src/test/java/org/omslab/price/service/PriceServiceTest.java"
  - resource: "repo:oms-price-service/src/test/java/org/omslab/price/reference/InstrumentCatalogTest.java"
  - resource: "repo:oms-price-service/src/test/java/org/omslab/price/api/PriceServiceApiTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/InstrumentQueryIntegrationTest.java"
relations:
  dependsOn: [/architecture/context/price-service.md]
---
# Market and Reference Data

The price service answers which instruments exist and what they cost. oms-core holds the instruments, accounts
and limits that decide whether an order is accepted.

## What the price service answers

- **Search.** A part of a symbol or name finds instruments in a local list of listings.
- **Price.** The service returns a quote from the provider, or, when it cannot ask the provider, a stored
  price with a notice that says so. The sources and the request budget are in
  [Price Service](../architecture/context/price-service.md).

The UI uses it in order entry, the simulator to fill orders, and oms-core to value MARKET orders for the
pre-trade limits.

## What oms-core checks orders against

| Data | Used for |
|---|---|
| Instruments | an order is accepted only for an active one |
| Accounts | an order is accepted only for an active one |
| Limits per account | order size, notional and open exposure ([FR-057](functional-requirements/FR-057-enforce-pre-trade-limits.md)) |

`GET /api/query/instruments` says which symbols can be traded, and order entry marks the others.

**Instruments follow the listing.** Every hour, oms-core compares its instruments with the listing that the price
service downloads daily: new symbols become tradable, and delisted ones stop being tradable
([Reference Data](../domain/model/reference-data.md#the-instrument-sync)). Accounts and limits have no such source.

## Actors and use cases of market and reference data

- [UC-026 Look up an instrument and its price](use-cases/UC-026-look-up-an-instrument-and-its-price.md): [Trader](actors/trader.md)

## Requirements of market and reference data

- [FR-086 Search instruments](functional-requirements/FR-086-search-instruments.md)
- [FR-087 Quote a price, with an end-of-day fallback](functional-requirements/FR-087-quote-a-price-with-an-end-of-day-fallback.md)
- [FR-088 Say which instruments can be traded](functional-requirements/FR-088-say-which-instruments-can-be-traded.md)
- [FR-089 Synchronise tradable instruments with the price service](functional-requirements/FR-089-synchronise-tradable-instruments-with-the-price-service.md)
- [FR-090 Maintain accounts and limits without a release](functional-requirements/FR-090-maintain-accounts-and-limits-without-a-release.md)
- [NFR-026 The provider key stays in the price service](non-functional-requirements/NFR-026-the-provider-key-stays-in-the-price-service.md)
- [NFR-027 Provider requests stay within the budget](non-functional-requirements/NFR-027-provider-requests-stay-within-the-budget.md)

## Interfaces and details of market and reference data

- [Market Data API](../domain/interfaces/market-data-api.md)
- [Query API: tradable instruments](../domain/interfaces/query-api.md#tradable-instruments)
- [Price Service](../architecture/context/price-service.md): sources, budget and files
- [Reference Data](../domain/model/reference-data.md): the tables of oms-core

## Known gaps of market and reference data

- **Accounts and limits change only by a database changelog or SQL**, and so do instruments outside the listing.
  There is no screen or API.
