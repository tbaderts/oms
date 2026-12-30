---
type: architecture
title: Build and Shared Contracts
description: How the OMS Gradle composite build is assembled and how oms-contracts owns every OpenAPI spec and Avro schema, generates the shared models, registers schemas and guards compatibility.
tags: [build, gradle, contracts, openapi, avro, schema-registry, codegen]
verified:
  - by: openwiki/0.11.0
    at: 2026-12-30T17:27:07.520Z
sources:
  - id: openwiki-source-18fdeaac7d12c7b7f20e3a74
    resource: repo://build.gradle
  - id: openwiki-source-a2371d6362e5db4bc834ad03
    resource: repo://CLAUDE.md
  - id: openwiki-source-9178d2a6c4e092249af654c9
    resource: repo://oms-contracts/build.gradle
  - id: openwiki-source-1bf403beb1855227e2e51176
    resource: repo://oms-contracts/README.md
  - id: openwiki-source-80455826718d116796c8931b
    resource: repo://oms-contracts/src/main/avro/Execution.avsc
  - id: openwiki-source-3a07fa411a09056086c4b32b
    resource: repo://oms-contracts/src/main/avro/OrderMessage.avsc
  - id: openwiki-source-3e604f983856116751c8776a
    resource: repo://oms-contracts/src/main/avro/Quote.avsc
  - id: openwiki-source-54844e2aeac476e659c6c9e9
    resource: repo://oms-contracts/src/main/avro/QuoteCreateCmd.avsc
  - id: openwiki-source-09ba227fa012697905041d71
    resource: repo://oms-contracts/src/main/avro/QuoteRequest.avsc
  - id: openwiki-source-5eb4936130b48d2a3f18592a
    resource: repo://oms-contracts/src/main/avro/QuoteRequestCreateCmd.avsc
  - id: openwiki-source-fc3e80f863835d4d7331dc3b
    resource: repo://oms-contracts/src/main/openapi/oms-cmd-api.yml
  - id: openwiki-source-f1635bed3da682a2783fadf6
    resource: repo://oms-contracts/src/main/openapi/oms-query-api.yml
  - id: openwiki-source-3c477eece867c5bf5d7d3247
    resource: repo://oms-contracts/src/registry/java/org/omslab/common/contracts/registry/SchemaRegistrar.java
  - id: openwiki-source-d5a8efbdd4890085f1520b63
    resource: repo://oms-contracts/src/test/java/org/omslab/common/contracts/CommandCompatibilityTest.java
  - id: openwiki-source-011c34ca9124d9c2fd87fdcf
    resource: repo://oms-contracts/src/test/java/org/omslab/common/contracts/OrderMessageCompatibilityTest.java
  - id: openwiki-source-4fd66d5df956f91216f91f0b
    resource: repo://oms-contracts/src/test/java/org/omslab/common/contracts/StringLengthContractTest.java
  - id: openwiki-source-061675d0f9dae6c8c7518136
    resource: repo://oms-contracts/src/test/resources/compat/commands/OrderPlaceCmd.json
  - id: openwiki-source-3f0cc136d8445fa6465b15ad
    resource: repo://oms-core/build.gradle
  - id: openwiki-source-53880cf760903c7540ed8ddf
    resource: repo://oms-core/settings.gradle
  - id: openwiki-source-c84bacfe40a9ab234dc56ff0
    resource: repo://oms-core/src/main/java/org/omslab/common/util/JsonHelper.java
  - id: openwiki-source-ed1e667fbdc50144ae4c72ac
    resource: repo://oms-core/src/main/java/org/omslab/core/mapper/CommandJsonConverter.java
  - id: openwiki-source-80b381c4325f3e0bfdfa3866
    resource: repo://oms-core/src/main/resources/db/changelog/db.changelog-master.yaml
  - id: openwiki-source-28ef12a85522c2b447d34996
    resource: repo://oms-price-service/build.gradle
  - id: openwiki-source-27af4f4a9085b6eac555cc04
    resource: repo://oms-ui/build.gradle
  - id: openwiki-source-12eccab9eb2d86aae390f578
    resource: repo://settings.gradle
generated: { by: "openwiki/0.11.0", at: "2026-12-30T17:27:07.520Z" }
---

# Build and Shared Contracts

The repository is a **Gradle composite build**. Each module is an independent Gradle build with its own
wrapper, and all cross-service contracts live in one library module, `oms-contracts`. The design goal
is that a contract can only be edited in one place, and every service picks the change up on its next
compile.

## Composite build

The root [`settings.gradle`](../../settings.gradle) does not declare subprojects. It runs
`includeBuild` on each module: the two libraries `oms-contracts` and `oms-kafka-errors`
(SPEC-0107), then `oms-core`, `oms-streaming-service`, `oms-exchange-simulator`, `oms-ui` and
`oms-price-service`. The root
[`build.gradle`](../../build.gradle) registers aggregate tasks that fan out to the included builds:

| Task | Effect |
|---|---|
| `cleanAll` | `:clean` in every included build (root `clean` depends on it) |
| `buildAll` | `:assemble` and `:test`: compile, package and run the unit tests, without Docker (root `build` depends on it) |
| `checkAll` | `:check`: every test, including oms-core's integration tests, which need Docker |
| `testAll` | `:test` in every included build |
| `bootJarAll` | `:bootJar` in every included build except the two plain libraries |

The split between `buildAll` and `checkAll` keeps the everyday build short (SPEC-0091). Root `build`
does not run the integration tests; run `checkAll` for everything.

Every service module also has `includeBuild('../oms-contracts')` in its own `settings.gradle`, so
`cd <module> && ./gradlew build` works standalone. The services depend on the coordinate
`org.omslab:oms-contracts`, which Gradle substitutes with the included build. The three services
that consume Kafka (`oms-core`, `oms-streaming-service`, `oms-exchange-simulator`) include and use
`org.omslab:oms-kafka-errors` in the same way; see
[Kafka Error Policy](../integrations/kafka-error-policy-and-dead-letters.md).

```mermaid
flowchart LR
  subgraph contracts["oms-contracts (java-library)"]
    specs["src/main/openapi oms-cmd-api.yml, oms-query-api.yml, oms-marketdata-api.yml, schema.yml"]
    avsc["src/main/avro *.avsc"]
    models["Generated models model.cmd / model.query / model.marketdata / model.msg"]
    reg["SchemaRegistrar (registry source set)"]
  end
  core["oms-core"]:::container
  stream["oms-streaming-service"]:::container
  sim["oms-exchange-simulator"]:::container
  price["oms-price-service"]:::container
  ui["oms-ui"]:::container
  sr["Schema Registry"]:::ext

  specs --"openApiGenerate (models only)" --> models
  avsc --"Avro plugin" --> models
  models --"jar: org.omslab:oms-contracts" --> core & stream & sim & price & ui
  specs --"openApiGenerateCmd / Query (ExecuteApi, RedriveApi, SearchApi)" --> core
  specs --"marketdata API interface" --> price & ui
  reg --"HTTP: registerSchemas" --> sr

  classDef container fill:#438dd5,stroke:#2e6295,color:#fff
  classDef ext fill:#8a8a8a,stroke:#6b6b6b,color:#fff
```

Models flow out of one place as a jar. Only the services that *serve* an API generate an
interface from the same spec files, so no service ever holds a second copy of a contract.

## What oms-contracts owns

```text
oms-contracts/
  src/main/openapi/   oms-cmd-api.yml, oms-query-api.yml, oms-marketdata-api.yml, schema.yml
  src/main/avro/      *.avsc  (namespace org.omslab.common.model.msg)
  src/registry/java/  SchemaRegistrar (own source set, not in the published jar)
  src/test/java/      schema and compatibility tests
  src/testFixtures/   filter cases that oms-core and oms-streaming-service both test (SPEC-0170)
```

### Commands in the contract

The command API (`POST /api/command/execute`) takes one polymorphic `Command`, discriminated by
`type`. The same commands exist as Avro records for the `commands` topic, each starting with the
shared `CommandHeader` (SPEC-0025):

| Group | Commands |
|---|---|
| Create and venue answers | `OrderCreateCmd`, `OrderAcceptCmd`, `OrderRejectCmd`, `ExecutionCreateCmd` |
| Cancel | `OrderCancelRequestCmd`, `OrderCancelCmd`, `OrderCancelRejectCmd` |
| End of life | `OrderExpireCmd`, `OrderCloseCmd` |
| Order trees (SPEC-0022) | `OrderPlaceCmd`: place a market order for part of a client order |
| Replace (SPEC-0023) | `OrderReplaceRequestCmd` (new `orderQty` and/or `price`), `OrderReplaceCmd` (venue confirms) |
| Execution lifecycle (SPEC-0030) | `ExecutionBustCmd`, `ExecutionWhackCmd`, `ExecutionCorrectCmd` |

Over REST every command except `OrderCreateCmd` must carry a `commandId` (SPEC-0145), and every
string has a `maxLength`, that of its database column (SPEC-0150). The command API is at version
3.11.0. It also holds two operator endpoints, tagged `Redrive`: one for a parked outbox row, one for
a dead-lettered command (SPEC-0099).

Published records grow by optional fields with `default: null`, so old readers and writers keep
working:

- `OrderMessage`: `leg`, `placeQty`, `avgPx`, `pendingOrderQty` and `pendingPrice`, from the
  order-tree and replace work, and `notices`, what the OMS recorded about the order (SPEC-0094).
- `Execution` and `OrderExecution`: `execRefId` (FIX ExecRefID 19), the execution a bust or
  correction refers to.
- `Execution`: `account`, so that consumers can filter fills by account without reading orders
  (SPEC-0105), and `stored`, the values a busted or corrected fill was stored with (SPEC-0170).

The query API (version 3.7.0) serves the order and execution searches, one order, its tree, its
events and its commands, plus `/instruments` (SPEC-0102), `/me` (what the caller may do, SPEC-0130)
and the read-only `/admin` views of outbox and dead letters.

It is a `java-library`, not a Spring Boot application. It imports the Spring Boot BOM only for
version alignment. The dependencies that appear on the generated models' public surface (Avro,
swagger annotations, jackson-databind-nullable, Jakarta validation, `spring-core`/`spring-context`)
are declared `api`, so consumers get them on their compile classpath.

### Generated models

Three OpenAPI generator tasks use the `spring` generator in **models-only** mode
(`globalProperties = [models: ""]`), and `compileJava` depends on all three:

| Spec | Package |
|---|---|
| `oms-cmd-api.yml` | `org.omslab.common.model.cmd` |
| `oms-query-api.yml` | `org.omslab.common.model.query` |
| `oms-marketdata-api.yml` | `org.omslab.common.model.marketdata` |

The shared generator options set `enumPropertyNaming: original`, an empty `modelNameSuffix`, and add
`@SuperBuilder @Jacksonized` to every model. That is why services build commands with
`OrderCreateCmd.builder()…` and deserialize them through Jackson. The Avro plugin compiles the
`.avsc` files into `org.omslab.common.model.msg`: commands (`*Cmd`), `CommandHeader`,
`OrderMessage`, `Execution`, `OrderExecution`, the enums, and the not-yet-implemented `Quote`,
`QuoteRequest`, `QuoteCreateCmd` and `QuoteRequestCreateCmd`.

`processResources` also copies the raw specs and schemas into the jar under
`META-INF/oms-contracts/{openapi,avro}`, so a consumer resolved from a repository can still read
them.

### API interfaces stay in the services

`oms-contracts` deliberately generates no API interfaces. A service that *serves* a spec generates
its own interface (apis only) from `../oms-contracts/src/main/openapi`. It can override that location
with the `omsContractsSpecDir` property.

- **oms-core** generates `ExecuteApi` and `RedriveApi` (command API) and `SearchApi` (query API)
  with `openApiGenerateCmd` and `openApiGenerateQuery`. Both run before `compileJava`. The command
  task groups by tag (`useTags`); grouped by path, its `/admin/...` operations would generate an
  `AdminApi` that overwrites the query API's.
- **oms-price-service** and **oms-ui** each generate the market-data API interface from
  `oms-marketdata-api.yml`.
- **oms-streaming-service** and **oms-exchange-simulator** only consume models.

## Guarding against duplicated contracts

`./gradlew check` in oms-contracts runs `verifyContracts`. It fails the build if `src/main/avro` or
`src/main/openapi` reappears in `oms-core`, `oms-streaming-service`, `oms-exchange-simulator` or
`oms-ui`. Note that `oms-price-service` is not in that list. The module exists because copies of the
specs had already drifted: the command envelope schema declared three command types in one service
and six in another, against one shared registry.

`check` also runs `verifyBuildHygiene` (SPEC-0120). It scans the build files of all modules next to
oms-contracts and fails on Spring Boot 3 generator output, the deprecated `buildDir` property, or a
`test.*` file in main resources.

## Schema registration

The services run with `auto.register.schemas=false` by default (`KAFKA_AUTO_REGISTER_SCHEMAS`).
Schemas are registered from this module:

```bash
cd oms-contracts
./gradlew registerSchemas -PregistryUrl=http://<registry>:8081   # else $REGISTRY_URL, else localhost:8081
```

`SchemaRegistrar` builds one subject per command record, `commands-<full record name>`
(`TopicRecordNameStrategy` on the `commands` topic). It adds the three event subjects oms-core
publishes with `TopicNameStrategy`: `oms_orders-value`, `oms_executions-value` and
`oms_order_executions-value`. It tests every subject for compatibility first and registers nothing if
any is incompatible. It registers the generated **class** schema rather than the `.avsc` text,
because the generator adds properties such as `avro.java.string`. The docker-compose stack and the
integration-test bases turn auto-registration on, so local runs need no registration step.

## Compatibility tests

`src/test/java/org/omslab/common/contracts` holds the schema guards for architecture policy P-04
(compatible schema evolution):

- `OrderMessageCompatibilityTest`, `ExecutionCompatibilityTest` and
  `OrderExecutionCompatibilityTest` check the generated schema against a released baseline in
  `src/test/resources/compat/*-baseline.json`, in **both** directions. Producers and consumers roll
  out independently, so the new schema must read old data and the old schema must read new data.
- `CommandCompatibilityTest` does the same per command against `compat/commands/*.json`.
- `DecimalPrecisionContractTest`, `CommandBaseContractTest`, `LifecycleCommandsContractTest` and
  similar tests pin specific contract decisions, such as decimal precision and the command header.
- `StringLengthContractTest` fails when a command has a string without a maximum length (SPEC-0150).

Replace a baseline only when a new major version has actually been released.

## Changing a contract

1. Edit the spec or schema in `oms-contracts/src/main/`.
2. Run `cd oms-contracts && ./gradlew build`, or `./gradlew buildAll` from the root.
3. Give an added Avro field a `"default"`. Renames and removals are breaking even if they compile.
4. After editing an `.avsc` that other schemas embed, do a clean build of oms-contracts.
   Incremental Avro generation can leave stale embedded schemas.

## Code rules across the services

The contracts module only publishes model classes; the service modules carry the rest of the
code conventions. They come from `oms-core`, the reference service:

- **Jackson 3** (`tools.jackson.databind`), not `com.fasterxml.jackson.databind`. oms-core's JSON
  helpers, command converter and admin readers all import `tools.jackson.databind`; the
  `com.fasterxml.jackson.core:jackson-databind` coordinate that appears in `oms-contracts/build.gradle`
  is only the OpenAPI generator's compile-surface dependency on the generated models, not the
  application JSON library.
- **Lombok** for boilerplate (`compileOnly` + annotation processor) and **MapStruct 1.6.3** for
  entity-to-DTO mapping (`implementation` + `mapstruct-processor`), both wired in `oms-core/build.gradle`.
  Prefer editing an existing file to creating one, and the simplest code that works.
- **Database schema changes are a new numbered Liquibase changelog.** oms-core manages its schema
  with `spring-boot-starter-liquibase` and a master changelog that `include`s one numbered file per
  change (`001` … `036` at present). Never edit an applied changelog; add the next number.
- **Never edit generated code** or hand-write a model that a contract covers. Generated models live
  under `build/generated` and are wiped on `clean`; the source of truth is the spec or `.avsc`.

Related: [System Overview](system-overview.md), [Command Intake and Dispatch](../oms-core/command-processing.md),
[Testing Strategy](../testing/testing-strategy.md).
