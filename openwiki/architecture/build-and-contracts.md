---
type: architecture
title: Build and Shared Contracts
description: How the OMS Gradle composite build is assembled, how oms-contracts owns every OpenAPI spec and Avro schema, generates the shared models, registers schemas and guards compatibility, and how oms-kafka-errors is shared the same way.
tags: [build, gradle, contracts, openapi, avro, schema-registry, codegen, kafka-errors]
verified:
  - by: openwiki/0.5.1
    at: 2026-12-20T07:15:04.563Z
sources:
  - id: openwiki-source-18fdeaac7d12c7b7f20e3a74
    resource: repo://build.gradle
  - id: openwiki-source-9178d2a6c4e092249af654c9
    resource: repo://oms-contracts/build.gradle
  - id: openwiki-source-80455826718d116796c8931b
    resource: repo://oms-contracts/src/main/avro/Execution.avsc
  - id: openwiki-source-d192ebf6c4747b394dcfe0b3
    resource: repo://oms-contracts/src/main/avro/OrderExecution.avsc
  - id: openwiki-source-3a07fa411a09056086c4b32b
    resource: repo://oms-contracts/src/main/avro/OrderMessage.avsc
  - id: openwiki-source-fc3e80f863835d4d7331dc3b
    resource: repo://oms-contracts/src/main/openapi/oms-cmd-api.yml
  - id: openwiki-source-f1635bed3da682a2783fadf6
    resource: repo://oms-contracts/src/main/openapi/oms-query-api.yml
  - id: openwiki-source-09ca327b4c65f8e65d75cbc6
    resource: repo://oms-contracts/src/registry/java/org/example/common/contracts/registry/SchemaRegistrar.java
  - id: openwiki-source-d2228be22423dd7b7c481df7
    resource: repo://oms-contracts/src/test/java/org/example/common/contracts/CommandCompatibilityTest.java
  - id: openwiki-source-0b88c2cda0c834ed4cba34d7
    resource: repo://oms-contracts/src/test/java/org/example/common/contracts/OrderMessageCompatibilityTest.java
  - id: openwiki-source-061675d0f9dae6c8c7518136
    resource: repo://oms-contracts/src/test/resources/compat/commands/OrderPlaceCmd.json
  - id: openwiki-source-3f0cc136d8445fa6465b15ad
    resource: repo://oms-core/build.gradle
  - id: openwiki-source-53880cf760903c7540ed8ddf
    resource: repo://oms-core/settings.gradle
  - id: openwiki-source-28ef12a85522c2b447d34996
    resource: repo://oms-price-service/build.gradle
  - id: openwiki-source-27af4f4a9085b6eac555cc04
    resource: repo://oms-ui/build.gradle
  - id: openwiki-source-12eccab9eb2d86aae390f578
    resource: repo://settings.gradle
generated: { by: "claude-code", at: "2026-12-01T19:08:32.613Z" }
---

# Build and Shared Contracts

The repository is a **Gradle composite build**. Each module is an independent Gradle build with its own
wrapper, and all cross-service contracts live in one library module, `oms-contracts`. The design goal
is that a contract can only be edited in one place, and every service picks the change up on its next
compile. A second plain library, `oms-kafka-errors`, shares the Kafka error policy between the Kafka
services in the same way (SPEC-0107).

## Composite build

The root [`settings.gradle`](../../settings.gradle) does not declare subprojects. It runs
`includeBuild` on each module: `oms-contracts`, `oms-kafka-errors`, `oms-core`,
`oms-streaming-service`, `oms-exchange-simulator`, `oms-ui` and `oms-price-service`. The root
[`build.gradle`](../../build.gradle) registers aggregate tasks that fan out to the included builds:

| Task | Effect |
|---|---|
| `cleanAll` | `:clean` in every included build (root `clean` depends on it) |
| `buildAll` | `:assemble` and `:test` in every included build. This is the quick build: in oms-core, `test` leaves out the Docker-backed integration tests (SPEC-0091). Root `build` depends on it |
| `checkAll` | `:check` in every included build, so oms-core's `integrationTest` runs too |
| `testAll` | `:test` in every included build |
| `bootJarAll` | `:bootJar` in every included build except `oms-contracts` and `oms-kafka-errors`, which are plain libraries |

Root `check` deliberately does not depend on `checkAll`. The base plugin makes `build` depend on
`check`, so wiring it would turn the quick build back into the full run.

Every service module also has `includeBuild('../oms-contracts')` in its own `settings.gradle`, so
`cd <module> && ./gradlew build` works standalone. The three Kafka services (`oms-core`,
`oms-streaming-service`, `oms-exchange-simulator`) include `../oms-kafka-errors` the same way.
`oms-ui` and `oms-price-service` do not use Kafka and do not include it. The services depend on the
coordinates `org.example.oms:oms-contracts` and `org.example.oms:oms-kafka-errors`, which Gradle
substitutes with the included builds.

```mermaid
flowchart LR
  subgraph contracts["oms-contracts (java-library)"]
    specs["src/main/openapi oms-cmd-api.yml, oms-query-api.yml, oms-marketdata-api.yml, schema.yml"]
    avsc["src/main/avro *.avsc"]
    models["Generated models model.cmd / model.query / model.marketdata / model.msg"]
    reg["SchemaRegistrar (registry source set)"]
  end
  kerr["oms-kafka-errors (java-library) org.example.kafka.errors"]
  core["oms-core"]:::container
  stream["oms-streaming-service"]:::container
  sim["oms-exchange-simulator"]:::container
  price["oms-price-service"]:::container
  ui["oms-ui"]:::container
  sr["Schema Registry"]:::ext

  specs --"openApiGenerate (models only)" --> models
  avsc --"Avro plugin" --> models
  models --"jar: org.example.oms:oms-contracts" --> core & stream & sim & price & ui
  specs --"openApiGenerateCmd / Query (API interfaces)" --> core
  specs --"openApiGenerateMarketData (MarketDataApi)" --> price & ui
  kerr --"jar: org.example.oms:oms-kafka-errors" --> core & stream & sim
  reg --"HTTP: registerSchemas" --> sr

  classDef container fill:#438dd5,stroke:#2e6295,color:#fff
  classDef ext fill:#8a8a8a,stroke:#6b6b6b,color:#fff
```

Models flow out of one place as a jar. Only the services that *serve* an API generate an
interface from the same spec files, so no service ever holds a second copy of a contract. The error
policy library reaches only the three services that talk to Kafka.

## What oms-contracts owns

```text
oms-contracts/
  src/main/openapi/   oms-cmd-api.yml, oms-query-api.yml, oms-marketdata-api.yml, schema.yml
  src/main/avro/      *.avsc  (namespace org.example.common.model.msg)
  src/registry/java/  SchemaRegistrar (own source set, not in the published jar)
  src/test/java/      schema and compatibility tests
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

The command spec (version 3.10.0) also carries two operator operations under the `Redrive` tag,
`POST /admin/outbox/messages/{id}/redrive` and
`POST /admin/dead-letters/{topic}/records/{partition}/{offset}/redrive` (SPEC-0099). See
[Redrive](../operations/redrive-and-recovery.md).

Later work added optional fields to the published records, all with `default: null` so old readers
and writers keep working:

| Field | Records | Origin |
|---|---|---|
| `leg`, `placeQty` | `OrderMessage` (`leg` also on `Order`) | Order trees (SPEC-0022) |
| `avgPx`, `pendingOrderQty`, `pendingPrice` | `OrderMessage` | Replace (SPEC-0023) |
| `execRefId` (FIX ExecRefID 19, the execution a bust or correction refers to) | `Execution`, `OrderExecution` | Execution lifecycle (SPEC-0030) |
| `notices` (array of `OrderNotice`, each with a `NoticeSeverity`) | `OrderMessage` | Structured order notices (SPEC-0094) |
| `account` | `Execution` | Lets consumers filter fills by account without reading orders (SPEC-0105) |

The query API (version 3.4.0) serves these paths:

| Path | Operation |
|---|---|
| `/search`, `/executions/search` | Filtered, paged order and execution search |
| `/orders/{orderId}`, `/orders/{orderId}/tree` | One order; the root order and every order under it as a flat list |
| `/orders/{orderId}/events`, `/orders/{orderId}/commands` | The order's event log and command log |
| `/executions` | Executions |
| `/instruments`, `/me` | Instrument reference data; the caller's identity |
| `/admin/outbox/**`, `/admin/dead-letters/**` | Operator views of the outbox and of dead-letter topics |

See [Query API, Metamodel and Projections](../oms-core/query-api-and-projections.md).

It is a `java-library`, not a Spring Boot application. It imports the Spring Boot BOM only for
version alignment. The dependencies that appear on the generated models' public surface (Avro,
swagger annotations, jackson-databind-nullable, Jakarta validation, `spring-core`/`spring-context`)
are declared `api`, so consumers get them on their compile classpath.

### Generated models

Three OpenAPI generator tasks use the `spring` generator in **models-only** mode
(`globalProperties = [models: ""]`), and `compileJava` depends on all three:

| Spec | Package |
|---|---|
| `oms-cmd-api.yml` | `org.example.common.model.cmd` |
| `oms-query-api.yml` | `org.example.common.model.query` |
| `oms-marketdata-api.yml` | `org.example.common.model.marketdata` |

The shared generator options set `enumPropertyNaming: original`, an empty `modelNameSuffix`, and add
`@SuperBuilder @Jacksonized` to every model. That is why services build commands with
`OrderCreateCmd.builder()…` and deserialize them through Jackson. The Avro plugin compiles the
`.avsc` files into `org.example.common.model.msg`: commands (`*Cmd`), `CommandHeader`,
`OrderMessage`, `Execution`, `OrderExecution`, the enums, and the not-yet-implemented `Quote` and
`QuoteRequest`.

`processResources` also copies the raw specs and schemas into the jar under
`META-INF/oms-contracts/{openapi,avro}`, so a consumer resolved from a repository can still read
them.

### API interfaces stay in the services

`oms-contracts` deliberately generates no API interfaces. A service that *serves* a spec generates
its own interface (apis only) from `../oms-contracts/src/main/openapi`. It can override that location
with the `omsContractsSpecDir` property.

- **oms-core** runs `openApiGenerateCmd` and `openApiGenerateQuery` before `compileJava`.
  - The command spec yields `ExecuteApi` and `RedriveApi`. That task sets `useTags: true`, so
    interfaces are grouped by tag. Without it the command spec's `/admin/...` redrive operations
    would generate an `AdminApi` that overwrites the query API's (SPEC-0099).
  - The query spec is grouped by first path segment and yields `SearchApi`, `OrdersApi`,
    `ExecutionsApi`, `InstrumentsApi`, `MeApi` and `AdminApi`.
- **oms-price-service** and **oms-ui** each generate `MarketDataApi` from `oms-marketdata-api.yml`
  with `openApiGenerateMarketData`.
- **oms-streaming-service** and **oms-exchange-simulator** only consume models.

## Guarding against duplicated contracts

`./gradlew check` in oms-contracts runs two guards that scan the sibling module directories:

- `verifyContracts` fails the build if `src/main/avro` or `src/main/openapi` reappears in
  `oms-core`, `oms-streaming-service`, `oms-exchange-simulator` or `oms-ui`. Note that
  `oms-price-service` is not in that list. The module exists because copies of the specs had already
  drifted: the command envelope schema declared three command types in one service and six in
  another, against one shared registry.
- `verifyBuildHygiene` (SPEC-0120) fails on leftovers of the August 2026 architecture review in any
  module's build file: the `spring` generator without `useSpringBoot4: "true"`, Gradle's deprecated
  project build-directory property, or a `test.*` file in `src/main/resources`.

## The Kafka error policy library

`oms-kafka-errors` follows the same pattern for code instead of contracts. It is a `java-library`
with no `bootJar` that holds five classes in `org.example.kafka.errors`: `ErrorClassifier`,
`ErrorPolicyProperties`, `DeadLetters`, `DeadLetterMetrics` and `DeadLetterTopicProvisioner`. It
depends on `kafka-clients`, Micrometer and `spring-boot`, and must not bring Spring Kafka at runtime,
because oms-streaming-service uses reactor-kafka.

Its own guard is a test, `NoServiceCopiesTest`. It walks every sibling module's `src` tree and fails
if a file is named after one of the five classes or their tests. The `test` task is never treated as
up to date or restored from the build cache, because the scanned trees are not inputs of that build.
What each service still owns is the wiring around the library. See
[Kafka Error Policy and Dead Letters](../integrations/kafka-error-policy-and-dead-letters.md).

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

`src/test/java/org/example/common/contracts` holds the schema guards for architecture policy P-04
(compatible schema evolution):

- `OrderMessageCompatibilityTest`, `ExecutionCompatibilityTest` and
  `OrderExecutionCompatibilityTest` check the generated schema against a released baseline in
  `src/test/resources/compat/*-baseline.json`, in **both** directions. Producers and consumers roll
  out independently, so the new schema must read old data and the old schema must read new data.
- `CommandCompatibilityTest` does the same per command against `compat/commands/*.json`.
- `DecimalPrecisionContractTest`, `CommandBaseContractTest`, `LifecycleCommandsContractTest` and
  similar tests pin specific contract decisions, such as decimal precision and the command header.

Replace a baseline only when a new major version has actually been released.

## Changing a contract

1. Edit the spec or schema in `oms-contracts/src/main/`.
2. Run `cd oms-contracts && ./gradlew build`, or `./gradlew buildAll` from the root.
3. Give an added Avro field a `"default"`. Renames and removals are breaking even if they compile.
4. After editing an `.avsc` that other schemas embed, do a clean build of oms-contracts.
   Incremental Avro generation can leave stale embedded schemas.

Related: [System Overview](system-overview.md), [Command Intake and Dispatch](../oms-core/command-processing.md),
[Kafka Error Policy and Dead Letters](../integrations/kafka-error-policy-and-dead-letters.md),
[Testing Strategy](../testing/testing-strategy.md).
