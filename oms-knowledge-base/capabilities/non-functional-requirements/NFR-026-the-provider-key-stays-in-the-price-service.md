---
type: Requirement
title: "The provider key stays in the price service"
description: "Only the price service holds the market data provider's API key, and no response or log line shows it."
tags: [non-functional, security, secrets, market-data]
status: stable
updated: "2026-12-28T23:25:34Z"
id: "NFR-026"
priority: "must"
implementation: "implemented"
capability: "/capabilities/market-and-reference-data.md"
category: "security"
metric: "Other services that hold the key; responses and log lines that show it"
target: "0; 0"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T22:47:40Z" }
sources:
  - resource: "repo:oms-price-service/src/main/java/org/omslab/price/provider/AlphaVantageProvider.java"
  - resource: "repo:oms-price-service/src/main/resources/application.yml"
  - resource: "repo:oms-price-service/src/test/java/org/omslab/price/api/PriceServiceApiTest.java"
  - resource: "repo:oms-price-service/src/test/java/org/omslab/price/ComposeEnvironmentTest.java"
  - resource: "repo:oms-ui/src/test/java/org/omslab/ui/marketdata/ConfigurationHasNoProviderKeyTest.java"
---
# NFR-026 The provider key stays in the price service

Only the price service holds the market data provider's API key, and no response or log line shows it.

| Category | Metric | Target |
|---|---|---|
| security | Other services that hold the key; responses and log lines that show it | 0; 0 |

## How it is met

The key comes from the environment variable `ALPHAVANTAGE_API_KEY`. `AlphaVantageProvider` puts it into the request to the
provider and logs only the function, the duration and the kind of failure. The UI, oms-core and the simulator ask the
price service instead of the provider.

## How it is verified

- `PriceServiceApiTest#keyAppearsInNoResponseOrLogLine`: normal, rate-limited and unknown quotes, metrics and health.
- `ComposeEnvironmentTest`: in `docker-compose.yml` only the price service gets the variable.
- `ConfigurationHasNoProviderKeyTest`: oms-ui and the simulator have no provider setting.

Capability: [Market and Reference Data](../market-and-reference-data.md).
