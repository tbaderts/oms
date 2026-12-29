---
type: Requirement
title: "Provider requests stay within the budget"
description: "The price service sends no more requests to the market data provider than its daily and per-minute budget allows."
tags: [non-functional, cost, rate-limit, market-data]
status: stable
updated: "2026-12-28T22:47:40Z"
id: "NFR-027"
priority: "must"
implementation: "implemented"
capability: "/capabilities/market-and-reference-data.md"
category: "cost"
metric: "Requests to the provider per day and per minute"
target: "At most 25 a day and 5 a minute (configured defaults)"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T22:47:40Z" }
sources:
  - resource: "repo:oms-price-service/src/main/java/org/omslab/price/budget/RequestBudget.java"
  - resource: "repo:oms-price-service/src/main/java/org/omslab/price/service/PriceService.java"
  - resource: "repo:oms-price-service/src/main/java/org/omslab/price/reference/ReferenceDataRefresher.java"
  - resource: "repo:oms-price-service/src/test/java/org/omslab/price/budget/RequestBudgetTest.java"
  - resource: "repo:oms-price-service/src/test/java/org/omslab/price/api/PriceServiceApiTest.java"
---
# NFR-027 Provider requests stay within the budget

The price service sends no more requests to the market data provider than its daily and per-minute budget allows.

| Category | Metric | Target |
|---|---|---|
| cost | Requests to the provider per day and per minute | At most 25 a day and 5 a minute (configured defaults) |

## How it is met

- `PriceService` and `ReferenceDataRefresher` ask `RequestBudget` before every request. The settings are
  `PRICE_BUDGET_DAILY` and `PRICE_BUDGET_PER_MINUTE`; the day ends at midnight UTC.
- When the provider reports its rate limit, the rest of the day counts as spent.
- Without budget a quote comes from the last end-of-day close, with a notice.
- The day's use is stored in a file, so a restart does not hand out the budget again.

## How it is verified

- `RequestBudgetTest`: both limits, the reset, the restart.
- `PriceServiceApiTest`: with a spent budget, or after a rate-limit answer, no request is sent.

## Known gaps

- The budget is counted per process. Two instances with separate data folders would each spend it.

Capability: [Market and Reference Data](../market-and-reference-data.md).
