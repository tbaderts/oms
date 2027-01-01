---
aliases: [oms-framework/openapi-contracts]
type: Pattern
title: "Contract-first Code Generation"
description: "How an API or message change flows from the OpenAPI and Avro sources in oms-contracts to generated models and interfaces, and the rules that keep every consumer compatible."
tags: [pattern, openapi, avro, contracts, code-generation]
status: stable
updated: "2027-01-01T11:32:01Z"
sources:
  - resource: "repo:oms-contracts/build.gradle"
  - resource: "repo:oms-core/build.gradle"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/CommandController.java"
  - resource: "repo:oms-contracts/src/test/java/org/omslab/common/contracts/CommandCompatibilityTest.java"
relations:
  decidedBy: [ADR-001]
---
# Contract-first Code Generation

**Use this pattern for every change to an API or a message.** The specification is written first.
Code is generated from it, and nobody hand-writes a model the specification describes (policies
P-01 to P-04 in `specs/policies/architecture-policies.md`). Decision:
[ADR-001 One Contracts Module](../decisions/ADR-001-contracts-module.md).

## Where things live

| What | Source | Generated into | By |
|---|---|---|---|
| Command API models | `oms-contracts/src/main/openapi/oms-cmd-api.yml` (+ `schema.yml`) | `org.omslab.common.model.cmd` | oms-contracts `openApiGenerateCmdModels` |
| Query API models | `oms-contracts/src/main/openapi/oms-query-api.yml` (+ `schema.yml`) | `org.omslab.common.model.query` | oms-contracts `openApiGenerateQueryModels` |
| Market data models | `oms-contracts/src/main/openapi/oms-marketdata-api.yml` | `org.omslab.common.model.marketdata` | oms-contracts `openApiGenerateMarketDataModels` |
| Simulator control models | `oms-contracts/src/main/openapi/oms-simulator-api.yml` | `org.omslab.common.model.simulator` | oms-contracts `openApiGenerateSimulatorModels` |
| Avro message classes | `oms-contracts/src/main/avro/*.avsc` | `org.omslab.common.model.msg` | the Avro Gradle plugin in oms-contracts |
| API interfaces (`ExecuteApi`, `SearchApi`, `OrdersApi`, `ExecutionsApi`, `AdminApi`, `RedriveApi`, `InstrumentsApi`, `MeApi`) | the same two OpenAPI files | `oms-core/build/generated/` (`org.omslab.common.api`) | oms-core `openApiGenerateCmd`, `openApiGenerateQuery` |
| `MarketDataApi` | `oms-marketdata-api.yml` | `build/generated/` of oms-price-service and oms-ui | `openApiGenerateMarketData` in each |
| `VenueInstructionsApi` | `oms-simulator-api.yml` | `oms-exchange-simulator/build/generated/` | oms-exchange-simulator `openApiGenerateSimulator` |

- oms-contracts publishes the models as a jar. Every service includes it in its composite build,
  so a service still builds on its own.
- A module generates only the API interfaces it implements. oms-core: `CommandController implements
  ExecuteApi`, `QueryController implements SearchApi`, `OrderQueryController implements OrdersApi`,
  `ExecutionQueryController implements ExecutionsApi`, `AdminController implements AdminApi`,
  `RedriveController implements RedriveApi`, `InstrumentQueryController implements InstrumentsApi` and
  `UserQueryController implements MeApi`. oms-price-service and oms-ui: `MarketDataController
  implements MarketDataApi`. oms-exchange-simulator:
  `VenueInstructionController implements VenueInstructionsApi`. The streaming service generates nothing.
- A service module never has its own `src/main/openapi` or `src/main/avro`.
  `./gradlew check` in oms-contracts (`verifyContracts`) fails if one appears
  in oms-core, the streaming service, the simulator or oms-ui. It does not check oms-price-service.

## Generator settings

Both generators use the OpenAPI `spring` generator with `interfaceOnly`, `skipDefaultInterface`,
`enumPropertyNaming: original` (enum constants keep the spelling of the spec) and
`modelNameSuffix: ""`. Models carry `@SuperBuilder` and `@Jacksonized` (Lombok), so they build
fluently and deserialize with Jackson 3. Generated code is never edited (P-03); change the
specification or the generator options instead.

**Build a model with its builder or setters, not with the required-args constructor.** For a model that
extends another, such as every command, that constructor takes the required fields the model inherits
and drops them, all but `type`: `new OrderAcceptCmd("ORD-1", "OrderAcceptCmd", "C-1")` has no
`commandId`.

The `spring` generator needs the option `useSpringBoot4: "true"`. `verifyBuildHygiene`, part of `./gradlew check` in oms-contracts, fails on a module build
that misses the option or sets `useSpringBoot3`, that uses the deprecated `buildDir`, or that keeps a `test.*` file in
`src/main/resources`.

## Kafka messages: Avro only

Every Kafka record is Avro; no topic uses Protobuf or JSON. Each command is a record of its own that starts with
the shared `CommandHeader`, and there is no envelope. So each command has its own subject in the Schema
Registry (`commands-org.omslab.common.model.msg.<Command>`) and evolves alone. An event topic has one subject,
`<topic>-value` ([Message API](../../domain/interfaces/message-api.md#subjects-and-registration)).

## Making a change

1. Edit the OpenAPI file or the `.avsc` in `oms-contracts/src/main/`. Keep it backward compatible
   (P-04): add optional fields with defaults, never rename or remove. A breaking change needs a
   new version and a policy exception in the ticket's design.
2. Regenerate and test the contracts: `cd oms-contracts && ./gradlew build`. The contract tests
   (`CommandCompatibilityTest`, `ExecutionCompatibilityTest`, `DecimalPrecisionContractTest`, …)
   check compatibility and precision rules. After changing a schema embedded in another, do a
   clean build: incremental Avro generation can leave stale embedded schemas.
3. Regenerate the API interfaces: `cd oms-core && ./gradlew openApiGenerateCmd openApiGenerateQuery`.
4. Map between generated models and entities with MapStruct (`oms-core/.../mapper`), never by hand.
5. Before deploying a new or changed Avro schema, register it: `./gradlew registerSchemas -PregistryUrl=…`.
   The services run with `auto.register.schemas=false` and look up exactly the schema they were built with
   ([Message API](../../domain/interfaces/message-api.md#subjects-and-registration)).

## Related

- Interfaces as documented contracts: [Command API](../../domain/interfaces/command-api.md),
  [Query API](../../domain/interfaces/query-api.md), [Message API](../../domain/interfaces/message-api.md).

## Known gap

A breaking change of an OpenAPI file is not detected automatically; the compatibility tests cover Avro only
([TD-31](../technical-debt/technical-debt-register.md),
[NFR-010](../../capabilities/non-functional-requirements/NFR-010-contract-compatibility.md)).
