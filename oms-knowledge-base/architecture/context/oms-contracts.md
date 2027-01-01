---
aliases: [architecture/oms-contracts]
type: Component
title: "oms-contracts"
description: "The library with the only copy of the OpenAPI specs and Avro schemas: what each file defines, which model packages are generated, which service uses what, and the checks that protect compatibility."
tags: [component, contracts, library, openapi, avro, schema-registry]
status: stable
updated: "2027-01-01T11:32:01Z"
component: "oms-contracts"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-contracts/build.gradle"
  - resource: "repo:oms-contracts/src/main/openapi/oms-cmd-api.yml"
  - resource: "repo:oms-contracts/src/main/openapi/oms-query-api.yml"
  - resource: "repo:oms-contracts/src/main/openapi/oms-marketdata-api.yml"
  - resource: "repo:oms-contracts/src/main/openapi/oms-simulator-api.yml"
  - resource: "repo:oms-contracts/src/main/avro/CommandHeader.avsc"
  - resource: "repo:oms-contracts/src/test/java/org/omslab/common/contracts/CommandCompatibilityTest.java"
relations:
  decidedBy: [ADR-001]
---
# oms-contracts

oms-contracts is a plain Java library with every contract that two OMS modules share: REST APIs,
commands and Kafka messages. It is not a service. Why there is one module for all of them is in
[ADR-001](../decisions/ADR-001-contracts-module.md); how to change a contract is in
[OpenAPI Contracts](../patterns/contract-first-codegen.md).

## Contract files

| File in `src/main` | Defines | Described in |
|---|---|---|
| `openapi/oms-cmd-api.yml` | the command endpoint and the redrive operations | [Command API](../../domain/interfaces/command-api.md) |
| `openapi/oms-query-api.yml` | order, execution and history reads, the admin views | [Query API](../../domain/interfaces/query-api.md) |
| `openapi/oms-marketdata-api.yml` | instrument search, the whole instrument listing, and quotes | [Market Data API](../../domain/interfaces/market-data-api.md) |
| `openapi/oms-simulator-api.yml` | instructions that tell the simulated venue how to answer an order | [Exchange Simulator](exchange-simulator.md#45-instructions-for-one-order) |
| `openapi/schema.yml` | types that the specs share | |
| `avro/*Cmd.avsc`, `avro/CommandHeader.avsc` | the commands on the topic `commands` | [Message API](../../domain/interfaces/message-api.md) |
| `avro/OrderMessage.avsc`, `Execution.avsc`, `OrderExecution.avsc` | the published events | [Message API](../../domain/interfaces/message-api.md) |

The four quote schemas (`Quote.avsc`, `QuoteRequest.avsc` and their commands) have no user yet
([Quotes](../../capabilities/quotes.md)).

## What the library publishes

- **Models generated from OpenAPI:** `org.omslab.common.model.cmd`, `.query`, `.marketdata` and `.simulator`.
- **Models generated from Avro:** `org.omslab.common.model.msg`.
- **The files themselves**, under `META-INF/oms-contracts/` in the jar. oms-core, oms-price-service,
  oms-exchange-simulator and oms-ui generate their own API interfaces from them; the library holds models only.
- **Test fixtures:** `filters/filter-cases.json`, with which oms-core and the streaming service prove
  that they read filters the same way.

Every consumer includes the module in its composite build, so a module still builds alone.

## Compatibility checks

`./gradlew check` in oms-contracts runs:
- the compatibility tests (`CommandCompatibilityTest`, `OrderMessageCompatibilityTest`,
  `ExecutionCompatibilityTest`, `OrderExecutionCompatibilityTest`), which compare the Avro schemas with
  a frozen copy;
- `verifyContracts`, which fails when a service keeps a contract file of its own;
- `verifyBuildHygiene`, described in [OpenAPI Contracts](../patterns/contract-first-codegen.md).

`./gradlew registerSchemas -PregistryUrl=<url>` registers the schemas in a Schema Registry: one
subject per command record and one per event topic. In the compose stack the producers register their
schemas themselves.

## Known gaps of the contract checks

- Breaking changes of the OpenAPI specs are not detected
  ([TD-31](../technical-debt/technical-debt-register.md#open-debt)).
- `verifyContracts` does not look into `oms-price-service`.
