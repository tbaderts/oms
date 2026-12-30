---
type: testing
title: Testing Strategy
description: Where the OMS is tested and how to run it. Covers per-module JUnit suites, oms-core's Testcontainers integration tests with shared Postgres and Kafka, schema compatibility tests in oms-contracts, the replay harness and opt-in load suite, the split between unit and integration tests, frontend Vitest and Playwright tests, the CI build, and the per-module verify commands the spec workflow runs.
tags: [testing, junit, testcontainers, integration-tests, contract-tests, vitest, playwright, ci, replay, load-testing]
sources:
  - id: openwiki-source-7a80b79a6fb3618cbfab08a2
    resource: repo://.github/workflows/build.yml
  - id: openwiki-source-18fdeaac7d12c7b7f20e3a74
    resource: repo://build.gradle
  - id: openwiki-source-d5a8efbdd4890085f1520b63
    resource: repo://oms-contracts/src/test/java/org/omslab/common/contracts/CommandCompatibilityTest.java
  - id: openwiki-source-011c34ca9124d9c2fd87fdcf
    resource: repo://oms-contracts/src/test/java/org/omslab/common/contracts/OrderMessageCompatibilityTest.java
  - id: openwiki-source-3f0cc136d8445fa6465b15ad
    resource: repo://oms-core/build.gradle
  - id: openwiki-source-d1f5701c5ef8e1e815bbcaef
    resource: repo://oms-core/scripts/coverage-report-check.mjs
  - id: openwiki-source-125d89b1a6c66a23e1a157b0
    resource: repo://oms-core/scripts/test-split-check.ps1
  - id: openwiki-source-ec2eaecbb2787b97a702e7a9
    resource: repo://oms-core/src/test/java/org/omslab/core/integration/AbstractKafkaPostgresIntegrationTest.java
  - id: openwiki-source-509fd61f817b7996b5e1d45f
    resource: repo://oms-core/src/test/java/org/omslab/core/integration/GrafanaDashboardsTest.java
  - id: openwiki-source-5a9df1a390aaaa1b1516d478
    resource: repo://oms-core/src/test/java/org/omslab/core/load/LoadSuiteRunnerTest.java
  - id: openwiki-source-40c0d5f79ca0176a90c908e0
    resource: repo://oms-core/src/test/java/org/omslab/core/replay/ReplayHarness.java
  - id: openwiki-source-78407a8f937d56b93d62810b
    resource: repo://oms-core/src/test/java/org/omslab/core/testsupport/TestTierGuard.java
  - id: openwiki-source-2d80bf6ec21955352d958b4f
    resource: repo://specs/config.json
generated: { by: "openwiki/0.11.0", at: "2026-12-30T17:27:07.520Z" }
verified:
  - by: openwiki/0.11.0
    at: 2026-12-30T17:27:07.520Z
---

# Testing Strategy

The project works test-first. Each module has its own suite, and the
[spec workflow](../workflows/spec-driven-development.md) requires every acceptance criterion to be
traced to a passing test.

## Running tests

| Scope | Command |
|---|---|
| Java, quick: compile, package and unit tests, no oms-core integration tests | `./gradlew buildAll` from the root |
| Java, everything (Docker) | `./gradlew checkAll` from the root |
| One module | `cd <module> && ./gradlew check` |
| One oms-core unit test class | `cd oms-core && ./gradlew test --tests '<class>'` |
| One oms-core integration test class (Docker) | `cd oms-core && ./gradlew integrationTest --tests '<class>'` |
| oms-ui frontend | `cd oms-ui/frontend && npm test && npm run lint` |
| oms-ui in a browser, against the running stack | `cd oms-ui/frontend && npm run e2e` |
| Mission Control | `cd mission-control && npm run typecheck && npm test` |
| KB checker | `node tools/okf-check/okf-check.mjs oms-knowledge-base` (its own tests in `tools/okf-check/test`) |

`specs/config.json` lists the **verify commands** the spec gates run per module:

- `./gradlew check` for every Java module.
- For oms-ui: the frontend's `npm test` and `npm run lint`, then the Gradle check.
- For mission-control: `npm run typecheck` and `npm test`.
- For oms-knowledge-base (SPEC-0121): the page checker, the check of code references to the
  knowledge base, the documentation checker, and the checkers' own tests.
- For the spec tooling (`specs/tools`): `node --test`, and the tests of the spec hooks.

A change to **oms-contracts** is declared to impact oms-core, the streaming service, the exchange
simulator and the price service, so their checks run too. A change to **oms-kafka-errors** impacts
oms-core, the streaming service and the exchange simulator.

Java integration tests need a running **Docker** daemon, because they use Testcontainers.

### CI

`.github/workflows/build.yml` (SPEC-0096) builds and tests every module in its own job on each push
to `main` and on pull requests. oms-core runs only its unit tests there. Its integration tests run
nightly, on a manual run, or on a pull request labelled `run-integration`.

## Test inventory

| Module | Test files | Focus |
|---|---|---|
| oms-core | ~320 | Framework unit tests, mappers, architecture rules, and a large Testcontainers integration suite |
| oms-ui | ~60 | Vitest and React Testing Library over components and services. A few JUnit tests for the shell |
| oms-exchange-simulator | ~30 | Engine, pricing and fill planning, plus Kafka integration |
| oms-streaming-service | ~30 | Filters, mappers, entitlements, several instances, `StreamedFieldsTest` |
| oms-contracts | ~17 | Schema and compatibility guards |
| oms-price-service | ~10 | Budget, EOD store, provider parsing, API |
| oms-kafka-errors | 4 | The shared Kafka error policy |
| mission-control | ~20 | Vitest |

## oms-core

oms-core has two test tasks (SPEC-0091), and `check` runs both:

- **`test`** runs the unit tests and needs no Docker. `TestTierGuard` fails any class in it that
  would start a container or the whole application without the `integration` tag.
- **`integrationTest`** runs the classes tagged `@Tag("integration")`. Classes that extend
  `AbstractKafkaPostgresIntegrationTest` inherit the tag.

`check` also writes one JaCoCo coverage report (SPEC-0109) for the two tasks together — XML at
`build/reports/jacoco/test/jacocoTestReport.xml` and HTML at `build/reports/jacoco/test/html/`. It
sets no threshold: no coverage value fails the build. `buildAll` runs only `test`, so it produces
neither this report nor the integration tests.

Two scripts in `oms-core/scripts` check the split and the coverage report after a local `check`
(they need PowerShell — `pwsh` on Linux):

- **`coverage-report-check.mjs`** (SPEC-0109) confirms both report files exist and that the
  integration-only class `org/omslab/core/service/OrderSpecifications` has covered lines > 0 in the
  XML. That class is exercised only by an integration test (its `Specifications` run against
  Postgres), so covered lines prove `integrationTest`'s execution data is in the report. The
  module's line totals are printed for information only.
- **`test-split-check.ps1`** (SPEC-0091) verifies the split end to end, needing Docker:
  - **unit-no-docker** — `gradlew test --rerun` passes with no failure and no unexpected skip, and
    `docker events` reports no Testcontainers container created during the run (AC-1);
  - **canary** — `gradlew integrationTest --tests *TestSplitCanaryTest check -x test -PtestSplitCanary`
    fails, the failure is the `integrationTest` task's, and a dry run shows `check` depends on
    `integrationTest` (AC-3);
  - **aggregates** — a dry run shows root `buildAll` (and root `build`) run each module's `assemble`
    and `test` but not `:oms-core:integrationTest`, while `checkAll` does run it (AC-4).

### Unit tests

- `common/orchestration/*Test` and `common/state/*Test`: pipelines and state machines. See
  [Task Pipelines and State Machines](../oms-core/task-pipelines-and-state-machines.md).
- `mapper/*Test`: Avro and DTO mapping.
- `CommandPipelineSequenceTest` and `PipelineDeclarationGuardTest`: the declared task order of the
  command pipelines.
- `architecture/*ArchitectureTest`: layering, the command and query split, state transitions and
  Kafka access only through the outbox.
- `security/*Test`: token roles, command authorization and account entitlements.
- `api/*WebMvcTest`: HTTP mapping.
- `config/*Test`: listener, consumer, logging and telemetry configuration.

### Integration tests (`integration/`)

`AbstractKafkaPostgresIntegrationTest` starts **singleton** containers, once per JVM, on a shared
Testcontainers network:

- `postgres:16-alpine`, with alias `oms-primary`.
- `confluentinc/cp-kafka:7.9.3`.

They are deliberately not `@Container` fields. Spring caches application contexts across test
classes, and per-class containers left cached contexts pointing at stopped containers. The Schema
Registry is replaced by Confluent's in-memory `mock://oms-it`, and auto-registration is on.

`StubReferencePrices` replaces the price service, so tests do not depend on live prices.

The integration tests use PostgreSQL 16, while the compose stack runs 18.7.

Specialised bases and helpers:

| Class | Purpose |
|---|---|
| `AbstractFillFlowIntegrationTest` | Full create → accept → fill flows |
| `AbstractArchiveIntegrationTest`, `ReplicaTestSupport` | Primary plus archive replica, for retention and partitions |
| `SecondInstance` | A second oms-core context on the same database, for leadership and concurrency (`TwoInstanceIntegrationTest`, `OutboxHoldTwoInstanceIntegrationTest`, `RetentionLeadershipIntegrationTest`) |
| `TestCommands` | Command builders |
| `SqlCounter` | Asserts how many statements a fill costs (`FillWriteSetIntegrationTest`, SPEC-0047) |
| `MockOtlpReceiver` | An OTLP endpoint for `OtlpExportIntegrationTest` |
| `AbstractOrderTreeIntegrationTest` | Client orders with market orders placed from them, for the tree tests |
| `QueryInstance` | An oms-core context in profile `query` on the replica (SPEC-0021) |

The tests cover, by area:

| Area | Tests |
|---|---|
| **Migrations** | `LiquibaseMigrationIntegrationTest` and one `*MigrationIntegrationTest` per data-changing changelog, which check upgrades of existing data |
| **Event sourcing** | `EventSourcingIntegrationTest`, `EventMetadataIntegrationTest`, `OrderVersion*`, `EventLogReconcilerIntegrationTest` |
| **Commands** | `CommandListener*`, `CommandLog*`, `DuplicateCommand*`, `ExpectedVersion*`, `CommandDeadLetter*`, `CommandErrorPolicy*`, `CommandRetryBudget*` |
| **Outbox** | `PointerOutbox*`, `OutboxClaim*`, `OutboxBatch*`, `OutboxHold*`, `OutboxNudge*`, `OutboxDeadLetter*`, `OutboxRedrive*`, `OutboxTrace*`, `OutboxInspector*` |
| **Security** | `ApiAuthentication*`, `CommandAuthorization*`, `QueryEntitlement*` |
| **Limits and calendar** | `PreTradeLimit*`, `PlacementLimit*` (SPEC-0178), `TradingCalendar*` |
| **Timeouts** | `LockTimeout*`, `PoolAndStatementTimeout*` |
| **Business flows** | `OrderLifecycle*`, `ExecutionLifecycle*`, `ExchangeWorkflow*`, `OrderExpiryClose*`, `EndOfDay*`, `DecimalPrecision*`, `MarketOrderReplace*` |
| **Order trees** (SPEC-0022/0023) | `OrderPlace*`, `ClientCancelFanOut*`, `OrderTreeRipple*`, `ClientReplace*`, `OrderTreeConcurrency*`, `TreeRequestConcurrency*`, `OrderTreeMigration*`, `OrderRepositoryTree*` |
| **Busts and corrections** (SPEC-0030) | `ExecutionBust*`, `ExecutionCorrection*`, `ExecutionTreeRipple*`, `ExecutionLifecycleKafka*`, `ExecutionLifecycleConcurrency*`, `ExecutionLifecycleMigration*` |
| **Read side** | `FilterCases*`, `OrderSpecifications*`, `QuerySearchVersion*`, `ExecutionSearch*`, `ExecutionViewQuery*`, `Projection*`, `OrderTreeQuery*` |
| **Query service** (SPEC-0021) | `QueryProfileIntegrationTest`, `QueryServiceReplicaIntegrationTest`, and the unit test `config/QueryProfileGuardTest` |
| **Storage** | `Partition*`, `Replica*`, `RetentionJob*`, `PooledSequence*` |
| **Observability** | `OrderFlowMetrics*`, `GrafanaDashboardsTest` (checks the dashboards are provisioned and every dashboard metric exists), `AlertRulesProvisioningTest`, `AlertRuleEvaluationTest`, `AlertingProvisioningContainerTest`, `OtlpExport*`, `DeadLetterTopics*`, `PipelineTracing*` (processor, pipeline and task spans and timers, SPEC-0082) |

### Replay harness (`replay/`)

`ReplayHarness` (SPEC-0024) works like this:

1. It reads a source event log with plain JDBC.
2. It decodes each stored command under the upcasting rule (`StoredEventDecoder`).
3. It re-executes each command through `CommandDispatcher` against a fresh database, in replay
   order: id order, but holding an event back until its order's previous version has been
   replayed, because pooled ids can be out of order.
4. It diffs the resulting snapshots with `SnapshotDiff`.

Every recorded event was an applied command, so a replayed command that is refused is a regression.
`ReplayHarnessIntegrationTest` runs it.

### Load suite (`load/`)

`LoadSuiteRunnerTest` (SPEC-0024) is **opt-in**: it runs only with `OMS_LOAD_SUITE=true`, against
the running compose stack with Kafka and the exchange simulator. It:

- gets a token for the service account `oms-dev-tools`;
- waits until the asynchronous leg is idle, then submits MARKET orders through the command API;
- waits for each to reach a terminal state, polling `GET /api/query/orders/{orderId}`;
- samples each hop's backlog during the run, and names the **limiting hop** (SPEC-0101);
- writes a report of throughput and the SLA timer percentiles. The percentiles come from histogram
  buckets in Mimir, so the run stops before its first order when `OMS_LOAD_MIMIR_URL` does not
  answer (SPEC-0168);
- records the run's provenance (commit, tree state, images) and whether it is a valid baseline;
- reports the **WAL bytes** written, read through `OMS_LOAD_DB_URL`/`_USER`/`_PASSWORD`, as the run's
  write volume.

`RetentionProjection` estimates storage under the retention settings. For interactive load runs with
latency charts, see [Mission Control](../tools/mission-control-and-dev-tools.md).

## oms-contracts

Schema guards for policy P-04, compatible evolution:

- **Compatibility in both directions** against released baselines in
  `src/test/resources/compat/`. The event tests are `OrderMessage*`, `Execution*` and
  `OrderExecutionCompatibilityTest`. `CommandCompatibilityTest` covers each command.
- Contract decisions are pinned by the `*ContractTest` classes, such as `CommandBaseContractTest`,
  `DecimalPrecisionContractTest`, `OrderEventContractTest` and `StringLengthContractTest`.
- `SchemaRegistrarTest` covers subject naming and the all-or-nothing registration.

See [Build and Shared Contracts](../architecture/build-and-contracts.md).

## oms-ui frontend

Vitest and React Testing Library tests sit next to their sources (`*.test.ts(x)`). They cover:

- app behaviour: `App.*.test.tsx` for keep-mounted views, operations and order entry;
- the services: `OMSApiService`, the streaming client, `rowStore`, `orderTicket` and filters.

One **Playwright** test (`e2e/order-fill.spec.ts`, SPEC-0110) follows a trader through the running
stack: sign in, enter a MARKET BUY, and see it filled in the Orders and Executions blotters.

`frameScheduler` exists as its own module so tests can hold frames back. The **load harness**
(`?loadHarness`) measures the live blotter under a synthetic event rate in a real browser. See
[OMS UI](../services/oms-ui.md).

## Other suites

- The **streaming service**'s `StreamedFieldsTest` keeps the UI's `streamedFields.json` aligned
  with the DTOs. `FilterCasesTest` checks its live filters, `EntitledStreamIntegrationTest` the
  account entitlements, and `TwoInstancesIntegrationTest` two instances on one Kafka.
- **oms-kafka-errors**' `ErrorClassifierTest` pins the classification table all services share, and
  `NoServiceCopiesTest` fails when a service holds its own copy of the policy.
- The **exchange simulator** unit-tests `OrderEvaluator`, `LimitPriceRules`, `FixedFillPlanner` and
  `RandomFillPlanner`, and runs Kafka integration tests under `check`.
- **tools/stooq-eod** has `test_stooq_eod.py`.
- The **exchange simulator** also has `ExchangeEngineLegTest` (only MKT legs are worked) and
  `ExchangeEngineReplaceTest` (the replace protocol).
- The **LGTM smoke test** (`oms-core/scripts/lgtm-smoke-test.ps1`) is an acceptance check of the
  running observability stack, and `dashboard-panel-check.ps1` runs every dashboard panel query. See
  [Observability](../operations/observability.md).
- `infrastructure-monitoring-check.ps1`, in the same folder, checks the health tiles, the consumer
  lag and the database panels and alert. It stops and starts services while it runs.
- `auth-smoke-test.ps1` checks that a stream subscription's snapshot carries the subscriber's token.
- `two-instance-smoke-test.mjs` checks two oms-core instances on one database (compose profile
  `two-instances`).
- The **query service smoke test** (`oms-core/scripts/query-service-smoke-test.ps1`) checks the
  running `oms-query` container. See [Local Stack and Configuration](../operations/local-stack-and-configuration.md).
